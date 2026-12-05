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
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;

public class ImportResponseTest {

	@Test
	public void immediateResponseHeaderDoesNotHideImportFailure() throws IOException {
		HttpServletRequest request = Mockito.mock(HttpServletRequest.class);
		Mockito.when(request.getHeader("X-Para-Respond-Immediately")).thenReturn("true");
		Mockito.when(request.getInputStream()).thenThrow(new IOException("Unable to read request"));

		assertEquals(HttpStatus.BAD_REQUEST,
				new Api1().restoreHandler(new App("test"), "backup.zip", request).getStatusCode());
	}
}
