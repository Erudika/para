/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * For issues and patches go to: https://github.com/erudika
 */
package com.erudika.para.server.security.filters;

import com.erudika.para.core.Sysprop;
import com.erudika.para.core.User;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;

public class MicrosoftAuthFilterTest {

	private static Map<String, Object> profile(String mail, String upn) {
		Map<String, Object> profile = new HashMap<>();
		profile.put("mail", mail);
		profile.put("userPrincipalName", upn);
		return profile;
	}

	@Test
	public void testMutableMailIsNeverUsed() {
		assertEquals("someone@other-tenant.onmicrosoft.com",
				MicrosoftAuthFilter.getEmail(profile("admin@example.com", "someone@other-tenant.onmicrosoft.com")));
		assertEquals("attacker@corp.example",
				MicrosoftAuthFilter.getEmail(profile("admin@corp.example", "attacker@corp.example")));
		assertEquals("jane@corp.example",
				MicrosoftAuthFilter.getEmail(profile("jane.doe@corp.example", "jane@corp.example")));
	}

	@Test
	public void testMissingOrInvalidUserPrincipalName() {
		assertEquals("jane@outlook.com", MicrosoftAuthFilter.getEmail(profile(null, "jane@outlook.com")));
		assertEquals("jane@outlook.com", MicrosoftAuthFilter.getEmail(profile("", "jane@outlook.com")));
		assertNull(MicrosoftAuthFilter.getEmail(profile("admin@example.com", null)));
		assertNull(MicrosoftAuthFilter.getEmail(profile("admin@example.com", "not-an-email")));
	}

	@Test
	public void testMismatchedEmailDetection() {
		User user = new User("u1");
		user.setEmail("admin@example.com");
		user.setIdentifier("ms:attacker");
		assertTrue(MicrosoftAuthFilter.hasMismatchedEmail(user, "ms:attacker", "someone@other.tenant"));
		assertFalse(MicrosoftAuthFilter.hasMismatchedEmail(user, "ms:attacker", "admin@example.com"));
		assertFalse(MicrosoftAuthFilter.hasMismatchedEmail(user, "ms:other", "someone@other.tenant"));
		user.setEmail(null);
		assertFalse(MicrosoftAuthFilter.hasMismatchedEmail(user, "ms:attacker", "someone@other.tenant"));
	}

	@Test
	public void testFallbackIdentifierSelection() {
		Sysprop msId = new Sysprop("ms:attacker");
		Sysprop email = new Sysprop("admin@example.com");
		Sysprop facebook = new Sysprop("fb:123");
		assertEquals("admin@example.com", MicrosoftAuthFilter.chooseFallbackIdentifier(
				Arrays.asList(msId, email, facebook), "ms:attacker"));
		assertEquals("fb:123", MicrosoftAuthFilter.chooseFallbackIdentifier(
				Arrays.asList(msId, facebook), "ms:attacker"));
		assertEquals("ms:original", MicrosoftAuthFilter.chooseFallbackIdentifier(
				Arrays.asList(msId, new Sysprop("ms:original")), "ms:attacker"));
		assertNull(MicrosoftAuthFilter.chooseFallbackIdentifier(
				Collections.singletonList(msId), "ms:attacker"));
	}

	@Test
	public void testTokenClaimsValidation() {
		Map<String, Object> claims = new HashMap<>();
		claims.put("azp", "client-id");
		claims.put("tid", "11111111-1111-1111-1111-111111111111");
		assertTrue(MicrosoftAuthFilter.validateTokenClaims(claims, "client-id", "common"));
		assertTrue(MicrosoftAuthFilter.validateTokenClaims(claims, "client-id",
				"11111111-1111-1111-1111-111111111111"));
		assertFalse(MicrosoftAuthFilter.validateTokenClaims(claims, "other-client-id", "common"));
		assertFalse(MicrosoftAuthFilter.validateTokenClaims(claims, "client-id",
				"22222222-2222-2222-2222-222222222222"));

		Map<String, Object> v1Claims = new HashMap<>();
		v1Claims.put("appid", "client-id");
		assertTrue(MicrosoftAuthFilter.validateTokenClaims(v1Claims, "client-id", "common"));
		assertFalse(MicrosoftAuthFilter.validateTokenClaims(new HashMap<>(), "client-id", "common"));
	}

	@Test
	public void testTokenClaimsDecoding() {
		String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
				"{\"azp\":\"client-id\",\"tid\":\"tenant-id\"}".getBytes(StandardCharsets.UTF_8));
		Map<String, Object> claims = MicrosoftAuthFilter.getTokenClaims("header." + payload + ".signature");
		assertNotNull(claims);
		assertEquals("client-id", claims.get("azp"));
		assertEquals("tenant-id", claims.get("tid"));
		assertTrue(MicrosoftAuthFilter.getTokenClaims("opaque-token").isEmpty());
	}

	@Test
	public void testGravatarWithBlankEmail() {
		assertNotNull(MicrosoftAuthFilter.getGravatar(null));
		assertNotNull(MicrosoftAuthFilter.getGravatar(""));
	}
}
