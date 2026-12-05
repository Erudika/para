/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.rest;

import com.erudika.para.core.App;
import com.erudika.para.server.rest.Api1;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

public class ImportArchiveLimitsTest {

	private byte[] archive(String name, String content) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry(name));
			zip.write(content.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	@Test
	public void rejectsExpandedJsonBeforeProcessingTheEntireEntry() throws Exception {
		System.setProperty("para.import_max_entry_bytes", "16");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[" + " ".repeat(128) + "]"));
			assertEquals(413,
					new Api1().restoreHandler(new App("test"), "backup.zip", request).getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_entry_bytes");
		}
	}

	@Test
	public void rejectsExpandedIgnoredEntries() throws Exception {
		System.setProperty("para.import_max_entry_bytes", "16");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("ignored.txt", " ".repeat(128)));
			assertEquals(413,
					new Api1().restoreHandler(new App("test"), "backup.zip", request).getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_entry_bytes");
		}
	}

	@Test
	public void permitsEntryAtLimit() throws Exception {
		System.setProperty("para.import_max_entry_bytes", "2");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[]"));
			assertEquals(200, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_entry_bytes");
		}
	}

	@Test
	public void countsAllEntriesAcrossTheArchive() throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (int i = 0; i < 2; i++) {
				zip.putNextEntry(new ZipEntry(i + ".txt"));
				zip.write("abc".getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}
		}
		System.setProperty("para.import_max_total_bytes", "5");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(bytes.toByteArray());
			assertEquals(413, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_total_bytes");
		}
		System.setProperty("para.import_max_entries", "1");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(bytes.toByteArray());
			assertEquals(413, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_entries");
		}
	}
}
