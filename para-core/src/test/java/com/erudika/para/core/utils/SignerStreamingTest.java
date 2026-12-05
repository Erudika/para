/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at http://www.apache.org/licenses/LICENSE-2.0
 */
package com.erudika.para.core.utils;

import com.erudika.para.core.rest.Signer;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import org.junit.jupiter.api.Test;

public class SignerStreamingTest {

	@Test
	public void signsWithoutReadingEntireBodyIntoMemory() {
		byte[] body = "example body".getBytes(StandardCharsets.UTF_8);
		Signer signer = new Signer();
		Map<String, String> headers = Map.of("x-amz-date", "20260101T000000Z");
		String expected = signer.sign("PUT", "http://localhost", "/v1/_import", headers,
				Collections.emptyMap(), new ByteArrayInputStream(body), "access", "secret").get("Authorization");
		ByteArrayInputStream streamingOnly = new ByteArrayInputStream(body) {
			@Override
			public byte[] readAllBytes() {
				throw new UnsupportedOperationException("Whole-body buffering is forbidden");
			}
		};
		String actual = signer.sign("PUT", "http://localhost", "/v1/_import", headers,
				Collections.emptyMap(), streamingOnly, "access", "secret").get("Authorization");
		assertNotNull(expected);
		assertEquals("AWS4-HMAC-SHA256 Credential=access/20260101/us-east-1/para/aws4_request, "
				+ "SignedHeaders=host;x-amz-date, "
				+ "Signature=5b2c4654bfeff6a4ca42b2d50f605aa03d5843dbd1e589f0f1ef79baf90e8a4e", expected);
		assertEquals(expected, actual);
	}
}
