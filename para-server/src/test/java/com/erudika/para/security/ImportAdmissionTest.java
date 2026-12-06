/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.security;

import com.erudika.para.server.security.RestAuthFilter;
import com.erudika.para.server.security.SecurityUtils;
import com.erudika.para.server.utils.imports.FileBackedRequestWrapper;
import com.erudika.para.core.rest.Signer;
import com.erudika.para.core.App;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Para;
import com.erudika.para.server.rest.Api1;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Collections;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.mockito.Mockito;

@Execution(ExecutionMode.SAME_THREAD)
public class ImportAdmissionTest {

	@BeforeAll
	public static void initializeConfig() {
		Para.getConfig().importMaxCompressedBytes();
		Para.getConfig().importMaxEntryBytes();
	}

	@Test
	public void stagesImportBeforePassingItToTheApplication() throws Exception {
		byte[] body = "backup".getBytes(StandardCharsets.UTF_8);
		MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
		request.setServletPath("/v1/_import");
		request.setContent(body);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new RestAuthFilter(false).doFilter(request, response, (req, res) -> {
			assertInstanceOf(FileBackedRequestWrapper.class, req);
			assertArrayEquals(body, ((HttpServletRequest) req).getInputStream().readAllBytes());
		});
	}

	@Test
	public void rejectsOversizedImportBeforeApplication() throws Exception {
		System.setProperty("para.import_max_compressed_bytes", "3");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
			request.setServletPath("/v1/_import");
			request.setContent("backup".getBytes(StandardCharsets.UTF_8));
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter(false).doFilter(request, response, (req, res) -> called[0] = true);
			assertEquals(413, response.getStatus());
			assertFalse(called[0]);
		} finally {
			System.clearProperty("para.import_max_compressed_bytes");
		}
	}

	@Test
	public void rejectsConcurrentImportsAndReleasesCapacity() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		RestAuthFilter filter = new RestAuthFilter(false);
		Thread first = new Thread(() -> {
			try {
				MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
				request.setServletPath("/v1/_import");
				request.setContent(new byte[0]);
				filter.doFilter(request, new MockHttpServletResponse(), (req, res) -> {
					entered.countDown();
					try {
						if (!release.await(5, TimeUnit.SECONDS)) {
							throw new IllegalStateException("Timed out");
						}
					} catch (InterruptedException e) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(e);
					}
				});
			} catch (Throwable t) {
				failure.set(t);
			}
		});
		first.start();
		try {
			assertTrue(entered.await(5, TimeUnit.SECONDS));
			MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
			request.setServletPath("/v1/_import");
			request.setContent(new byte[0]);
			MockHttpServletResponse response = new MockHttpServletResponse();
			filter.doFilter(request, response, (req, res) -> { });
			assertEquals(429, response.getStatus());
		} finally {
			release.countDown();
			first.join();
		}
		assertEquals(null, failure.get());
		MockHttpServletRequest next = new MockHttpServletRequest("PUT", "/v1/_import");
		next.setServletPath("/v1/_import");
		next.setContent(new byte[0]);
		boolean[] called = {false};
		filter.doFilter(next, new MockHttpServletResponse(), (req, res) -> called[0] = true);
		assertTrue(called[0]);
	}

	@Test
	public void fileBackedBodyPreservesSignatureVerification() throws Exception {
		byte[] body = "backup".getBytes(StandardCharsets.UTF_8);
		MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
		request.setServletPath("/v1/_import");
		request.setContent(body);
		Map<String, String> signature = new Signer().sign("PUT", "http://localhost", "/v1/_import",
				Map.of("x-amz-date", "20260101T000000Z"), Collections.emptyMap(),
				new ByteArrayInputStream(body), "access", "secret");
		signature.forEach(request::addHeader);
		try (FileBackedRequestWrapper staged = new FileBackedRequestWrapper(request, body.length)) {
			assertTrue(SecurityUtils.isValidSignature(staged, "secret"));
			assertFalse(SecurityUtils.isValidSignature(staged, "wrong-secret"));
			try (var input = staged.getInputStream()) {
				assertArrayEquals(body, input.readAllBytes());
			}
		}
	}

	@Test
	public void invalidCompressedLimitFailsClosedWithoutExposingConfig() throws Exception {
		System.setProperty("para.import_max_compressed_bytes", "invalid");
		try {
			MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
			request.setServletPath("/v1/_import");
			request.setContent(new byte[0]);
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter(false).doFilter(request, response, (req, res) -> called[0] = true);
			assertEquals(500, response.getStatus());
			assertFalse(called[0]);
			assertFalse(response.getContentAsString().contains("invalid"));
		} finally {
			System.clearProperty("para.import_max_compressed_bytes");
		}
	}

	@Test
	public void signedImportPassesAuthenticationAndRestores() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		try {
			MockHttpServletRequest request = signedImport("test-secret");
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> {
				called[0] = true;
				int status = new Api1().restoreHandler(app, "backup.zip", (HttpServletRequest) req)
						.getStatusCode().value();
				((MockHttpServletResponse) res).setStatus(status);
			});
			assertTrue(called[0]);
			assertEquals(200, response.getStatus());
		} finally {
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void invalidSignatureCannotReachRestore() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		try {
			MockHttpServletRequest request = signedImport("wrong-secret");
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);
			assertFalse(called[0]);
			assertEquals(403, response.getStatus());
		} finally {
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void authenticatedCompressedWhitespaceIsRejectedAtRestoreBoundary() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_max_entry_bytes", "16");
		try {
			MockHttpServletRequest request = signedImport("test-secret", "[" + " ".repeat(256) + "]");
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> {
				called[0] = true;
				((MockHttpServletResponse) res).setStatus(new Api1().restoreHandler(app, "backup.zip",
						(HttpServletRequest) req).getStatusCode().value());
			});
			assertTrue(called[0]);
			assertEquals(413, response.getStatus());
		} finally {
			System.clearProperty("para.import_max_entry_bytes");
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void authenticatedArchiveWithoutEndRecordIsRejected() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		System.setProperty("para.import_batch_size", "1");
		try {
			byte[] archive = zip("[{\"id\":\"truncated\",\"type\":\"sysprop\"}]");
			MockHttpServletRequest request = signedImport("test-secret", Arrays.copyOf(archive, archive.length - 22));
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> {
				called[0] = true;
				((MockHttpServletResponse) res).setStatus(new Api1().restoreHandler(app, "backup.zip",
						(HttpServletRequest) req).getStatusCode().value());
			});
			assertTrue(called[0]);
			assertEquals(400, response.getStatus());
			Mockito.verify(dao, Mockito.never()).createAll(Mockito.anyString(), Mockito.anyList());
		} finally {
			System.clearProperty("para.import_batch_size");
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void authenticatedArchiveWithMaximumLengthCommentIsAccepted() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream();
			try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
				zip.putNextEntry(new ZipEntry("backup.json"));
				zip.write("[]".getBytes(StandardCharsets.UTF_8));
				zip.closeEntry();
				zip.setComment("x".repeat(65535));
			}
			MockHttpServletRequest request = signedImport("test-secret", bytes.toByteArray());
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> {
				called[0] = true;
				((MockHttpServletResponse) res).setStatus(new Api1().restoreHandler(app, "backup.zip",
						(HttpServletRequest) req).getStatusCode().value());
			});
			assertTrue(called[0]);
			assertEquals(200, response.getStatus());
		} finally {
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void authenticatedArchiveWithInvalidCentralHeaderIsRejected() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		try {
			byte[] archive = zip("[]");
			ByteBuffer bytes = ByteBuffer.wrap(archive).order(ByteOrder.LITTLE_ENDIAN);
			int centralOffset = bytes.getInt(archive.length - 22 + 16);
			archive[centralOffset + 3] ^= 1;
			MockHttpServletRequest request = signedImport("test-secret", archive);
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> {
				called[0] = true;
				((MockHttpServletResponse) res).setStatus(new Api1().restoreHandler(app, "backup.zip",
						(HttpServletRequest) req).getStatusCode().value());
			});
			assertTrue(called[0]);
			assertEquals(400, response.getStatus());
		} finally {
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	@Test
	public void busyStagingDirectoryReturnsOverloadResponse(@TempDir Path data) throws Exception {
		System.setProperty("para.import_staging_dir", data.toString());
		try {
			MockHttpServletRequest occupied = new MockHttpServletRequest("PUT", "/v1/_import");
			occupied.setContent(new byte[0]);
			try (FileBackedRequestWrapper ignored = new FileBackedRequestWrapper(occupied, 10)) {
				MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
				request.setServletPath("/v1/_import");
				request.setContent(new byte[0]);
				MockHttpServletResponse response = new MockHttpServletResponse();
				boolean[] called = {false};
				new RestAuthFilter(false).doFilter(request, response, (req, res) -> called[0] = true);
				assertEquals(429, response.getStatus());
				assertFalse(called[0]);
			}
		} finally {
			System.clearProperty("para.import_staging_dir");
		}
	}

	@Test
	public void malformedSignatureCannotReachRestore() throws Exception {
		DAO previous = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		App app = new App("import-test");
		app.setSecret("test-secret");
		Mockito.when(dao.read(Mockito.anyString())).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		try {
			MockHttpServletRequest request = signedImport("test-secret");
			String authorization = request.getHeader("Authorization");
			request.removeHeader("Authorization");
			request.addHeader("Authorization", authorization.replaceAll("SignedHeaders=[^,]*,\\s*", ""));
			MockHttpServletResponse response = new MockHttpServletResponse();
			boolean[] called = {false};
			new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);
			assertFalse(called[0]);
			assertFalse(response.getStatus() >= 200 && response.getStatus() < 300);
		} finally {
			SecurityContextHolder.clearContext();
			CoreUtils.getInstance().setDao(previous);
		}
	}

	private MockHttpServletRequest signedImport(String secret) throws Exception {
		return signedImport(secret, "[]");
	}

	private MockHttpServletRequest signedImport(String secret, String json) throws Exception {
		return signedImport(secret, zip(json));
	}

	private byte[] zip(String json) throws Exception {
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
			zip.putNextEntry(new ZipEntry("backup.json"));
			zip.write(json.getBytes(StandardCharsets.UTF_8));
			zip.closeEntry();
		}
		return bytes.toByteArray();
	}

	private MockHttpServletRequest signedImport(String secret, byte[] body) {
		MockHttpServletRequest request = new MockHttpServletRequest("PUT", "/v1/_import");
		request.setServletPath("/v1/_import");
		request.setContentType("application/zip");
		request.setContent(body);
		new Signer().sign("PUT", "http://localhost", "/v1/_import", Collections.emptyMap(),
				Collections.emptyMap(), new ByteArrayInputStream(body), "import-test", secret)
				.forEach(request::addHeader);
		return request;
	}
}
