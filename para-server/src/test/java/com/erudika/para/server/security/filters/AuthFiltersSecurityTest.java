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

import com.erudika.para.core.App;
import com.erudika.para.core.User;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.persistence.MockDAO;
import com.erudika.para.core.search.Search;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.SimpleAuthenticationFailureHandler;
import com.erudika.para.server.security.SimpleAuthenticationSuccessHandler;
import com.erudika.para.server.security.UserAuthentication;
import tools.jackson.databind.ObjectReader;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import org.mockito.Mockito;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.Authentication;

class AuthFiltersSecurityTest {

	private DAO originalDao;
	private Search originalSearch;
	private DAO dao;
	private Search search;

	@BeforeEach
	void setUp() {
		originalDao = CoreUtils.getInstance().getDao();
		originalSearch = CoreUtils.getInstance().getSearch();
		dao = new MockDAO();
		search = Mockito.mock(Search.class);
		CoreUtils.getInstance().setDao(dao);
		CoreUtils.getInstance().setSearch(search);
	}

	@AfterEach
	void tearDown() {
		CoreUtils.getInstance().setDao(originalDao);
		CoreUtils.getInstance().setSearch(originalSearch);
	}

	private App newApp() {
		App app = new App("sec-" + Utils.getNewId());
		app.setSecret("0123456789abcdef0123456789abcdef");
		return app;
	}

	private App registerAppWithSettings(Map<String, String> settings) {
		App app = newApp();
		settings.forEach(app::addSetting);
		assertNotNull(dao.create(app));
		return app;
	}

	private User newVictim(App app, String email) {
		User victim = new User("victim-" + Utils.getNewId());
		victim.setAppid(app.getAppIdentifier());
		victim.setEmail(email);
		victim.setIdentifier(Config.GITHUB_PREFIX + Utils.getNewId());
		victim.setPassword(Utils.generateSecurityToken());
		assertNotNull(victim.create(false));
		return victim;
	}

	@Test
	void testGoogleRequiresVerifiedEmail() {
		Map<String, Object> profile = new HashMap<>();
		profile.put("email", "user@example.com");
		assertNull(GoogleAuthFilter.getVerifiedEmail(profile));

		profile.put("email_verified", false);
		assertNull(GoogleAuthFilter.getVerifiedEmail(profile));

		profile.put("email_verified", "false");
		assertNull(GoogleAuthFilter.getVerifiedEmail(profile));

		profile.put("email_verified", true);
		assertEquals("user@example.com", GoogleAuthFilter.getVerifiedEmail(profile));

		profile.put("email_verified", "true");
		assertEquals("user@example.com", GoogleAuthFilter.getVerifiedEmail(profile));

		profile.put("email", "not-an-email");
		assertNull(GoogleAuthFilter.getVerifiedEmail(profile));
	}

	@Test
	void testGoogleTokenClaimsValidation() {
		Map<String, Object> claims = new HashMap<>();
		claims.put("iss", "https://accounts.google.com");
		claims.put("aud", "client-id");
		assertTrue(GoogleAuthFilter.validateTokenClaims(claims, "client-id"));
		assertFalse(GoogleAuthFilter.validateTokenClaims(claims, "other-client-id"));
		assertFalse(GoogleAuthFilter.validateTokenClaims(claims, ""));

		claims.put("aud", Arrays.asList("other-client-id", "client-id"));
		assertTrue(GoogleAuthFilter.validateTokenClaims(claims, "client-id"));

		claims.put("iss", "https://attacker.example");
		assertFalse(GoogleAuthFilter.validateTokenClaims(claims, "client-id"));

		Map<String, Object> noAudience = new HashMap<>();
		noAudience.put("iss", "accounts.google.com");
		assertFalse(GoogleAuthFilter.validateTokenClaims(noAudience, "client-id"));
	}

