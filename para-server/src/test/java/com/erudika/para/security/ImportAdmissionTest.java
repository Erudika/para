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
import com.erudika.para.server.utils.FileBackedRequestWrapper;
import com.erudika.para.core.rest.Signer;
import com.erudika.para.core.utils.Para;
import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@Execution(ExecutionMode.SAME_THREAD)
public class ImportAdmissionTest {

	@BeforeAll
	public static void initializeConfig() {
		Para.getConfig().importMaxCompressedBytes();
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
}
