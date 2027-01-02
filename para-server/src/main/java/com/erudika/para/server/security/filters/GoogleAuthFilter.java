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
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.SecurityUtils;
import com.erudika.para.server.security.UserAuthentication;
import com.erudika.para.core.utils.ParaObjectUtils.JsonReader;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.apache.hc.core5.http.io.entity.StringEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;

/**
 * A filter that handles authentication requests to Google+ API.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class GoogleAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final Logger logger = LoggerFactory.getLogger(GoogleAuthFilter.class);

	private final CloseableHttpClient httpclient;
	private final JsonReader jreader;
	private static final String PROFILE_URL = "https://www.googleapis.com/oauth2/v3/userinfo";
	private static final String TOKEN_URL = "https://www.googleapis.com/oauth2/v4/token";
	private static final String PAYLOAD = "code={0}&redirect_uri={1}&client_id={2}"
			+ "&client_secret={3}&grant_type=authorization_code";
	/**
	 * The default filter mapping.
	 */
	public static final String GOOGLE_ACTION = "google_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public GoogleAuthFilter(final String defaultFilterProcessesUrl) {
		super(defaultFilterProcessesUrl);
		this.jreader = ParaObjectUtils.jsonReader(Map.class);
		int timeout = 30;
		this.httpclient = HttpClientBuilder.create().
				setDefaultRequestConfig(RequestConfig.custom().
						setConnectionRequestTimeout(timeout, TimeUnit.SECONDS).
						build()).
				build();
	}

	/**
	 * Handles an authentication request.
	 * @param request HTTP request
	 * @param response HTTP response
	 * @return an authentication object that contains the principal object if successful.
	 * @throws IOException ex
	 */
	@Override
	public Authentication attemptAuthentication(HttpServletRequest request, HttpServletResponse response)
			throws IOException {
		final String requestURI = request.getServletPath();
		Authentication userAuth = null;

		if (requestURI.endsWith(GOOGLE_ACTION)) {
			String authCode = request.getParameter("code");
			if (!StringUtils.isBlank(authCode)) {
				String appid = SecurityUtils.getAppidFromAuthRequest(request);
				String redirectURI = SecurityUtils.getRedirectUrl(request);
				App app = Para.getDAO().read(App.id(appid == null ? Para.getConfig().getRootAppIdentifier() : appid));
				String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.GPLUS_PREFIX);
				String entity = Utils.formatMessage(PAYLOAD, authCode, Utils.urlEncode(redirectURI), keys[0], keys[1]);

				HttpPost tokenPost = new HttpPost(TOKEN_URL);
				tokenPost.setHeader(HttpHeaders.CONTENT_TYPE, "application/x-www-form-urlencoded");
				tokenPost.setEntity(new StringEntity(entity));
				userAuth = httpclient.execute(tokenPost, (resp1) -> {
					if (resp1 != null && resp1.getEntity() != null) {
						Map<String, Object> token = jreader.readValue(resp1.getEntity().getContent());
						if (token != null && token.containsKey("access_token")) {
							return getOrCreateUser(app, (String) token.get("access_token"));
						} else {
							logger.info("Authentication request failed with status '" +
									resp1.getReasonPhrase() + "' - " + token);
						}
						EntityUtils.consumeQuietly(resp1.getEntity());
					} else {
						logger.info("Authentication request failed with status '" +
								(resp1 != null ? resp1.getReasonPhrase() : "null") +
								"' and empty response body.");
					}
					return null;
				});
			}
		}

		return SecurityUtils.checkIfActive(userAuth, true);
	}

	/**
	 * Calls the Google+ API to get the user profile using a given access token.
	 * @param app the app where the user will be created, use null for root app
	 * @param accessToken access token
	 * @return {@link UserAuthentication} object or null if something went wrong
	 * @throws IOException ex
	 */
	public Authentication getOrCreateUser(App app, String accessToken) throws IOException {
		if (accessToken == null) {
			return SecurityUtils.checkIfActive(null, false);
		}
		if (!isTokenIssuedForApp(app, accessToken)) {
			logger.warn("Authentication failed: Google token was issued for a different application.");
			return SecurityUtils.checkIfActive(null, false);
		}
		HttpGet profileGet = new HttpGet(PROFILE_URL);
		profileGet.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
		return httpclient.execute(profileGet, (resp2) -> {
			UserAuthentication userAuth = null;
			User user = new User();
			Map<String, Object> profile = null;

			HttpEntity respEntity = resp2.getEntity();
			if (respEntity != null) {
				profile = jreader.readValue(respEntity.getContent());
				EntityUtils.consumeQuietly(respEntity);
			}

			if (profile != null && StringUtils.isNotBlank(getString(profile, "sub"))) {
				String googleSubId = getString(profile, "sub");
				String pic = getString(profile, "picture");
				String email = getVerifiedEmail(profile);
				String name = getString(profile, "name");

				user.setAppid(getAppid(app));
				user.setIdentifier(Config.GPLUS_PREFIX.concat(googleSubId));
				user.setEmail(email);
				// Only the immutable Google subject id may identify an account.
				user = User.readUserForIdentifier(user, false);
				if (user == null) {
					//user is new
					user = new User();
					user.setActive(true);
					user.setAppid(getAppid(app));
					user.setEmail(StringUtils.isBlank(email) ? Utils.getNewId() + "@google.com" : email);
					user.setName(StringUtils.isBlank(name) ? "No Name" : name);
					user.setPassword(Utils.generateSecurityToken());
					user.setPicture(getPicture(pic));
					user.setIdentifier(Config.GPLUS_PREFIX.concat(googleSubId));
					String id = user.create(false);
					if (id == null) {
						throw new AuthenticationServiceException("Authentication failed: cannot create new user.");
					}
				} else {
					if (updateUserInfo(user, pic, email, name)) {
						user.update();
					}
				}
				userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
			} else {
				logger.info("Authentication request failed because user profile doesn't contain the expected attributes");
			}
			return SecurityUtils.checkIfActive(userAuth, false);
		});
	}

	private boolean updateUserInfo(User user, String pic, String email, String name) {
		String picture = getPicture(pic);
		boolean update = false;
		if (!Strings.CS.equals(user.getPicture(), picture)) {
			user.setPicture(picture);
			update = true;
		}
		if (StringUtils.isBlank(user.getEmail()) && !StringUtils.isBlank(email)) {
			user.setEmail(email);
			update = true;
		}
		if (!StringUtils.isBlank(name) && !Strings.CS.equals(user.getName(), name)) {
			user.setName(name);
			update = true;
		}
		return update;
	}

	private static String getPicture(String pic) {
		if (pic != null) {
			if (pic.contains("?")) {
				// user picture migth contain size parameters - remove them
				return pic.substring(0, pic.indexOf('?'));
			} else {
				return pic;
			}
		}
		return null;
	}

	static String getVerifiedEmail(Map<String, Object> profile) {
		if (profile == null || !isEmailVerified(profile.get("email_verified"))) {
			return null;
		}
		String email = getString(profile, "email");
		return Utils.isValidEmail(email) ? email : null;
	}

	static boolean isEmailVerified(Object verified) {
		return Boolean.TRUE.equals(verified) ||
				(verified instanceof String && "true".equalsIgnoreCase(((String) verified).trim()));
	}

	private boolean isTokenIssuedForApp(App app, String accessToken) {
		Map<String, Object> claims = getTokenClaims(accessToken);
		if (claims == null || claims.isEmpty()) {
			logger.debug("Google access token is not a JWT - skipping token claim checks.");
			return true;
		}
		String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.GPLUS_PREFIX);
		String expectedClientId = (keys != null && keys.length > 0) ? keys[0] : "";
		return validateTokenClaims(claims, expectedClientId);
	}

	static Map<String, Object> getTokenClaims(String accessToken) {
		if (StringUtils.isBlank(accessToken) || !accessToken.contains(".")) {
			return Collections.emptyMap();
		}
		String[] parts = accessToken.split("\\.");
		if (parts.length < 2) {
			return Collections.emptyMap();
		}
		try {
			byte[] payload = Base64.getUrlDecoder().decode(parts[1]);
			Map<String, Object> claims = ParaObjectUtils.jsonReader(Map.class)
					.readValue(new String(payload, StandardCharsets.UTF_8));
			return claims == null ? Collections.emptyMap() : claims;
		} catch (Exception e) {
			logger.debug("Could not decode Google token claims.", e);
			return Collections.emptyMap();
		}
	}

	static boolean validateTokenClaims(Map<String, Object> claims, String expectedClientId) {
		if (claims == null || claims.isEmpty()) {
			return false;
		}
		String issuer = getString(claims, "iss");
		if (StringUtils.isNotBlank(issuer) && !Strings.CI.equalsAny(issuer,
				"accounts.google.com", "https://accounts.google.com")) {
			return false;
		}
		if (StringUtils.isBlank(expectedClientId)) {
			return false;
		}
		Object audience = claims.get("aud");
		if (audience instanceof Collection<?>) {
			for (Object item : (Collection<?>) audience) {
				if (expectedClientId.equals(String.valueOf(item))) {
					return true;
				}
			}
		} else if (expectedClientId.equals(String.valueOf(audience))) {
			return true;
		}
		return Strings.CS.equals(expectedClientId, getString(claims, "azp"));
	}

	private static String getString(Map<String, Object> map, String key) {
		Object value = map == null ? null : map.get(key);
		return value == null ? null : value.toString();
	}

	private String getAppid(App app) {
		return (app == null) ? null : app.getAppIdentifier();
	}
}