	@Test
	void testGitHubSelectsOnlyVerifiedEmail() {
		Map<String, Object> unverifiedPrimary = new HashMap<>();
		unverifiedPrimary.put("email", "victim@example.com");
		unverifiedPrimary.put("primary", true);
		unverifiedPrimary.put("verified", false);

		Map<String, Object> verifiedSecondary = new HashMap<>();
		verifiedSecondary.put("email", "owner@example.com");
		verifiedSecondary.put("primary", false);
		verifiedSecondary.put("verified", true);

		assertEquals("owner@example.com",
				GitHubAuthFilter.selectVerifiedEmail(Arrays.asList(unverifiedPrimary, verifiedSecondary)));
		assertEquals("owner@example.com",
				GitHubAuthFilter.selectVerifiedEmail(Collections.singletonList(verifiedSecondary)));

		Map<String, Object> verifiedPrimary = new HashMap<>(verifiedSecondary);
		verifiedPrimary.put("primary", true);
		assertEquals("owner@example.com",
				GitHubAuthFilter.selectVerifiedEmail(Arrays.asList(verifiedSecondary, verifiedPrimary)));
		assertNull(GitHubAuthFilter.selectVerifiedEmail(Collections.singletonList(unverifiedPrimary)));
	}

	@Test
	void testFacebookAccessTokenParsing() throws Exception {
		ParaObjectUtils.JsonReader reader = ParaObjectUtils.jsonReader(Map.class);
		assertEquals("abc", FacebookAuthFilter.parseAccessToken("access_token=abc", reader));
		assertEquals("abc", FacebookAuthFilter.parseAccessToken("access_token=abc&expires=3600", reader));
		assertEquals("abc", FacebookAuthFilter.parseAccessToken("{\"access_token\":\"abc\"}", reader));
		assertNull(FacebookAuthFilter.parseAccessToken("other=value", reader));
		assertNull(FacebookAuthFilter.parseAccessToken("{\"error\":\"invalid\"}", reader));
		assertNull(FacebookAuthFilter.parseAccessToken("", reader));
		assertNull(FacebookAuthFilter.parseAccessToken(null, reader));
	}

	@Test
	void testSlackIdentifierIsConsistentAcrossLookupAndCreation() {
		Map<String, Object> team = new HashMap<>();
		team.put("id", "T123");
		team.put("name", "Acme Works");
		String identifier = SlackAuthFilter.getIdentifier("U123", team);
		assertTrue(identifier.startsWith(Config.SLACK_PREFIX + "U123" + ":"));
		assertEquals(identifier, SlackAuthFilter.getIdentifier("U123", team));
		assertEquals(Config.SLACK_PREFIX + "U123:default", SlackAuthFilter.getIdentifier("U123", null));
	}

	@Test
	void testProviderUpdateNeverOverwritesExistingEmail() throws Exception {
		Method method = GoogleAuthFilter.class.getDeclaredMethod("updateUserInfo",
				User.class, String.class, String.class, String.class);
		method.setAccessible(true);
		GoogleAuthFilter filter = new GoogleAuthFilter("/google_auth");

		User existing = new User("existing-" + Utils.getNewId());
		existing.setEmail("original@example.com");
		existing.setName("Same Name");
		existing.setPicture("https://example.com/pic");
		assertEquals(Boolean.FALSE, method.invoke(filter, existing,
				"https://example.com/pic", "attacker@example.com", "Same Name"));
		assertEquals("original@example.com", existing.getEmail());

		User blankEmail = new User("blank-" + Utils.getNewId());
		blankEmail.setName("Same Name");
		blankEmail.setPicture("https://example.com/pic");
		assertEquals(Boolean.TRUE, method.invoke(filter, blankEmail,
				"https://example.com/pic", "owner@example.com", "Same Name"));
		assertEquals("owner@example.com", blankEmail.getEmail());
	}

	@Test
	@SuppressWarnings("unchecked")
	void testPasswordAuthDoesNotLinkByEmailBeforePasswordCheck() {
		App app = newApp();
		String appid = app.getAppIdentifier();
		User victim = newVictim(app, "victim@example.com");
		assertNull(dao.read(appid, victim.getEmail()));

		when(search.findTerms(eq(appid), eq(Utils.type(User.class)), anyMap(),
				eq(true), any(Pager.class))).thenReturn(Collections.singletonList(victim));

		PasswordAuthFilter filter = new PasswordAuthFilter("/password_auth");
		Authentication auth = filter.getOrCreateUser(app, "victim@example.com:Attacker:wrongpass");
		assertNull(auth);
		assertNull(dao.read(appid, victim.getEmail()));

		User storedVictim = dao.read(appid, victim.getId());
		assertNotNull(storedVictim);
		assertEquals(victim.getIdentifier(), storedVictim.getIdentifier());
	}

