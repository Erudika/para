/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import com.erudika.para.core.utils.Para;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.Set;

/**
 * Stores a bounded request body in a private temporary file for repeated reads.
 */
public final class FileBackedRequestWrapper extends HttpServletRequestWrapper implements AutoCloseable {

	/** Request attribute used to find the staged body through servlet wrappers. */
	public static final String ATTRIBUTE = FileBackedRequestWrapper.class.getName();
	private final Path file;
	private final long size;
	private final ImportDeadline deadline;
	private final ImportStagingLease lease;

	/**
	 * Stages the request, rejecting bodies larger than the specified limit.
	 * @param request the incoming request
	 * @param maxBytes the maximum number of bytes
	 * @throws IOException if staging fails
	 */
	public FileBackedRequestWrapper(HttpServletRequest request, long maxBytes) throws IOException {
		this(request, maxBytes, null);
	}

	/**
	 * Stages a bounded request under a cooperative time budget.
	 * @param request the incoming request
	 * @param maxBytes the maximum number of bytes
	 * @param deadline the time budget
	 * @throws IOException if staging fails
	 */
	public FileBackedRequestWrapper(HttpServletRequest request, long maxBytes, ImportDeadline deadline)
			throws IOException {
		super(request);
		if (maxBytes < 0) {
			throw new IllegalArgumentException("Invalid body limit");
		}
		ImportStagingLease acquired = ImportStagingLease.acquire(stagingDirectory(), deadline);
		Path temp = null;
		long count = 0;
		try {
			temp = acquired.createFile();
			try (InputStream input = request.getInputStream(); OutputStream output = Files.newOutputStream(temp)) {
				byte[] buffer = new byte[8192];
				int n;
				while (true) {
					checkDeadline(deadline);
					n = input.read(buffer, 0, (int) Math.min(buffer.length,
							maxBytes - count < buffer.length ? maxBytes - count + 1 : buffer.length));
					checkDeadline(deadline);
					if (n == -1) {
						break;
					}
					if (n > maxBytes - count) {
						throw new BodyTooLargeException();
					}
					output.write(buffer, 0, n);
					count += n;
				}
			}
		} catch (IOException | RuntimeException | Error e) {
			try {
				if (temp != null) {
					Files.deleteIfExists(temp);
				}
			} catch (IOException cleanup) {
				e.addSuppressed(cleanup);
			}
			try {
				acquired.close();
			} catch (IOException cleanup) {
				e.addSuppressed(cleanup);
			}
			throw e;
		}
		file = temp;
		size = count;
		this.deadline = deadline;
		lease = acquired;
	}

	private static Path stagingDirectory() throws IOException {
		Path base = Files.createDirectories(Paths.get(Para.getConfig().importStagingDir())).toRealPath();
		UserPrincipal owner = base.getFileSystem().getUserPrincipalLookupService()
				.lookupPrincipalByName(System.getProperty("user.name"));
		Set<PosixFilePermission> basePermissions = Files.getPosixFilePermissions(base, LinkOption.NOFOLLOW_LINKS);
		if (!Files.getOwner(base, LinkOption.NOFOLLOW_LINKS).equals(owner)
				|| basePermissions.contains(PosixFilePermission.GROUP_WRITE)
				|| basePermissions.contains(PosixFilePermission.OTHERS_WRITE)) {
			throw new IOException("Import staging base directory is not safely owned.");
		}
		Path directory = base.resolve("para-import-staging");
		try {
			Files.createDirectory(directory,
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
		} catch (FileAlreadyExistsException e) {
			// Validate existing directories before using them.
		}
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
				|| !Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS)
						.equals(PosixFilePermissions.fromString("rwx------"))
				|| !Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(owner)) {
			throw new IOException("Import staging directory is not private or is not owned by the server user.");
		}
		return directory;
	}

	@Override
	public ServletInputStream getInputStream() throws IOException {
		InputStream input = Files.newInputStream(file);
		return new ServletInputStream() {
			private long remaining = size;

			@Override
			public int read() throws IOException {
				checkDeadline(deadline);
				int value = input.read();
				checkDeadline(deadline);
				if (value >= 0) {
					remaining--;
				}
				return value;
			}

			@Override
			public int read(byte[] b, int off, int len) throws IOException {
				checkDeadline(deadline);
				int n = input.read(b, off, len);
				checkDeadline(deadline);
				if (n > 0) {
					remaining -= n;
				}
				return n;
			}

			@Override
			public boolean isFinished() {
				return remaining == 0;
			}

			@Override
			public boolean isReady() {
				return true;
			}

			@Override
			public void setReadListener(ReadListener listener) {
				throw new UnsupportedOperationException("Asynchronous reads are not supported");
			}

			@Override
			public void close() throws IOException {
				input.close();
			}
		};
	}

	private static void checkDeadline(ImportDeadline deadline) throws IOException {
		if (deadline != null) {
			deadline.check();
		}
	}

	/**
	 * Checks for a complete ZIP end record without loading the archive into memory.
	 * @throws IOException if the end record is missing or the file cannot be read
	 */
	public void validateZipTrailer() throws IOException {
		int length = (int) Math.min(size, 65557L);
		if (length < 22) {
			throw new IOException("Missing ZIP end record.");
		}
		byte[] tail = new byte[length];
		ByteBuffer buffer = ByteBuffer.wrap(tail);
		try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
			channel.position(size - length);
			while (buffer.hasRemaining()) {
				checkDeadline(deadline);
				if (channel.read(buffer) <= 0) {
					throw new IOException("Unable to read ZIP end record.");
				}
			}
		}
		for (int offset = length - 22; offset >= 0; offset--) {
			if (tail[offset] == 0x50 && tail[offset + 1] == 0x4b
					&& tail[offset + 2] == 0x05 && tail[offset + 3] == 0x06) {
				int commentLength = (tail[offset + 20] & 0xff) | ((tail[offset + 21] & 0xff) << 8);
				if (offset + 22 + commentLength == length) {
					return;
				}
			}
		}
		throw new IOException("Missing ZIP end record.");
	}

	@Override
	public BufferedReader getReader() throws IOException {
		String encoding = getCharacterEncoding() == null ? StandardCharsets.UTF_8.name() : getCharacterEncoding();
		return new BufferedReader(new InputStreamReader(getInputStream(), encoding));
	}

	@Override
	public void close() throws IOException {
		try (ImportStagingLease ignored = lease) {
			Files.deleteIfExists(file);
		}
	}

	/**
	 * The request exceeded its configured body size.
	 */
	public static final class BodyTooLargeException extends IOException {
		private static final long serialVersionUID = 1L;
	}

	/** The staging directory is held by another import. */
	public static final class StagingInUseException extends IOException {
		private static final long serialVersionUID = 1L;
	}
}
