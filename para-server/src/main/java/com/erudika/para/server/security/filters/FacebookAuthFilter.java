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
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectReader;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;

/**
 * A filter that handles authentication requests to Facebook.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class FacebookAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final Logger logger = LoggerFactory.getLogger(FacebookAuthFilter.class);

	private final CloseableHttpClient httpclient;
	private final ObjectReader jreader;
	private static final String PROFILE_URL = "https://graph.facebook.com/me?"
			+ "fields=name,email,picture.width(400).type(square).height(400)&access_token=";
	private static final String TOKEN_URL = "https://graph.facebook.com/oauth/access_token?"
			+ "code={0}&redirect_uri={1}&client_id={2}&client_secret={3}";
	/**
	 * The default filter mapping.
	 */
	public static final String FACEBOOK_ACTION = "facebook_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public FacebookAuthFilter(String defaultFilterProcessesUrl) {
		super(defaultFilterProcessesUrl);
		this.jreader = ParaObjectUtils.getJsonReader(Map.class);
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

		if (requestURI.endsWith(FACEBOOK_ACTION)) {
			String authCode = request.getParameter("code");
			if (!StringUtils.isBlank(authCode)) {
				String appid = SecurityUtils.getAppidFromAuthRequest(request);
				String redirectURI = SecurityUtils.getRedirectUrl(request);
				App app = Para.getDAO().read(App.id(appid == null ? Para.getConfig().getRootAppIdentifier() : appid));
				String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.FB_PREFIX);
				String url = Utils.formatMessage(TOKEN_URL, authCode, redirectURI, keys[0], keys[1]);
				HttpGet tokenPost = new HttpGet(url);
				try {
					userAuth = httpclient.execute(tokenPost, (resp1) -> {
						// Facebook keep changing their API so we try to read the access_token by the old and new ways
						String token = EntityUtils.toString(resp1.getEntity(), Para.getConfig().defaultEncoding());
						String accessToken = parseAccessToken(token, jreader);
						if (accessToken != null) {
							return getOrCreateUser(app, accessToken);
						} else {
							logger.info("Authentication request failed with status '{}'", resp1.getReasonPhrase());
						}
						return null;
					});
				} catch (Exception e) {
					logger.warn("Facebook auth request failed: GET " +
							Utils.formatMessage(TOKEN_URL, "{code}", redirectURI, "{app}", "{secret}"), e);
				}
			}
		}

		return SecurityUtils.checkIfActive(userAuth, true);
	}

	/**
	 * Calls the Facebook API to get the user profile using a given access token.
	 * @param app the app where the user will be created, use null for root app
	 * @param accessToken access token
	 * @return {@link UserAuthentication} object or null if something went wrong
	 * @throws IOException ex
	 */
	@SuppressWarnings("unchecked")
	public Authentication getOrCreateUser(App app, String accessToken) throws IOException {
		if (accessToken == null) {
			return SecurityUtils.checkIfActive(null, false);
		}
		HttpGet profileGet = new HttpGet(PROFILE_URL + accessToken);
		return httpclient.execute(profileGet, (resp2) -> {
			UserAuthentication userAuth = null;
			User user = new User();
			try {
				HttpEntity respEntity = resp2.getEntity();
				if (respEntity != null) {
					Map<String, Object> profile = jreader.readValue(respEntity.getContent());

					if (profile != null && StringUtils.isNotBlank((String) profile.get("id"))) {
						String fbId = (String) profile.get("id");
						String email = (String) profile.get("email");
						String name = (String) profile.get("name");

						user.setAppid(getAppid(app));
						user.setIdentifier(Config.FB_PREFIX.concat(fbId));
						user.setEmail(email);
						// Only the immutable Facebook id may identify an account.
						user = User.readUserForIdentifier(user, false);
						if (user == null) {
							//user is new
							user = new User();
							user.setActive(true);
							user.setAppid(getAppid(app));
							user.setEmail(StringUtils.isBlank(email) ? Utils.getNewId() + "@facebook.com" : email);
							user.setName(StringUtils.isBlank(name) ? "No Name" : name);
							user.setPassword(Utils.generateSecurityToken());
							user.setPicture(getPicture(fbId));
							user.setIdentifier(Config.FB_PREFIX.concat(fbId));
							String id = user.create(false);
							if (id == null) {
								throw new AuthenticationServiceException("Authentication failed: cannot create new user.");
							}
						} else {
							if (updateUserInfo(user, fbId, email, name)) {
								user.update();
							}
						}
						userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
					} else {
						logger.info("Authentication request failed because user profile doesn't contain the expected attributes");
					}
				} else {
					logger.info("Authentication request failed because response was missing or contained invalid JSON.");
				}
			} catch (Exception e) {
				logger.warn("Facebook auth request failed: GET " + PROFILE_URL + "{access_token}", e);
			}
			return SecurityUtils.checkIfActive(userAuth, false);
		});
	}

	private boolean updateUserInfo(User user, String fbId, String email, String name) {
		String picture = getPicture(fbId);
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

	@SuppressWarnings("unchecked")
	private static String getPicture(String fbId) {
		if (fbId != null) {
			return "https://graph.facebook.com/" + fbId + "/picture?width=700&height=700&type=square";
		}
		return null;
	}

	static String parseAccessToken(String token, ObjectReader jreader) throws JsonProcessingException {
		if (StringUtils.isBlank(token)) {
			return null;
		}
		String trimmed = token.trim();
		if (trimmed.startsWith("{")) {
			Map<String, Object> tokenObject = jreader.readValue(trimmed);
			if (tokenObject != null && tokenObject.get("access_token") != null) {
				return StringUtils.trimToNull(String.valueOf(tokenObject.get("access_token")));
			}
			return null;
		}
		if (trimmed.startsWith("access_token=")) {
			int start = "access_token=".length();
			int end = trimmed.indexOf('&', start);
			String value = end >= 0 ? trimmed.substring(start, end) : trimmed.substring(start);
			return StringUtils.trimToNull(value);
		}
		return null;
	}

	private String getAppid(App app) {
		return (app == null) ? null : app.getAppIdentifier();
	}
}