	@Test
	void testPasswordlessInvalidTokenHasNoSideEffects() throws Exception {
		App app = newApp();
		String appid = app.getAppIdentifier();
		User victim = newVictim(app, "victim@example.com");

		Date now = new Date();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.issueTime(now)
				.expirationTime(new Date(now.getTime() + 60000))
				.notBeforeTime(now)
				.claim(Config._EMAIL, victim.getEmail())
				.claim(Config._IDENTIFIER, "evil:123")
				.claim(Config._NAME, "Attacker")
				.build();
		SignedJWT forged = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
		forged.sign(new MACSigner("fedcba9876543210fedcba9876543210"));

		PasswordlessAuthFilter filter = new PasswordlessAuthFilter("/passwordless_auth");
		assertNull(filter.getOrCreateUser(app, forged.serialize()));
		assertNull(dao.read(appid, "evil:123"));

		User storedVictim = dao.read(appid, victim.getId());
		assertNotNull(storedVictim);
		assertEquals(victim.getIdentifier(), storedVictim.getIdentifier());
		assertEquals(victim.getEmail(), storedVictim.getEmail());
		verifyNoInteractions(search);
	}

	@Test
	void testPasswordlessInvalidRedirectUsesGenericBadRequest() throws Exception {
		App app = registerAppWithSettings(Map.of("returnto", "/relative"));
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setServletPath("/passwordless_auth");
		request.setParameter(Config._APPID, app.getAppIdentifier());
		MockHttpServletResponse response = new MockHttpServletResponse();
		assertNull(new PasswordlessAuthFilter("/passwordless_auth").attemptAuthentication(request, response));

		assertEquals(400, response.getStatus());
		assertEquals("", response.getContentAsString());
	}

	@Test
	void testSignInSuccessKeepsConfiguredTargetWhenAliasOriginDoesNotMatch() throws Exception {
		String configuredTarget = "https://app.example/done?view=welcome";
		App app = registerAppWithSettings(Map.of("signin_success", configuredTarget,
				"security.hosturl_aliases", "https://preview.example:8443"));
		var request = new MockHttpServletRequest();
		request.setParameter(Config._APPID, app.getAppIdentifier());
		var auth = new UserAuthentication(new AuthenticatedUserDetails(new User()));
		var handler = new SimpleAuthenticationSuccessHandler();
		for (String unapproved : Arrays.asList("https://preview.example", "http://preview.example:8443",
				"https://preview.example:8443/settings")) {
			request.setParameter("host_url", unapproved);
			var response = new MockHttpServletResponse();
			handler.onAuthenticationSuccess(request, response, auth);
			assertEquals(configuredTarget, response.getRedirectedUrl());
		}
		request.setParameter("host_url", "https://PREVIEW.example:8443");
		var response = new MockHttpServletResponse();
		handler.onAuthenticationSuccess(request, response, auth);
		assertEquals("https://preview.example:8443/done?view=welcome", response.getRedirectedUrl());
	}

	@Test
	void testSignInFailureUsesTheConfiguredAliasOriginFromState() throws Exception {
		App app = registerAppWithSettings(Map.of("signin_failure", "https://app.example/done?view=retry#form",
				"security.hosturl_aliases", "https://app.example, https://preview.example:8443/"));
		var request = new MockHttpServletRequest();
		request.setParameter("state", app.getAppIdentifier() + "|1");
		var response = new MockHttpServletResponse();
		new SimpleAuthenticationFailureHandler().onAuthenticationFailure(request, response,
				new BadCredentialsException("Sign-in failed"));

		assertEquals("https://preview.example:8443/done?view=retry#form", response.getRedirectedUrl());
	}

