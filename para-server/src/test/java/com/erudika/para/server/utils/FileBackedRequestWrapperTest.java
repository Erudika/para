/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils;

import jakarta.servlet.http.HttpServletRequest;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

public class FileBackedRequestWrapperTest {

	@Test
	public void permitsRepeatedReadsAtTheLimit() throws Exception {
		byte[] body = "backup".getBytes(StandardCharsets.UTF_8);
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		Mockito.when(request.getInputStream()).thenReturn(new BufferedServletInputStream(new ByteArrayInputStream(body)));
		try (FileBackedRequestWrapper wrapped = new FileBackedRequestWrapper(request, body.length)) {
			try (var first = wrapped.getInputStream(); var second = wrapped.getInputStream()) {
				assertArrayEquals(body, first.readAllBytes());
				assertArrayEquals(body, second.readAllBytes());
			}
		}
	}

	@Test
	public void rejectsBytesBeyondTheLimitWithoutContentLength() throws Exception {
		byte[] body = "backup".getBytes(StandardCharsets.UTF_8);
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		Mockito.when(request.getInputStream()).thenReturn(new BufferedServletInputStream(new ByteArrayInputStream(body)));
		assertThrows(FileBackedRequestWrapper.BodyTooLargeException.class,
				() -> new FileBackedRequestWrapper(request, body.length - 1));
	}

	@Test
	public void closesAndRemovesTheStagedBody() throws Exception {
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		Mockito.when(request.getInputStream()).thenReturn(
				new BufferedServletInputStream(new ByteArrayInputStream(new byte[0])));
		FileBackedRequestWrapper wrapped = new FileBackedRequestWrapper(request, 0);
		wrapped.close();
		assertThrows(IOException.class, wrapped::getInputStream);
	}

	@Test
	public void rejectsStagingAfterDeadline() throws Exception {
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		Mockito.when(request.getInputStream()).thenReturn(
				new BufferedServletInputStream(new ByteArrayInputStream(new byte[0])));
		ImportDeadline deadline = Mockito.mock(ImportDeadline.class);
		Mockito.doThrow(new ImportDeadline.ExpiredException()).when(deadline).check();
		assertThrows(ImportDeadline.ExpiredException.class, () -> new FileBackedRequestWrapper(request, 10, deadline));
	}

	@Test
	public void blockedRequestReadIsNotInterruptedByDeadline() throws Exception {
		CountDownLatch entered = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);
		CountDownLatch finished = new CountDownLatch(1);
		AtomicReference<Throwable> result = new AtomicReference<>();
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		BufferedServletInputStream input = new BufferedServletInputStream(new ByteArrayInputStream(new byte[0])) {
			@Override
			public int read(byte[] b, int offset, int length) {
				entered.countDown();
				try {
					if (!release.await(5, TimeUnit.SECONDS)) {
						throw new IllegalStateException("Test read timed out");
					}
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
					throw new IllegalStateException(e);
				}
				return -1;
			}
		};
		Mockito.when(request.getInputStream()).thenReturn(input);
		ImportDeadline deadline = new ImportDeadline(1);
		Thread worker = new Thread(() -> {
			try (FileBackedRequestWrapper ignored = new FileBackedRequestWrapper(request, 10, deadline)) {
				result.set(new AssertionError("Expected an expired deadline"));
			} catch (Throwable t) {
				result.set(t);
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
		}
		assertTrue(finished.await(1, TimeUnit.SECONDS));
		assertInstanceOf(ImportDeadline.ExpiredException.class, result.get());
	}
}
