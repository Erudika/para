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
import tools.jackson.databind.JsonNode;
import com.erudika.para.core.utils.ParaObjectUtils.JsonReader;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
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
 * A filter that handles authentication requests to LinkedIn.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class LinkedInAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final Logger logger = LoggerFactory.getLogger(LinkedInAuthFilter.class);

	private final CloseableHttpClient httpclient;
	private final JsonReader jreader;
	private static final String PROFILE_URL = "https://api.linkedin.com/v2/me"
			+ "?projection=(id,firstName,lastName,profilePicture(displayImage~:playableStreams))";
	private static final String EMAIL_URL = "https://api.linkedin.com/v2/emailAddress"
			+ "?projection=(elements*(handle~))&q=members";
	private static final String TOKEN_URL = "https://www.linkedin.com/oauth/v2/accessToken";
	private static final String PAYLOAD = "code={0}&redirect_uri={1}&client_id={2}&client_secret={3}"
			+ "&grant_type=authorization_code";

	/**
	 * The default filter mapping.
	 */
	public static final String LINKEDIN_ACTION = "linkedin_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public LinkedInAuthFilter(final String defaultFilterProcessesUrl) {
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

		if (requestURI.endsWith(LINKEDIN_ACTION)) {
			String authCode = request.getParameter("code");
			if (!StringUtils.isBlank(authCode)) {
				String appid = SecurityUtils.getAppidFromAuthRequest(request);
				String redirectURI = SecurityUtils.getRedirectUrl(request);
				App app = Para.getDAO().read(App.id(appid == null ? Para.getConfig().getRootAppIdentifier() : appid));
				String[] keys = Para.getConfig().getOAuthKeysForApp(app, Config.LINKEDIN_PREFIX);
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
	 * Calls the LinkedIn API to get the user profile using a given access token.
	 * @param app the app where the user will be created, use null for root app
	 * @param accessToken access token
	 * @return {@link UserAuthentication} object or null if something went wrong
	 * @throws IOException ex
	 */
	public Authentication getOrCreateUser(App app, String accessToken) throws IOException {
		if (accessToken == null) {
			return SecurityUtils.checkIfActive(null, false);
		}
		HttpGet profileGet = new HttpGet(PROFILE_URL);
		profileGet.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
		profileGet.setHeader(HttpHeaders.ACCEPT, "application/json");
		return httpclient.execute(profileGet, (resp2) -> {
			UserAuthentication userAuth = null;
			User user = new User();
			JsonNode profileNode = null;

			HttpEntity respEntity = resp2.getEntity();
			if (respEntity != null) {
				profileNode = jreader.readTree(respEntity.getContent());
				EntityUtils.consumeQuietly(respEntity);
			}

			// GET email
			HttpGet emailGet = new HttpGet(EMAIL_URL);
			emailGet.setHeader(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
			emailGet.setHeader(HttpHeaders.ACCEPT, "application/json");
			String email = httpclient.execute(emailGet, (resp3) -> {
				HttpEntity respEntity2 = resp3.getEntity();
				if (respEntity2 != null) {
					JsonNode handle = jreader.readTree(respEntity2.getContent());
					EntityUtils.consumeQuietly(respEntity2);
					if (handle != null) {
						JsonNode emailNode = handle.at("/elements/0");
						JsonNode emailNode2 = emailNode.at("/handle~");
						if (!emailNode2.isMissingNode()) {
							return emailNode2.at("/emailAddress").asString();
						}
					}
				}
				return "";
			});

			if (profileNode != null && profileNode.hasNonNull("id") &&
					StringUtils.isNotBlank(profileNode.get("id").asString())) {
				String linkedInID = profileNode.get("id").asString();
				String pic = getProfilePicture(profileNode);
				String name = getFullName(profileNode);

				user.setAppid(getAppid(app));
				user.setIdentifier(Config.LINKEDIN_PREFIX.concat(linkedInID));
				user.setEmail(email);
				// Only the immutable LinkedIn id may identify an account.
				user = User.readUserForIdentifier(user, false);
				if (user == null) {
					//user is new
					user = new User();
					user.setActive(true);
					user.setAppid(getAppid(app));
					user.setEmail(StringUtils.isBlank(email) ? Utils.getNewId() + "@linkedin.com" : email);
					user.setName(StringUtils.isBlank(name) ? "No Name" : name);
					user.setPassword(Utils.generateSecurityToken());
					user.setPicture(pic);
					user.setIdentifier(Config.LINKEDIN_PREFIX.concat(linkedInID));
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
		boolean update = false;
		if (!Strings.CS.equals(user.getPicture(), pic)) {
			user.setPicture(pic);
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

	private String getProfilePicture(JsonNode profileNode) {
		String url = "";
		JsonNode picNode = profileNode.at("/profilePicture/displayImage~");
		if (!picNode.isMissingNode()) {
			List<String> elements = picNode.findValuesAsString("identifier");
			for (String picUrl : elements) {
				url = picUrl;
				if (picUrl.contains("400_400")) {
					break;
				}
			}
		}
		return url;
	}

	private String getFullName(JsonNode profileNode) {
		JsonNode fNameNode = profileNode.at("/firstName/localized");
		JsonNode lNameNode = profileNode.at("/lastName/localized");
		String fName = fNameNode.values().iterator().hasNext() ? fNameNode.values().iterator().next().stringValue() : "";
		String lName = lNameNode.values().iterator().hasNext() ? lNameNode.values().iterator().next().stringValue() : "";
		return (fName + " " + lName).trim();
	}

	private String getAppid(App app) {
		return (app == null) ? null : app.getAppIdentifier();
	}
}
