/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.server.utils;

import jakarta.servlet.http.HttpServletRequest;
import com.erudika.para.core.utils.Para;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.Mockito;

@Execution(ExecutionMode.SAME_THREAD)
public class FileBackedRequestWrapperTest {

	@BeforeAll
	public static void initializeConfig() {
		Para.getConfig().importStagingDir();
	}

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

	@Test
	public void stagesOnlyInsideConfiguredDataDirectory(@TempDir Path data) throws Exception {
		System.setProperty("para.import_staging_dir", data.toString());
		try {
			HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
			Mockito.when(request.getInputStream()).thenReturn(
					new BufferedServletInputStream(new ByteArrayInputStream(new byte[]{1, 2, 3})));
			Path staging = data.resolve("para-import-staging");
			try (FileBackedRequestWrapper wrapped = new FileBackedRequestWrapper(request, 3)) {
				try (var files = Files.list(staging)) {
					assertTrue(files.anyMatch(path -> path.getFileName().toString().startsWith("para-import-")));
				}
			}
			try (var files = Files.list(staging)) {
				assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith("para-import-")));
			}
		} finally {
			System.clearProperty("para.import_staging_dir");
		}
	}

	@Test
	public void rejectsSymlinkStagingDirectory(@TempDir Path data) throws Exception {
		Path target = Files.createDirectory(data.resolve("other"));
		Files.createSymbolicLink(data.resolve("para-import-staging"), target);
		System.setProperty("para.import_staging_dir", data.toString());
		try {
			HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
			assertThrows(IOException.class, () -> new FileBackedRequestWrapper(request, 10));
			try (var files = Files.list(target)) {
				assertFalse(files.findAny().isPresent());
			}
		} finally {
			System.clearProperty("para.import_staging_dir");
		}
	}

	@Test
	public void rejectsNonPrivateStagingDirectory(@TempDir Path data) throws Exception {
		Path staging = Files.createDirectory(data.resolve("para-import-staging"));
		Files.setPosixFilePermissions(staging, PosixFilePermissions.fromString("rwxr-x---"));
		System.setProperty("para.import_staging_dir", data.toString());
		try {
			HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
			assertThrows(IOException.class, () -> new FileBackedRequestWrapper(request, 10));
		} finally {
			System.clearProperty("para.import_staging_dir");
		}
	}

	@Test
	public void rejectsWritableDataDirectory(@TempDir Path data) throws Exception {
		Files.setPosixFilePermissions(data, PosixFilePermissions.fromString("rwxrwx---"));
		System.setProperty("para.import_staging_dir", data.toString());
		try {
			HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
			assertThrows(IOException.class, () -> new FileBackedRequestWrapper(request, 10));
		} finally {
			System.clearProperty("para.import_staging_dir");
		}
	}
}
