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
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.User;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.CoreUtils;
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
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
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
 * A filter that handles authentication requests to Microsoft.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class MicrosoftAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final Logger logger = LoggerFactory.getLogger(MicrosoftAuthFilter.class);

	private final CloseableHttpClient httpclient;
	private final JsonReader jreader;
	private static final String PROFILE_URL = "https://graph.microsoft.com/v1.0/me";
	private static final String PHOTO_URL = "https://graph.microsoft.com/v1.0/me/photo/$value";
	private static final String TOKEN_URL = "https://login.microsoftonline.com/{0}/oauth2/v2.0/token";
	private static final String PAYLOAD = "code={0}&redirect_uri={1}"
			+ "&scope=https%3A%2F%2Fgraph.microsoft.com%2Fuser.read&client_id={2}"
			+ "&client_secret={3}&grant_type=authorization_code";
	/**
	 * The default filter mapping.
	 */
	public static final String MICROSOFT_ACTION = "microsoft_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public MicrosoftAuthFilter(final String defaultFilterProcessesUrl) {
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

		if (requestURI.endsWith(MICROSOFT_ACTION)) {
			String authCode = request.getParameter("code");
			if (!StringUtils.isBlank(authCode)) {
				String appid = SecurityUtils.getAppidFromAuthRequest(request);
				String redirectURI = SecurityUtils.getRedirectUrl(request);
				App app = Para.getDAO().read(App.id(appid == null ? Para.getConfig().getRootAppIdentifier() : appid));
				String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.MICROSOFT_PREFIX);
				String entity = Utils.formatMessage(PAYLOAD, authCode, Utils.urlEncode(redirectURI), keys[0], keys[1]);

				HttpPost tokenPost = new HttpPost(Utils.formatMessage(TOKEN_URL,
						Para.getConfig().getSettingForApp(app, "ms_tenant_id", "common")));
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
	 * Calls the Microsoft Graph API to get the user profile using a given access token.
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
			logger.warn("Authentication failed: Microsoft token was issued for a different application or tenant.");
			return SecurityUtils.checkIfActive(null, false);
		}
		HttpGet profileGet = new HttpGet(PROFILE_URL);
		profileGet.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
		profileGet.setHeader(HttpHeaders.ACCEPT, "application/json");
		return httpclient.execute(profileGet, (resp2) -> {
			UserAuthentication userAuth = null;
			User user = new User();
			Map<String, Object> profile = null;

			HttpEntity respEntity = resp2.getEntity();
			if (respEntity != null) {
				profile = jreader.readValue(respEntity.getContent());
				EntityUtils.consumeQuietly(respEntity);
			}

			if (profile != null && profile.containsKey("id")) {
				String microsoftId = (String) profile.get("id");
				String email = getEmail(profile);
				String name = (String) profile.get("displayName");
				String identifier = Config.MICROSOFT_PREFIX + microsoftId;

				user.setAppid(getAppid(app));
				user.setIdentifier(identifier);
				user.setEmail(email);
				// Never link a Microsoft account to an existing user by email. The immutable
				// Microsoft object id is the only account identity accepted from this provider.
				user = User.readUserForIdentifier(user, false);
				if (user != null && hasMismatchedEmail(user, identifier, email)) {
					if (unlinkMicrosoftIdentifier(user, identifier)) {
						user = null;
					}
				}
				if (user == null) {
					user = createNewUser(app, identifier, email, name, accessToken);
				} else {
					if (updateUserInfo(user, email, name, accessToken, getAppid(app))) {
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

	private User createNewUser(App app, String identifier, String email, String name, String accessToken)
			throws IOException {
		User user = new User(Utils.getNewId());
		user.setActive(true);
		user.setAppid(getAppid(app));
		user.setEmail(StringUtils.isBlank(email) ? Utils.getNewId() + "@windowslive.com" : email);
		user.setName(StringUtils.isBlank(name) ? "No Name" : name);
		user.setPassword(Utils.generateSecurityToken());
		user.setPicture(getPicture(getAppid(app), user.getId(), accessToken, user.getEmail()));
		user.setIdentifier(identifier);
		String id = user.create(false);
		if (id == null) {
			throw new AuthenticationServiceException("Authentication failed: cannot create new user.");
		}
		return user;
	}

	private boolean updateUserInfo(User user, String email, String name, String accessToken, String appid) throws IOException {
		String picture = getPicture(appid, user.getId(), accessToken, StringUtils.defaultIfBlank(user.getEmail(), email));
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

	private boolean unlinkMicrosoftIdentifier(User user, String identifier) {
		String appid = user.getAppid();
		List<Sysprop> identifiers = CoreUtils.getInstance().getSearch().findTerms(appid,
				Utils.type(Sysprop.class), Collections.singletonMap(Config._CREATORID, user.getId()), true);
		String fallback = chooseFallbackIdentifier(identifiers, identifier);
		if (fallback == null) {
			logger.warn("Could not unlink Microsoft identifier '{}' from user '{}' - no other identifier found.",
					identifier, user.getId());
			return false;
		}
		Sysprop linked = CoreUtils.getInstance().getDao().read(appid, identifier);
		if (linked != null && Strings.CS.equals(linked.getCreatorid(), user.getId())) {
			CoreUtils.getInstance().getDao().delete(appid, linked);
		}
		logger.warn("Unlinked Microsoft identifier '{}' from user '{}' because it does not match the user's email '{}'."
				+ " A separate account will be created for this Microsoft identity.",
				identifier, user.getId(), user.getEmail());
		user.setIdentifier(fallback);
		user.update();
		return true;
	}

	private String getPicture(String appid, String userid, String accessToken, String email) throws IOException {
		String pic = getGravatar(email);
		if (accessToken != null) {
			HttpGet profileGet = new HttpGet(PHOTO_URL);
			profileGet.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
			profileGet.setHeader(HttpHeaders.ACCEPT, "application/json");
			pic = httpclient.execute(profileGet, (resp) -> {
				HttpEntity respEntity = resp.getEntity();
				if (respEntity != null && respEntity.getContentType().startsWith("image")) {
					String ctype = respEntity.getContentType();
					return Para.getFileStore().store(Optional.
							ofNullable(appid).orElse(Config.PARA) + "/" + userid + "." +
									StringUtils.substringAfter(ctype, "/"), respEntity.getContent());
				}
				EntityUtils.consumeQuietly(respEntity);
				return getGravatar(email);
			});
		}
		return pic;
	}

	static String getGravatar(String email) {
		return "https://www.gravatar.com/avatar/" + Utils.md5(StringUtils.defaultString(email).toLowerCase(Locale.ROOT)) +
				"?size=400&d=mm&r=pg";
	}

	/**
	 * Returns the user's verified sign-in name. The mutable "mail" property is intentionally ignored because
	 * tenant administrators can set it to an arbitrary address.
	 * @param profile Microsoft Graph user profile
	 * @return the user principal name or null
	 */
	static String getEmail(Map<String, Object> profile) {
		String email = (String) profile.get("userPrincipalName");
		if (StringUtils.isBlank(email) || !Strings.CS.contains(email, "@")) {
			return null;
		}
		return StringUtils.trimToNull(email);
	}

	static boolean hasMismatchedEmail(User user, String identifier, String canonicalEmail) {
		return user != null && StringUtils.isNotBlank(identifier)
				&& Strings.CS.equals(identifier, user.getIdentifier())
				&& StringUtils.isNotBlank(canonicalEmail)
				&& StringUtils.isNotBlank(user.getEmail())
				&& !Strings.CI.equals(user.getEmail(), canonicalEmail);
	}

	static String chooseFallbackIdentifier(List<Sysprop> identifiers, String currentIdentifier) {
		if (identifiers == null) {
			return null;
		}
		String best = null;
		int bestScore = -1;
		for (Sysprop s : identifiers) {
			if (s == null) {
				continue;
			}
			String id = s.getId();
			if (StringUtils.isBlank(id) || Strings.CI.equals(id, currentIdentifier)) {
				continue;
			}
			int score = 1;
			if (Strings.CS.contains(id, "@")) {
				score = 3;
			} else if (!Strings.CI.startsWith(id, Config.MICROSOFT_PREFIX)) {
				score = 2;
			}
			if (score > bestScore || (score == bestScore && id.compareTo(best) < 0)) {
				best = id;
				bestScore = score;
			}
		}
		return best;
	}

	private boolean isTokenIssuedForApp(App app, String accessToken) {
		Map<String, Object> claims = getTokenClaims(accessToken);
		if (claims == null || claims.isEmpty()) {
			logger.debug("Microsoft access token is not a JWT - skipping token claim checks.");
			return true;
		}
		String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.MICROSOFT_PREFIX);
		String expectedAppId = (keys != null && keys.length > 0) ? keys[0] : "";
		String tenant = Para.getConfig().getSettingForApp(app, "ms_tenant_id", "common");
		return validateTokenClaims(claims, expectedAppId, tenant);
	}

	static Map<String, Object> getTokenClaims(String accessToken) {
		if (StringUtils.isBlank(accessToken)) {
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
			logger.debug("Could not decode Microsoft token claims.", e);
			return Collections.emptyMap();
		}
	}

	static boolean validateTokenClaims(Map<String, Object> claims, String expectedAppId, String tenant) {
		if (claims == null || claims.isEmpty()) {
			return false;
		}
		if (StringUtils.isNotBlank(expectedAppId)) {
			String tokenAppId = firstNonBlank(claims.get("azp"), claims.get("appid"));
			if (StringUtils.isBlank(tokenAppId) || !Strings.CI.equals(tokenAppId, expectedAppId)) {
				return false;
			}
		}
		String tenantId = StringUtils.trimToEmpty(tenant);
		if (!StringUtils.isBlank(tenantId) && !Strings.CI.equalsAny(tenantId,
				"common", "organizations", "consumers") && tenantId.matches(
				"(?i)^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")) {
			String tokenTenantId = (String) claims.get("tid");
			if (StringUtils.isBlank(tokenTenantId) || !Strings.CI.equals(tokenTenantId, tenantId)) {
				return false;
			}
		}
		return true;
	}

	private static String firstNonBlank(Object... values) {
		for (Object value : values) {
			if (value != null && StringUtils.isNotBlank(value.toString())) {
				return value.toString();
			}
		}
		return null;
	}

	private String getAppid(App app) {
		return (app == null) ? null : app.getAppIdentifier();
	}
}
