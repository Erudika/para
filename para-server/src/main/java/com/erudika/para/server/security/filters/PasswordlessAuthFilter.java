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
import com.erudika.para.server.security.AppAuthentication;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.SecurityUtils;
import com.erudika.para.server.security.UserAuthentication;
import com.erudika.para.server.utils.HttpUtils;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.text.ParseException;
import java.util.Date;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.math.NumberUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.AbstractAuthenticationProcessingFilter;

/**
 * A filter which simply authenticates a users without a password by just verifying a simple JWT. The assumption here
 * is that users are verified and authenticated externally - LDAP, SAML, custom authentication (SSO).
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class PasswordlessAuthFilter extends AbstractAuthenticationProcessingFilter {

	private static final Logger logger = LoggerFactory.getLogger(PasswordlessAuthFilter.class);
	private static final int PROOF_LIFETIME_SECONDS = 30;
	private static final int MAX_PROOF_LENGTH = 8192;

	/**
	 * The default filter mapping.
	 */
	public static final String PASSWORDLESS_ACTION = "passwordless_auth";

	/**
	 * Default constructor.
	 * @param defaultFilterProcessesUrl the url of the filter
	 */
	public PasswordlessAuthFilter(String defaultFilterProcessesUrl) {
		super(defaultFilterProcessesUrl);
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
		boolean redirect = !"false".equals(request.getParameter("redirect"));
		User user = null;
		App app = null;
		Authentication auth = null;
		if (requestURI.endsWith(PASSWORDLESS_ACTION)) {
			String token = StringUtils.defaultIfBlank(request.getParameter("token"), request.getParameter("jwt")); // JWT
			String appid = SecurityUtils.getAppidFromAuthRequest(request, token);
			app = Para.getDAO().read(App.id(appid));
			int statusCode = HttpStatus.FORBIDDEN.value();

			if (app != null) {
				// we accept either a UserAuthention or AppAuthentication
				// check app first (with a short-lived 'super' token)
				Authentication appAuth = verifyAppWithShortLivedToken(app, token);
				String userOrIpaddress = request.getRemoteAddr();
				if (appAuth != null) {
					auth = appAuth;
				} else {
					Authentication userAuth = getOrCreateUser(app, token);
					if (userAuth != null) {
						user = ((AuthenticatedUserDetails) userAuth.getPrincipal()).getUser();
						user.setAppid(app.getAppIdentifier());
						userOrIpaddress = user.getId();
						auth = userAuth;
					}
				}
				if (auth != null && !SecurityUtils.isSignInAttemptAllowed(appid, userOrIpaddress, request)) {
					statusCode = HttpStatus.TOO_MANY_REQUESTS.value();
					auth = null;
				}
			} else {
				if (redirect) {
					response.sendRedirect(Para.getConfig().returnToPath(), statusCode);
				} else {
					response.sendError(statusCode);
					response.setStatus(statusCode);
				}
				return null;
			}
			if (!redirect) {
				if (auth == null) {
					response.sendError(statusCode);
					response.setStatus(statusCode);
				} else {
					response.setContentType(MediaType.TEXT_PLAIN_VALUE);
					response.setStatus(HttpStatus.OK.value());
					response.getWriter().print(SecurityUtils.generateJWToken(user, app).serialize());
				}
				return null;
			} else {
				// dont' use signin_success to prevent infinite loop of redirects!
				String returnToSuccess = Para.getConfig().getSettingForApp(app, "returnto",
						Para.getConfig().returnToPath());
				String returnToFailure = Para.getConfig().getSettingForApp(app, "signin_failure",
						Para.getConfig().signinFailurePath());

				if (!URI.create(returnToSuccess).isAbsolute() || !URI.create(returnToFailure).isAbsolute()) {
					response.sendError(HttpStatus.BAD_REQUEST.value());
					response.setStatus(HttpStatus.BAD_REQUEST.value());
					String errorMsg = "Passwordless authentication failed for app '" + appid +
							"', reason: redirect URL must be absolute.";
					response.getWriter().print(errorMsg);
					logger.warn(errorMsg);
					return null;
				}
				if (auth == null) {
					response.sendRedirect(returnToFailure, statusCode);
				} else {
					boolean httpOnly = "true".equals(StringUtils.defaultIfBlank(request.getParameter("httpOnlyCookie"), "true"));
					String sameSite = StringUtils.defaultIfBlank(request.getParameter("sameSiteCookie"), "Strict");
					String authCookieName = Para.getConfig().getSettingForApp(app, "auth_cookie",
							StringUtils.join(App.identifier(appid), "-auth"));
					String authCookieValue = SecurityUtils.generateJWToken(user, app).serialize();
					int maxAge = NumberUtils.toInt(Para.getConfig().getSettingForApp(app, "session_timeout", null),
							app.getTokenValiditySec().intValue());
					HttpUtils.setAuthCookie(authCookieName, authCookieValue, httpOnly, maxAge, sameSite, request, response);
					response.sendRedirect(returnToSuccess, HttpStatus.FOUND.value());
				}
			}
		}
		return auth;
	}

	/**
	 * Verifies a short lived super token, possibly signed on the client-side (app proof).
	 * @param app the App that owns the secret
	 * @param jwtShortLivedToken the short-lived super token signed with app's secret key
	 * @return true if the signature, claims, and time window are valid
	 */
	public Authentication verifyAppWithShortLivedToken(App app, String jwtShortLivedToken) {
		if (app == null || StringUtils.isBlank(app.getSecret()) || StringUtils.isBlank(app.getId())
				|| StringUtils.isBlank(jwtShortLivedToken) || jwtShortLivedToken.length() > MAX_PROOF_LENGTH) {
			return null;
		}
		Authentication appAuth = null;
		try {
			SignedJWT signedProof = SignedJWT.parse(jwtShortLivedToken);
			if (!SecurityUtils.isValidJWToken(app.getSecret(), signedProof)) {
				return null;
			}
			JWTClaimsSet claims = signedProof.getJWTClaimsSet();
			String appidFromClaims = claims.getStringClaim(Config._APPID);
			Date issuedAt = claims.getIssueTime();
			Date expiresAt = claims.getExpirationTime();
			long issuedAtSeconds = issuedAt.toInstant().getEpochSecond();
			long expiresAtSeconds = expiresAt.toInstant().getEpochSecond();
			if ((expiresAtSeconds - issuedAtSeconds <= PROOF_LIFETIME_SECONDS) && app.getId().equals(appidFromClaims)) {
				// allow redirect overrides via JWT claims
				String returnToSuccess = claims.getStringClaim("returnto");
				String returnToFailure = claims.getStringClaim("signin_failure");
				if (!StringUtils.isBlank(returnToSuccess)) {
					app.addSetting("returnto", returnToSuccess);
				}
				if (!StringUtils.isBlank(returnToFailure)) {
					app.addSetting("signin_failure", returnToFailure);
				}
				appAuth = new AppAuthentication(app);
			}
		} catch (ParseException ex) {
			logger.debug("Error while parsing app super token. ", ex);
		}
		return SecurityUtils.checkIfActive(appAuth, false);
	}

	/**
	 * Authenticates or creates a {@link User} using an signed JWT token.
	 * Access token must be a valid JWT signed with "para.app_secret_key".
	 * @param app the app where the user will be created, use null for root app
	 * @param accessToken JWT
	 * @return {@link UserAuthentication} object or null if something went wrong
	 */
	public Authentication getOrCreateUser(App app, String accessToken) {
		Authentication userAuth = null;
		if (app == null || StringUtils.isBlank(accessToken)) {
			return SecurityUtils.checkIfActive(null, false);
		}
		String secret = Para.getConfig().getSettingForApp(app, "app_secret_key", app.getSecret());
		try {
			SignedJWT jwt = SignedJWT.parse(accessToken);
			String email = jwt.getJWTClaimsSet().getStringClaim(Config._EMAIL);
			String name = jwt.getJWTClaimsSet().getStringClaim(Config._NAME);
			String identifier = jwt.getJWTClaimsSet().getStringClaim(Config._IDENTIFIER);
			String groups = jwt.getJWTClaimsSet().getStringClaim(Config._GROUPS);
			String picture = jwt.getJWTClaimsSet().getStringClaim("picture");
			String appid = app.getAppIdentifier();
			if (StringUtils.isBlank(identifier)) {
				logger.info("Authentication request failed because the JWT token has no user identifier.");
				return SecurityUtils.checkIfActive(null, false);
			}

			// Validate the token signature before any lookup that could link or modify an account.
			boolean validToken = SecurityUtils.isValidJWToken(secret, jwt);
			if (!validToken) {
				User candidate = findUserByIdentifierReadOnly(appid, identifier);
				if (candidate != null) {
					String userSecret = StringUtils.defaultString(candidate.getTokenSecret());
					validToken = SecurityUtils.isValidJWToken(app.getSecret() + userSecret, jwt);
				}
			}
			if (!validToken) {
				logger.info("Authentication request failed because the provided JWT token is invalid. appid: '"
						+ appid + "', user queried: " + identifier);
				return SecurityUtils.checkIfActive(null, false);
			}

			User u = new User();
			u.setAppid(appid);
			u.setIdentifier(identifier);
			u.setEmail(email);
			// NOTE TO SELF:
			// do not overwrite 'u' here - overwrites the password hash!
			User user = User.readUserForIdentifier(u, false);
			if (user == null) {
				user = new User();
				user.setActive(true);
				user.setAppid(appid);
				user.setName(name);
				user.setGroups(StringUtils.isBlank(groups) ? User.Groups.USERS.toString() : groups);
				user.setIdentifier(identifier);
				user.setEmail(email);
				user.setPicture(picture);
				// allow temporary first-time login without verifying email address
				String id = user.create(false);
				if (id == null) {
					logger.warn("Authentication failed: cannot create new passwordless user.");
					return SecurityUtils.checkIfActive(null, false);
				}
			} else {
				if (updateUserInfo(user, picture, email, name, accessToken, groups)) {
					user.update();
				}
			}
			userAuth = new UserAuthentication(new AuthenticatedUserDetails(user));
		} catch (ParseException e) {
			logger.warn("Invalid token: " + e.getMessage());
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

	private boolean updateUserInfo(User user, String picture, String email, String name, String accessToken, String groups) {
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
		if (!StringUtils.isBlank(groups) && !Strings.CS.equals(user.getGroups(), groups)) {
			user.setGroups(groups);
			CoreUtils.getInstance().overwrite(user.getAppid(), user);
			update = false;
		}
		return update;
	}
}
