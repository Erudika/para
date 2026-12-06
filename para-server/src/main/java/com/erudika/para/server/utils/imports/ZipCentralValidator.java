/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils.imports;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * Checks bounded single-volume ZIP central directory framing without materializing its contents.
 */
final class ZipCentralValidator {
	private static final long U32_MAX = 0xffffffffL;
	private final long size;
	private final long maxEntries;
	private final long maxBytes;
	private final ImportDeadline deadline;

	ZipCentralValidator(long size, long maxEntries, long maxBytes, ImportDeadline deadline) {
		this.size = size;
		this.maxEntries = maxEntries;
		this.maxBytes = maxBytes;
		this.deadline = deadline;
	}

	void validate(Path file) throws IOException {
		try (SeekableByteChannel channel = Files.newByteChannel(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
			int tailSize = (int) Math.min(size, 65557L);
			if (tailSize < 22) {
				throw invalid();
			}
			ByteBuffer tail = readAt(channel, size - tailSize, tailSize);
			int footerOffset = findFooter(tail);
			if (footerOffset < 0) {
				throw invalid();
			}
			long footerPosition = size - tailSize + footerOffset;
			ByteBuffer footer = tail.duplicate().order(ByteOrder.LITTLE_ENDIAN);
			footer.position(footerOffset);
			footer = footer.slice().order(ByteOrder.LITTLE_ENDIAN);
			Directory directory = directoryFromFooter(channel, footer, footerPosition);
			validateRecords(channel, directory);
		}
	}

	private int findFooter(ByteBuffer tail) {
		for (int offset = tail.limit() - 22; offset >= 0; offset--) {
			if (u32(tail, offset) == 0x06054b50L
					&& offset + 22 + u16(tail, offset + 20) == tail.limit()) {
				return offset;
			}
		}
		return -1;
	}

	private Directory directoryFromFooter(SeekableByteChannel channel, ByteBuffer footer, long footerPosition)
			throws IOException {
		if (u16(footer, 4) != 0 || u16(footer, 6) != 0 || u16(footer, 8) != u16(footer, 10)) {
			throw invalid();
		}
		long count = u16(footer, 10);
		long bytes = u32(footer, 12);
		long offset = u32(footer, 16);
		boolean needsZip64 = count == 0xffff || bytes == U32_MAX || offset == U32_MAX;
		Directory candidate = new Directory(offset, bytes, count, footerPosition);
		if (footerPosition >= 20) {
			candidate = maybeZip64(channel, footerPosition, count, bytes, offset, needsZip64);
			needsZip64 = false;
		}
		if (needsZip64 || candidate.offset > candidate.end || candidate.bytes != candidate.end - candidate.offset) {
			throw invalid();
		}
		if (candidate.count > maxEntries || candidate.bytes > maxBytes) {
			throw new FileBackedRequestWrapper.ArchiveLimitException();
		}
		return candidate;
	}

	private Directory maybeZip64(SeekableByteChannel channel, long footerPosition, long count, long bytes,
			long offset, boolean needsZip64) throws IOException {
		ByteBuffer locator = readAt(channel, footerPosition - 20, 20);
		if (u32(locator, 0) != 0x07064b50L) {
			return new Directory(offset, bytes, count, footerPosition);
		}
		Directory extended = zip64Directory(channel, locator, footerPosition - 20);
		if ((count != 0xffff && count != extended.count)
				|| (bytes != U32_MAX && bytes != extended.bytes)
				|| (offset != U32_MAX && offset != extended.offset)) {
			throw invalid();
		}
		return extended;
	}

	private Directory zip64Directory(SeekableByteChannel channel, ByteBuffer locator, long locatorPosition)
			throws IOException {
		long endOffset = nonnegative(locator.getLong(8));
		if (u32(locator, 4) != 0 || u32(locator, 16) != 1 || endOffset > locatorPosition
				|| locatorPosition - endOffset < 56) {
			throw invalid();
		}
		ByteBuffer record = readAt(channel, endOffset, 56);
		long recordSize = nonnegative(record.getLong(4));
		if (u32(record, 0) != 0x06064b50L || recordSize < 44
				|| locatorPosition - endOffset != 12 + recordSize
				|| u32(record, 16) != 0 || u32(record, 20) != 0) {
			throw invalid();
		}
		long diskCount = nonnegative(record.getLong(24));
		long count = nonnegative(record.getLong(32));
		if (diskCount != count) {
			throw invalid();
		}
		return new Directory(nonnegative(record.getLong(48)), nonnegative(record.getLong(40)), count, endOffset);
	}

	private void validateRecords(SeekableByteChannel channel, Directory directory) throws IOException {
		long position = directory.offset;
		long count = 0;
		while (position < directory.end) {
			if (directory.end - position < 46) {
				throw invalid();
			}
			ByteBuffer header = readAt(channel, position, 46);
			if (u32(header, 0) != 0x02014b50L || (u16(header, 8) & 1) != 0
					|| (u16(header, 10) != 0 && u16(header, 10) != 8) || u16(header, 34) != 0) {
				throw invalid();
			}
			int nameLen = u16(header, 28);
			int extraLen = u16(header, 30);
			int commentLen = u16(header, 32);
			long recordLength = 46L + nameLen + extraLen + commentLen;
			if (recordLength > directory.end - position || ++count > maxEntries) {
				throw invalid();
			}
			validateLocalHeader(channel, directory, header, nameLen, extraLen, position);
			position += recordLength;
		}
		if (position != directory.end || count != directory.count) {
			throw invalid();
		}
	}

	private void validateLocalHeader(SeekableByteChannel channel, Directory directory, ByteBuffer central,
			int nameLen, int extraLen, long centralPosition) throws IOException {
		long localOffset = localOffset(channel, central, nameLen, extraLen, centralPosition);
		if (localOffset < 0 || localOffset >= directory.offset || localOffset > size - 30) {
			throw invalid();
		}
		ByteBuffer local = readAt(channel, localOffset, 30);
		if (u32(local, 0) != 0x04034b50L || (u16(local, 6) & 1) != 0
				|| u16(local, 8) != u16(central, 10) || u16(local, 26) != nameLen) {
			throw invalid();
		}
		ByteBuffer localName = readAt(channel, localOffset + 30, nameLen);
		ByteBuffer centralName = readAt(channel, centralPosition + 46, nameLen);
		if (!localName.equals(centralName)) {
			throw invalid();
		}
	}

	private long localOffset(SeekableByteChannel channel, ByteBuffer central, int nameLen, int extraLen,
			long centralPosition) throws IOException {
		long localOffset = u32(central, 42);
		if (localOffset != U32_MAX) {
			return localOffset;
		}
		ByteBuffer extra = readAt(channel, centralPosition + 46 + nameLen, extraLen);
		for (int i = 0; i + 4 <= extra.limit();) {
			int len = u16(extra, i + 2);
			if (i + 4 + len > extra.limit()) {
				throw invalid();
			}
			if (u16(extra, i) == 0x0001) {
				long offset = zip64Offset(extra, i, len, central);
				if (offset >= 0) {
					return offset;
				}
			}
			i += 4 + len;
		}
		throw invalid();
	}

	private static long zip64Offset(ByteBuffer extra, int index, int len, ByteBuffer central) throws IOException {
		if (len < 8) {
			return -1;
		}
		int field = index + 4;
		if (u32(central, 24) == U32_MAX) {
			field += 8;
		}
		if (u32(central, 20) == U32_MAX) {
			field += 8;
		}
		if (field + 8 > index + 4 + len) {
			throw invalid();
		}
		return extra.getLong(field);
	}

	private ByteBuffer readAt(SeekableByteChannel channel, long position, int length) throws IOException {
		if (position < 0 || position > size || length > size - position) {
			throw invalid();
		}
		ByteBuffer bytes = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN);
		channel.position(position);
		while (bytes.hasRemaining()) {
			if (deadline != null) {
				deadline.check();
			}
			if (channel.read(bytes) <= 0) {
				throw invalid();
			}
		}
		bytes.flip();
		return bytes;
	}

	private static int u16(ByteBuffer bytes, int offset) {
		return Short.toUnsignedInt(bytes.getShort(offset));
	}

	private static long u32(ByteBuffer bytes, int offset) {
		return Integer.toUnsignedLong(bytes.getInt(offset));
	}

	private static long nonnegative(long value) throws IOException {
		if (value < 0) {
			throw invalid();
		}
		return value;
	}

	private static IOException invalid() {
		return new IOException("Invalid ZIP central directory.");
	}

	private record Directory(long offset, long bytes, long count, long end) { }
}
