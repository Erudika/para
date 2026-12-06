/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.rest;

import com.erudika.para.core.App;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.persistence.MockDAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Para;
import com.erudika.para.server.rest.Api1;
import com.erudika.para.server.utils.imports.ImportDeadline;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.mockito.Mockito;

@Execution(ExecutionMode.SAME_THREAD)
public class ImportArchiveLimitsTest {

	@BeforeAll
	public static void initializeConfig() {
		Para.getConfig().importMaxEntryBytes();
		Para.getConfig().importMaxTotalBytes();
		Para.getConfig().importMaxEntries();
		Para.getConfig().importBatchSize();
		Para.getConfig().importMaxObjects();
		Para.getConfig().importMaxObjectBytes();
		Para.getConfig().importMaxBatchBytes();
	}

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

	@Test
	public void writesCompletedBatchesBeforeLaterMalformedData() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json",
					"[{\"id\":\"one\",\"type\":\"sysprop\",\"name\":\"first\"}, INVALID]"));
			App app = new App("test");
			assertEquals(400, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNotNull(dao.read(app.getAppIdentifier(), "one"));
		} finally {
			System.clearProperty("para.import_batch_size");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void importsObjectsAcrossMultipleBatches() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "2");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "["
					+ "{\"id\":\"one\",\"type\":\"sysprop\"},"
					+ "{\"id\":\"two\",\"type\":\"sysprop\"},"
					+ "{\"id\":\"three\",\"type\":\"sysprop\"}]"));
			App app = new App("test");
			assertEquals(200, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNotNull(dao.read(app.getAppIdentifier(), "one"));
			assertNotNull(dao.read(app.getAppIdentifier(), "two"));
			assertNotNull(dao.read(app.getAppIdentifier(), "three"));
		} finally {
			System.clearProperty("para.import_batch_size");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void rejectsInvalidRootElementsAndTrailingValues() throws Exception {
		for (String json : new String[]{"{}", "[null]", "[1]", "[] {}", "["}) {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", json));
			assertEquals(400, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
		}
	}

	@Test
	public void limitsObjectCountBeforeImportingTheNextObject() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		System.setProperty("para.import_max_objects", "2");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "["
					+ "{\"id\":\"one\",\"type\":\"sysprop\"},"
					+ "{\"id\":\"two\",\"type\":\"sysprop\"},"
					+ "{\"id\":\"three\",\"type\":\"sysprop\"}]"));
			App app = new App("test");
			assertEquals(413, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNotNull(dao.read(app.getAppIdentifier(), "one"));
			assertNotNull(dao.read(app.getAppIdentifier(), "two"));
			assertNull(dao.read(app.getAppIdentifier(), "three"));
		} finally {
			System.clearProperty("para.import_batch_size");
			System.clearProperty("para.import_max_objects");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void limitsObjectsAcrossEntries() throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			for (int i = 0; i < 2; i++) {
				zip.putNextEntry(new ZipEntry(i + ".json"));
				zip.write(("[{\"id\":\"" + i + "\",\"type\":\"sysprop\"}]").getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
			}
		}
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		System.setProperty("para.import_max_objects", "1");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(bytes.toByteArray());
			App app = new App("test");
			assertEquals(413, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNotNull(dao.read(app.getAppIdentifier(), "0"));
			assertNull(dao.read(app.getAppIdentifier(), "1"));
		} finally {
			System.clearProperty("para.import_batch_size");
			System.clearProperty("para.import_max_objects");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void rejectsOversizedObjectBeforeWritingIt() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_max_object_bytes", "64");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json",
					"[{\"id\":\"oversized-object\",\"type\":\"sysprop\",\"name\":\"" + "x".repeat(256) + "\"}]"));
			App app = new App("test");
			assertEquals(413, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNull(dao.read(app.getAppIdentifier(), "oversized-object"));
		} finally {
			System.clearProperty("para.import_max_object_bytes");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void flushesBatchWhenItsByteBudgetIsReached() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		MockDAO dao = new MockDAO();
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "100");
		System.setProperty("para.import_max_batch_bytes", "50");
		System.setProperty("para.import_max_object_bytes", "80");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "["
					+ "{\"id\":\"batch-first\",\"type\":\"sysprop\"},"
					+ "{\"id\":\"batch-second\",\"type\":\"sysprop\"}, INVALID]"));
			App app = new App("test");
			assertEquals(400, new Api1().restoreHandler(app, "backup.zip", request).getStatusCode().value());
			assertNotNull(dao.read(app.getAppIdentifier(), "batch-first"));
		} finally {
			System.clearProperty("para.import_batch_size");
			System.clearProperty("para.import_max_batch_bytes");
			System.clearProperty("para.import_max_object_bytes");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void appliesObjectLimitToUtf8BytesAtTheBoundary() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		CoreUtils.getInstance().setDao(new MockDAO());
		String object = "{\"id\":\"boundary-é\",\"type\":\"sysprop\"}";
		int length = object.getBytes(StandardCharsets.UTF_8).length;
		try {
			System.setProperty("para.import_max_object_bytes", Integer.toString(length));
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[" + object + "]"));
			assertEquals(200, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
			System.setProperty("para.import_max_object_bytes", Integer.toString(length - 1));
			MockHttpServletRequest oversized = new MockHttpServletRequest();
			oversized.setContent(archive("backup.json", "[" + object + "]"));
			assertEquals(413, new Api1().restoreHandler(new App("test"), "backup.zip", oversized)
					.getStatusCode().value());
		} finally {
			System.clearProperty("para.import_max_object_bytes");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void rejectsExcessiveObjectTokenCountAndNesting() throws Exception {
		String[] inputs = {
			"[{\"values\":[" + "0,".repeat(17000) + "0]}]",
			"[{\"value\":" + "[".repeat(129) + "0" + "]".repeat(129) + "}]"
		};
		for (String json : inputs) {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", json));
			assertEquals(413, new Api1().restoreHandler(new App("test"), "backup.zip", request)
					.getStatusCode().value());
		}
	}

	@Test
	public void databaseFailureIsServerErrorWithoutInternalDetails() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		Mockito.doThrow(new IllegalStateException("private database detail")).when(dao)
				.createAll(Mockito.anyString(), Mockito.anyList());
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[{\"id\":\"failure\",\"type\":\"sysprop\"}]"));
			ResponseEntity<?> response = new Api1().restoreHandler(new App("test"), "backup.zip", request);
			assertEquals(500, response.getStatusCode().value());
			assertFalse(String.valueOf(response.getBody()).contains("private database detail"));
		} finally {
			System.clearProperty("para.import_batch_size");
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void malformedInputDoesNotEchoItsContents() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContent(archive("backup.json", "[secret_input]"));
		ResponseEntity<?> response = new Api1().restoreHandler(new App("test"), "backup.zip", request);
		assertEquals(400, response.getStatusCode().value());
		assertFalse(String.valueOf(response.getBody()).contains("secret_input"));
	}

	@Test
	public void rejectsInputThatHasNoReadableZipEntries() throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContent("not a zip file".getBytes(StandardCharsets.UTF_8));
		assertEquals(400, new Api1().restoreHandler(new App("test"), "backup.zip", request)
				.getStatusCode().value());
	}

	@Test
	public void rejectsTruncatedEntryData() throws Exception {
		byte[] full = archive("backup.json", "[{\"id\":\"truncated\",\"type\":\"sysprop\"}]");
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContent(Arrays.copyOf(full, full.length / 2));
		assertEquals(400, new Api1().restoreHandler(new App("test"), "backup.zip", request)
				.getStatusCode().value());
	}

	@Test
	public void invalidConfigurationReturnsGenericServerError() throws Exception {
		System.setProperty("para.import_batch_size", "0");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[]"));
			ResponseEntity<?> response = new Api1().restoreHandler(new App("test"), "backup.zip", request);
			assertEquals(500, response.getStatusCode().value());
			assertFalse(String.valueOf(response.getBody()).contains("import_batch_size"));
		} finally {
			System.clearProperty("para.import_batch_size");
		}
	}

	@Test
	public void rejectsAnExpiredImportWithoutReadingObjects() throws Exception {
		ImportDeadline deadline = Mockito.mock(ImportDeadline.class);
		Mockito.doThrow(new ImportDeadline.ExpiredException()).when(deadline).check();
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setAttribute(ImportDeadline.ATTRIBUTE, deadline);
		request.setContent(archive("backup.json", "[]"));
		assertEquals(408, new Api1().restoreHandler(new App("test"), "backup.zip", request)
				.getStatusCode().value());
	}

	@Test
	public void failureToCreateImportSummaryReturnsServerError() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		CoreUtils.getInstance().setDao(dao);
		try {
			MockHttpServletRequest request = new MockHttpServletRequest();
			request.setContent(archive("backup.json", "[{\"id\":\"item\",\"type\":\"sysprop\"}]"));
			ResponseEntity<?> response = new Api1().restoreHandler(new App("test"), "backup.zip", request);
			assertEquals(500, response.getStatusCode().value());
		} finally {
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void blockedDatabaseWriteIsNotInterruptedByDeadline() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch finished = new CountDownLatch(1);
		AtomicReference<ResponseEntity<?>> response = new AtomicReference<>();
		AtomicReference<Throwable> failure = new AtomicReference<>();
		Mockito.doAnswer(invocation -> {
			entered.countDown();
			if (!release.await(5, TimeUnit.SECONDS)) {
				throw new IllegalStateException("Test database write timed out");
			}
			return null;
		}).when(dao).createAll(Mockito.anyString(), Mockito.anyList());
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setContent(archive("backup.json", "[{\"id\":\"item\",\"type\":\"sysprop\"}]"));
		request.setAttribute(ImportDeadline.ATTRIBUTE, new ImportDeadline(1));
		Thread worker = new Thread(() -> {
			try {
				response.set(new Api1().restoreHandler(new App("test"), "backup.zip", request));
			} catch (Throwable t) {
				failure.set(t);
			} finally {
				finished.countDown();
			}
		});
		worker.start();
		try {
			assertTrue(entered.await(2, TimeUnit.SECONDS));
			assertFalse(finished.await(1200, TimeUnit.MILLISECONDS));
		} finally {
			release.countDown();
			worker.join(5000);
			System.clearProperty("para.import_batch_size");
			CoreUtils.getInstance().setDao(previous);
		}
		assertTrue(finished.await(1, TimeUnit.SECONDS));
		assertNull(failure.get());
		assertEquals(408, response.get().getStatusCode().value());
	}
}
