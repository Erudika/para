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
import com.erudika.para.core.exceptions.RateLimitException;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.SecurityUtils;
import com.erudika.para.server.security.UserAuthentication;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;

/**
 * A filter that handles simple authentication requests with email and password.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class PasswordAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final String PASSWORD = "password";
	private static final String EMAIL = "email";

	/**
	 * The default filter mapping.
	 */
	public static final String PASSWORD_ACTION = "password_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public PasswordAuthFilter(String defaultFilterProcessesUrl) {
		super(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.POST, defaultFilterProcessesUrl));
	}

	/**
	 * Handles an authentication request.
	 * @param request HTTP request
	 * @param response HTTP response
	 * @return an authentication object that contains the principal object if successful.
	 * @throws IOException ex
	 * @throws ServletException ex
	 */
	@Override
	public Authentication attemptAuthentication(HttpServletRequest request, HttpServletResponse response)
			throws IOException, ServletException {
		String requestURI = request.getServletPath();
		UserAuthentication userAuth = null;
		User user = null;

		if (requestURI.endsWith(PASSWORD_ACTION)) {
			user = new User();
			user.setIdentifier(StringUtils.toRootLowerCase(request.getParameter(EMAIL)));
			user.setPassword(request.getParameter(PASSWORD));
			String appid = SecurityUtils.getAppidFromAuthRequest(request);
			if (!App.isRoot(appid)) {
				App app = Para.getDAO().read(App.id(appid));
				if (app != null) {
					user.setAppid(app.getAppIdentifier());
				}
			}
			try {
				if (!SecurityUtils.isSignInAttemptAllowed(appid, user.getIdentifier(), request)) {
					throw new RateLimitException("Too many login attempts!");
				}
				if (User.passwordMatches(user) && Strings.CS.contains(user.getIdentifier(), "@")) {
					//success!
					user = User.readUserForIdentifier(user, false);
					if (user != null) {
						userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
					}
				}
			} catch (RateLimitException e) {
				throw new LockedException("Too many attempts - account " + user.getId() + " (" + user.getAppid() + "/"
						+ user.getIdentifier() + ") is locked.");
			}
		}
		return SecurityUtils.checkIfActive(userAuth, true);
	}

	/**
	 * Authenticates or creates a {@link User} using an email and password.
	 * Access token must be in the format: "email:full_name:password" or "email::password_hash"
	 * @param app the app where the user will be created, use null for root app
	 * @param accessToken token in the format "email:full_name:password" or "email::password_hash"
	 * @return {@link UserAuthentication} object or null if something went wrong
	 */
	public Authentication getOrCreateUser(App app, String accessToken) {
		Authentication userAuth = null;
		if (accessToken != null && accessToken.contains(Para.getConfig().separator())) {
			String[] parts = accessToken.split(Para.getConfig().separator(), 3);
			String email = StringUtils.toRootLowerCase(parts[0]);
			String name = StringUtils.trimToEmpty(parts[1]);
			String pass = (parts.length > 2) ? parts[2] : "";

			String appid = (app == null) ? null : app.getAppIdentifier();
			User u = new User();
			u.setAppid(appid);
			u.setIdentifier(email);
			u.setPassword(pass);
			u.setEmail(email);
			User existing = findUserByIdentifierReadOnly(appid, email);
			try {
				if (existing != null) {
					if (User.passwordMatches(u)) {
						User user = User.readUserForIdentifier(u, false);
						if (user != null) {
							userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
						}
					}
				} else if (!emailExists(appid, email)) {
					User user = new User();
					user.setActive(Boolean.valueOf(Para.getConfig().getSettingForApp(app, "security.allow_unverified_emails",
							Boolean.toString(Para.getConfig().allowUnverifiedEmails()))));
					user.setAppid(appid);
					user.setName(name);
					user.setIdentifier(email);
					user.setEmail(email);
					user.setPassword(pass);
					if (user.create(false) != null) {
						// allow temporary first-time login without verifying email address
						userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
					}
				}
			} catch (RateLimitException e) {
				throw new LockedException("Too many attempts - account " + email + " (" + appid + "/"
						+ email + ") is locked.");
			}
		}
		return SecurityUtils.checkIfActive(userAuth, false);
	}

	private static User findUserByIdentifierReadOnly(String appid, String identifier) {
		if (StringUtils.isBlank(appid) || StringUtils.isBlank(identifier)) {
			return null;
		}
		Sysprop s = CoreUtils.getInstance().getDao().read(appid, identifier);
		if (s != null && StringUtils.isNotBlank(s.getCreatorid())) {
			return CoreUtils.getInstance().getDao().read(appid, s.getCreatorid());
		}
		return null;
	}

	private static boolean emailExists(String appid, String email) {
		if (StringUtils.isBlank(appid) || StringUtils.isBlank(email)) {
			return false;
		}
		HashMap<String, Object> terms = new HashMap<>(2);
		terms.put(Config._EMAIL, email);
		terms.put(Config._APPID, appid);
		List<User> users = CoreUtils.getInstance().getSearch().findTerms(appid, Utils.type(User.class),
				terms, true, new Pager(1));
		return users != null && !users.isEmpty();
	}
}
