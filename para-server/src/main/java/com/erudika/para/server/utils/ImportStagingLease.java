/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.nio.file.attribute.UserPrincipal;
import java.util.UUID;

/** An exclusive lease for the private, application-owned import staging directory. */
final class ImportStagingLease implements AutoCloseable {

	private static final String MARKER = "para-import-staging-v1\n";
	private static final String FILE_PATTERN = "para-import-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-"
			+ "[0-9a-f]{4}-[0-9a-f]{12}\\.tmp";
	private final Path directory;
	private final FileChannel channel;
	private final FileLock lock;

	private ImportStagingLease(Path directory, FileChannel channel, FileLock lock) {
		this.directory = directory;
		this.channel = channel;
		this.lock = lock;
	}

	static ImportStagingLease acquire(Path parent, ImportDeadline deadline) throws IOException {
		Path directory = parent.resolve("managed-v1");
		boolean created = false;
		try {
			Files.createDirectory(directory,
					PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
			created = true;
		} catch (FileAlreadyExistsException e) {
			// Check the existing directory and its ownership marker below.
		}
		UserPrincipal owner = Files.getOwner(parent, LinkOption.NOFOLLOW_LINKS);
		verifyDirectory(directory, owner);
		Path marker = directory.resolve(".para-import-owned-v1");
		if (created) {
			Files.createFile(marker, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
			Files.writeString(marker, MARKER, StandardCharsets.UTF_8, StandardOpenOption.WRITE);
		}
		verifyFile(marker, owner);
		if (Files.size(marker) != MARKER.length() || !MARKER.equals(Files.readString(marker, StandardCharsets.UTF_8))) {
			throw new IOException("Invalid import staging ownership marker.");
		}
		Path lockFile = directory.resolve(".para-import.lock");
		try {
			Files.createFile(lockFile, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
		} catch (FileAlreadyExistsException e) {
			// Validate the existing lock before opening it.
		}
		verifyFile(lockFile, owner);
		FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
		try {
			FileLock lock;
			try {
				lock = channel.tryLock();
			} catch (OverlappingFileLockException e) {
				throw new FileBackedRequestWrapper.StagingInUseException();
			}
			if (lock == null) {
				throw new FileBackedRequestWrapper.StagingInUseException();
			}
			ImportStagingLease lease = new ImportStagingLease(directory, channel, lock);
			try {
				lease.removeAbandonedFiles(owner, deadline);
				return lease;
			} catch (IOException | RuntimeException | Error e) {
				try {
					lease.close();
				} catch (IOException cleanup) {
					e.addSuppressed(cleanup);
				}
				throw e;
			}
		} catch (IOException | RuntimeException | Error e) {
			try {
				channel.close();
			} catch (IOException cleanup) {
				e.addSuppressed(cleanup);
			}
			throw e;
		}
	}

	private static void verifyDirectory(Path directory, UserPrincipal owner) throws IOException {
		if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)
				|| !Files.getOwner(directory, LinkOption.NOFOLLOW_LINKS).equals(owner)
				|| !Files.getPosixFilePermissions(directory, LinkOption.NOFOLLOW_LINKS)
						.equals(PosixFilePermissions.fromString("rwx------"))) {
			throw new IOException("Import staging directory is not safely owned.");
		}
	}

	private static void verifyFile(Path file, UserPrincipal owner) throws IOException {
		if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
				|| !Files.getOwner(file, LinkOption.NOFOLLOW_LINKS).equals(owner)
				|| !Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS)
						.equals(PosixFilePermissions.fromString("rw-------"))) {
			throw new IOException("Import staging metadata is not safely owned.");
		}
	}

	private void removeAbandonedFiles(UserPrincipal owner, ImportDeadline deadline) throws IOException {
		int examined = 0;
		try (DirectoryStream<Path> entries = Files.newDirectoryStream(directory)) {
			for (Path entry : entries) {
				if (deadline != null) {
					deadline.check();
				}
				if (++examined > 100000) {
					throw new IOException("Too many import staging entries.");
				}
				if (entry.getFileName().toString().matches(FILE_PATTERN)
						&& Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
						&& Files.getOwner(entry, LinkOption.NOFOLLOW_LINKS).equals(owner)
						&& Files.getPosixFilePermissions(entry, LinkOption.NOFOLLOW_LINKS)
								.equals(PosixFilePermissions.fromString("rw-------"))) {
					Files.delete(entry);
				}
			}
		}
	}

	Path createFile() throws IOException {
		return Files.createFile(directory.resolve("para-import-" + UUID.randomUUID() + ".tmp"),
				PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
	}

	@Override
	public void close() throws IOException {
		try {
			lock.release();
		} finally {
			channel.close();
		}
	}
}
