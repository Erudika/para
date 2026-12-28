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
package com.erudika.para.security;

import com.erudika.para.core.App;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.server.security.JWTRestfulAuthFilter;
import com.erudika.para.server.security.filters.AmazonAuthFilter;
import com.erudika.para.server.security.filters.FacebookAuthFilter;
import com.erudika.para.server.security.filters.GenericOAuth2Filter;
import com.erudika.para.server.security.filters.GitHubAuthFilter;
import com.erudika.para.server.security.filters.GoogleAuthFilter;
import com.erudika.para.server.security.filters.LdapAuthFilter;
import com.erudika.para.server.security.filters.LinkedInAuthFilter;
import com.erudika.para.server.security.filters.MicrosoftAuthFilter;
import com.erudika.para.server.security.filters.PasswordAuthFilter;
import com.erudika.para.server.security.filters.PasswordlessAuthFilter;
import com.erudika.para.server.security.filters.SlackAuthFilter;
import com.erudika.para.server.security.filters.TwitterAuthFilter;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OAuth2JwtAuthTest {

	private DAO originalDao;
	private App app;

	@BeforeEach
	void setUp() {
		originalDao = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		CoreUtils.getInstance().setDao(dao);
		app = new App("t1");
		when(dao.read(App.id("t1"))).thenReturn(app);
	}

	@AfterEach
	void tearDown() {
		CoreUtils.getInstance().setDao(originalDao);
	}

	@Test
	void clientIdTokenIsRemovedForAllOAuth2Providers() throws Exception {
		configureOAuth2Keys();
		assertIdTokenRemoved("oauth2", null);
		assertIdTokenRemoved("oauth2second", "second");
		assertIdTokenRemoved("oauth2third", "third");
	}

	@Test
	void accessTokenWithoutIdTokenIsPassedThrough() throws Exception {
		configureOAuth2Keys();
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		postJwtAuth(oauth2, "oauth2", "access:refresh");
		verify(oauth2).getOrCreateUser(app, "access:refresh");
	}

	@Test
	void unconfiguredProvidersAreRejected() throws Exception {
		for (String provider : Arrays.asList("facebook", "google", "github", "linkedin", "twitter",
				"microsoft", "slack", "amazon", "oauth2", "oauth2second", "oauth2third", "ldap",
				"saml", "unknown")) {
			MockHttpServletResponse response = postJwtAuth(provider, "token", new JWTRestfulAuthFilter(null,
					null, null, null, null, null, null, null, null, null, null, null, null));
			assertEquals(403, response.getStatus(), provider);
		}
	}

	@Test
	void incompleteProviderConfigurationIsRejected() throws Exception {
		app.addSetting("ms_app_id", "client-id");
		MicrosoftAuthFilter microsoft = Mockito.mock(MicrosoftAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("microsoft", "token", filterWithMicrosoft(microsoft));
		assertEquals(403, response.getStatus());
		verify(microsoft, never()).getOrCreateUser(app, "token");
	}

	@Test
	void blankProviderCredentialsAreRejected() throws Exception {
		app.addSetting("ms_app_id", "");
		app.addSetting("ms_secret", "");
		MicrosoftAuthFilter microsoft = Mockito.mock(MicrosoftAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("microsoft", "token", filterWithMicrosoft(microsoft));
		assertEquals(403, response.getStatus());
		verify(microsoft, never()).getOrCreateUser(app, "token");
	}

	@Test
	void configuredMicrosoftProviderIsAllowed() throws Exception {
		app.addSetting("ms_app_id", "client-id");
		app.addSetting("ms_secret", "client-secret");
		MicrosoftAuthFilter microsoft = Mockito.mock(MicrosoftAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("microsoft", "token", filterWithMicrosoft(microsoft));
		verify(microsoft).getOrCreateUser(app, "token");
		assertEquals(400, response.getStatus());
	}

	@Test
	void providerNamesAreCaseInsensitive() throws Exception {
		app.addSetting("ms_app_id", "client-id");
		app.addSetting("ms_secret", "client-secret");
		MicrosoftAuthFilter microsoft = Mockito.mock(MicrosoftAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("MICROSOFT", "token", filterWithMicrosoft(microsoft));
		verify(microsoft).getOrCreateUser(app, "token");
		assertEquals(400, response.getStatus());
	}

	@Test
	void configuredSocialProvidersAreAllowed() throws Exception {
		String[][] providers = {
			{"facebook", "fb"},
			{"google", "gp"},
			{"github", "gh"},
			{"linkedin", "in"},
			{"twitter", "tw"},
			{"slack", "sl"},
			{"amazon", "az"}
		};
		for (String[] provider : providers) {
			app.getSettings().clear();
			app.addSetting(provider[1] + "_app_id", "id");
			app.addSetting(provider[1] + "_secret", "secret");
			MockHttpServletResponse response = postJwtAuth(provider[0], "token",
					filterForProvider(provider[0]));
			assertEquals(400, response.getStatus(), provider[0]);
		}
	}

	@Test
	void incompleteGenericOAuth2ConfigurationIsRejected() throws Exception {
		app.addSetting("oa2_app_id", "id");
		app.addSetting("oa2_secret", "secret");
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		MockHttpServletResponse response = postJwtAuth("oauth2", "token", filterWithOAuth2(oauth2));
		assertEquals(403, response.getStatus());
		verify(oauth2, never()).getOrCreateUser(app, "token");
	}

	@Test
	void invalidGenericOAuth2UrlsAreRejected() throws Exception {
		configureOAuth2Keys();
		app.addSetting("security.oauth.profile_url", "not-a-url");
		app.addSetting("security.oauth.token_url", "https://example.com/token");
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		MockHttpServletResponse response = postJwtAuth("oauth2", "token", filterWithOAuth2(oauth2));
		assertEquals(403, response.getStatus());
		verify(oauth2, never()).getOrCreateUser(app, "token");
	}

	@Test
	void configuredGenericOAuth2ProviderIsAllowed() throws Exception {
		configureOAuth2Keys();
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		MockHttpServletResponse response = postJwtAuth("oauth2", "token", filterWithOAuth2(oauth2));
		verify(oauth2).getOrCreateUser(app, "token");
		assertEquals(400, response.getStatus());
	}

	@Test
	void configuredLdapProviderIsAllowed() throws Exception {
		app.addSetting("security.ldap.server_url", "ldap://localhost:8389");
		LdapAuthFilter ldap = Mockito.mock(LdapAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("ldap", "uid:pass", new JWTRestfulAuthFilter(null,
				null, null, null, null, null, null, null, null, null, ldap, null, null));
		verify(ldap).getOrCreateUser(app, "uid:pass");
		assertEquals(400, response.getStatus());
	}

	@Test
	void passwordProviderCanBeDisabled() throws Exception {
		app.addSetting("password_auth_enabled", "false");
		PasswordAuthFilter password = Mockito.mock(PasswordAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("password", "email@example.com::secret",
				new JWTRestfulAuthFilter(null, null, null, null, null, null, null, null, null, null,
						null, password, null));
		assertEquals(403, response.getStatus());
		verify(password, never()).getOrCreateUser(app, "email@example.com::secret");
	}

	@Test
	void passwordProviderIsEnabledByDefault() throws Exception {
		PasswordAuthFilter password = Mockito.mock(PasswordAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("password", "email@example.com::secret",
				new JWTRestfulAuthFilter(null, null, null, null, null, null, null, null, null, null,
						null, password, null));
		verify(password).getOrCreateUser(app, "email@example.com::secret");
		assertEquals(400, response.getStatus());
	}

	@Test
	void passwordlessProviderRequiresAppSecret() throws Exception {
		PasswordlessAuthFilter passwordless = Mockito.mock(PasswordlessAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("passwordless", "jwt-token",
				new JWTRestfulAuthFilter(null, null, null, null, null, null, null, null, null, null,
						null, null, passwordless));
		assertEquals(403, response.getStatus());
		verify(passwordless, never()).getOrCreateUser(app, "jwt-token");
	}

	@Test
	void configuredPasswordlessProviderIsAllowed() throws Exception {
		app.addSetting("app_secret_key", "secret");
		PasswordlessAuthFilter passwordless = Mockito.mock(PasswordlessAuthFilter.class);
		MockHttpServletResponse response = postJwtAuth("passwordless", "jwt-token",
				new JWTRestfulAuthFilter(null, null, null, null, null, null, null, null, null, null,
						null, null, passwordless));
		verify(passwordless).getOrCreateUser(app, "jwt-token");
		assertEquals(400, response.getStatus());
	}

	private void configureOAuth2Keys() {
		app.addSetting("oa2_app_id", "id");
		app.addSetting("oa2_secret", "secret");
		app.addSetting("security.oauth.profile_url", "https://example.com/profile");
		app.addSetting("security.oauth.token_url", "https://example.com/token");
		app.addSetting("oa2second_app_id", "id2");
		app.addSetting("oa2second_secret", "secret2");
		app.addSetting("security.oauthsecond.profile_url", "https://example.com/profile2");
		app.addSetting("security.oauthsecond.token_url", "https://example.com/token2");
		app.addSetting("oa2third_app_id", "id3");
		app.addSetting("oa2third_secret", "secret3");
		app.addSetting("security.oauththird.profile_url", "https://example.com/profile3");
		app.addSetting("security.oauththird.token_url", "https://example.com/token3");
	}

	private void assertIdTokenRemoved(String provider, String alias) throws Exception {
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		String token = "access:refresh:forged.payload.signature";
		postJwtAuth(oauth2, provider, token);
		if (alias == null) {
			verify(oauth2).getOrCreateUser(app, "access:refresh");
			verify(oauth2, never()).getOrCreateUser(app, token);
		} else {
			verify(oauth2).getOrCreateUser(app, "access:refresh", alias);
			verify(oauth2, never()).getOrCreateUser(app, token, alias);
		}
	}

	private void postJwtAuth(GenericOAuth2Filter oauth2, String provider, String token) throws Exception {
		postJwtAuth(provider, token, filterWithOAuth2(oauth2));
	}

	private JWTRestfulAuthFilter filterWithOAuth2(GenericOAuth2Filter oauth2) {
		return new JWTRestfulAuthFilter(null, null, null, null, null, null,
				null, null, null, oauth2, null, null, null);
	}

	private JWTRestfulAuthFilter filterWithMicrosoft(MicrosoftAuthFilter microsoft) {
		return new JWTRestfulAuthFilter(null, null, null, null, null, null,
				microsoft, null, null, null, null, null, null);
	}

	private JWTRestfulAuthFilter filterForProvider(String provider) {
		return switch (provider) {
			case "facebook" -> new JWTRestfulAuthFilter(null, Mockito.mock(FacebookAuthFilter.class),
					null, null, null, null, null, null, null, null, null, null, null);
			case "google" -> new JWTRestfulAuthFilter(null, null, Mockito.mock(GoogleAuthFilter.class),
					null, null, null, null, null, null, null, null, null, null);
			case "github" -> new JWTRestfulAuthFilter(null, null, null, Mockito.mock(GitHubAuthFilter.class),
					null, null, null, null, null, null, null, null, null);
			case "linkedin" -> new JWTRestfulAuthFilter(null, null, null, null,
					Mockito.mock(LinkedInAuthFilter.class), null, null, null, null, null, null, null, null);
			case "twitter" -> new JWTRestfulAuthFilter(null, null, null, null, null,
					Mockito.mock(TwitterAuthFilter.class), null, null, null, null, null, null, null);
			case "microsoft" -> new JWTRestfulAuthFilter(null, null, null, null, null, null,
					Mockito.mock(MicrosoftAuthFilter.class), null, null, null, null, null, null);
			case "slack" -> new JWTRestfulAuthFilter(null, null, null, null, null, null, null,
					Mockito.mock(SlackAuthFilter.class), null, null, null, null, null);
			case "amazon" -> new JWTRestfulAuthFilter(null, null, null, null, null, null, null, null,
					Mockito.mock(AmazonAuthFilter.class), null, null, null, null);
			default -> throw new IllegalArgumentException(provider);
		};
	}

	private MockHttpServletResponse postJwtAuth(String provider, String token, JWTRestfulAuthFilter filter)
			throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jwt_auth");
		request.setServletPath("/jwt_auth");
		request.setContentType("application/json");
		request.setContent(("{\"provider\":\"" + provider + "\",\"appid\":\"t1\",\"token\":\"" + token + "\"}")
				.getBytes(StandardCharsets.UTF_8));
		MockHttpServletResponse response = new MockHttpServletResponse();
		filter.doFilter(request, response, (req, res) -> { });
		return response;
	}
}
