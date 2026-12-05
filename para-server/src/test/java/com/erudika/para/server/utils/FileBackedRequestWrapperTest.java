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
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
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
}