	@Test
	void testPasswordlessValidTokenStillWorks() throws Exception {
		App app = newApp();
		String appid = app.getAppIdentifier();
		String identifier = "pw:" + Utils.getNewId();

		Date now = new Date();
		JWTClaimsSet claims = new JWTClaimsSet.Builder()
				.issueTime(now)
				.expirationTime(new Date(now.getTime() + 60000))
				.notBeforeTime(now)
				.claim(Config._EMAIL, "owner@example.com")
				.claim(Config._IDENTIFIER, identifier)
				.claim(Config._NAME, "Owner")
				.build();
		SignedJWT token = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
		token.sign(new MACSigner(app.getSecret()));

		PasswordlessAuthFilter filter = new PasswordlessAuthFilter("/passwordless_auth");
		Authentication auth = filter.getOrCreateUser(app, token.serialize());
		assertNotNull(auth);
		User user = ((AuthenticatedUserDetails) auth.getPrincipal()).getUser();
		assertEquals(identifier, user.getIdentifier());
		assertNotNull(dao.read(appid, identifier));
	}

	@Test
	void testGenericOAuth2UsesAliasAndIgnoresUnsignedIdToken() throws Exception {
		App app = newApp();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		AtomicBoolean defaultProfileCalled = new AtomicBoolean(false);
		AtomicBoolean secondProfileCalled = new AtomicBoolean(false);
		server.createContext("/default-profile", exchange -> {
			defaultProfileCalled.set(true);
			byte[] body = "{\"sub\":\"default-id\"}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(body);
			}
		});
		server.createContext("/second-profile", exchange -> {
			secondProfileCalled.set(true);
			byte[] body = "{\"sub\":\"second-id\",\"email\":\"owner@example.com\",\"name\":\"Owner\"}"
					.getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(body);
			}
		});
		server.start();
		try {
			String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			app.addSetting("security.oauth.profile_url", baseUrl + "/default-profile");
			app.addSetting("security.oauthsecond.profile_url", baseUrl + "/second-profile");

			String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
					"{\"sub\":\"forged-id\",\"email\":\"victim@example.com\"}".getBytes(StandardCharsets.UTF_8));
			String unsignedIdToken = "eyJhbGciOiJub25lIn0." + payload + ".";
			GenericOAuth2Filter filter = new GenericOAuth2Filter("/oauth2_auth");
			Authentication auth = filter.getOrCreateUser(app, "access-token:refresh-token:" + unsignedIdToken,
					"second");
			assertNotNull(auth);
			User user = ((AuthenticatedUserDetails) auth.getPrincipal()).getUser();
			assertEquals(Config.OAUTH2_SECOND_PREFIX + "second-id", user.getIdentifier());
			assertEquals("owner@example.com", user.getEmail());
			assertTrue(secondProfileCalled.get());
			assertFalse(defaultProfileCalled.get());
		} finally {
			server.stop(0);
		}
	}

	@Test
	void testGenericOAuth2RejectsUnsignedIdTokenWithoutProfileSubject() throws Exception {
		App app = newApp();
		HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/profile", exchange -> {
			byte[] body = "{\"name\":\"No Subject\"}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, body.length);
			try (OutputStream os = exchange.getResponseBody()) {
				os.write(body);
			}
		});
		server.start();
		try {
			String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
			app.addSetting("security.oauth.profile_url", baseUrl + "/profile");

			String payload = Base64.getUrlEncoder().withoutPadding().encodeToString(
					"{\"sub\":\"forged-id\",\"email\":\"victim@example.com\"}".getBytes(StandardCharsets.UTF_8));
			String unsignedIdToken = "eyJhbGciOiJub25lIn0." + payload + ".";
			GenericOAuth2Filter filter = new GenericOAuth2Filter("/oauth2_auth");
			Authentication auth = filter.getOrCreateUser(app, "access-token:refresh-token:" + unsignedIdToken, "");
			assertNull(auth);
			assertNull(dao.read(app.getAppIdentifier(), "forged-id"));
			assertNull(dao.read(app.getAppIdentifier(), Config.OAUTH2_PREFIX + "forged-id"));
		} finally {
			server.stop(0);
		}
	}
}
