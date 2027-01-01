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
package com.erudika.para.server.security;

import com.erudika.para.core.App;
import com.erudika.para.core.ParaObject;
import com.erudika.para.core.User;
import com.erudika.para.core.rest.Signer;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.RateLimiter;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.filters.PasswordlessAuthFilter;
import com.erudika.para.server.security.filters.SAMLAuthFilter;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.JWSSigner;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jose.util.Base64URL;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.nimbusds.jwt.proc.BadJWTException;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.text.ParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.math.NumberUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Utility class with helper methods for authentication.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public final class SecurityUtils {

	private static final Logger logger = LoggerFactory.getLogger(SecurityUtils.class);
	private static final DefaultJWTClaimsVerifier<?> JWT_CLAIMS_VERIFIER = createJWTClaimsVerifier();

	/**
	 * Rate limiter for sign in requests.
	 */
	public static final RateLimiter SIGNIN_LIMITER = Para.createRateLimiter(10, 50, 200);

	private SecurityUtils() { }

	/**
	 * Extracts a User object from the security context.
	 * @return an authenticated user or null if a user is not authenticated
	 */
	public static User getAuthenticatedUser() {
		return getAuthenticatedUser(SecurityContextHolder.getContext().getAuthentication());
	}

	/**
	 * Extracts a User object from the security context.
	 * @param auth the authentication object
	 * @return an authenticated user or null if a user is not authenticated
	 */
	public static User getAuthenticatedUser(Authentication auth) {
		User user = null;
		if (auth != null && auth.isAuthenticated() && auth.getPrincipal() instanceof AuthenticatedUserDetails) {
			user = ((AuthenticatedUserDetails) auth.getPrincipal()).getUser();
		}
		return user;
	}

	/**
	 * Extracts a App object from the security context.
	 * @return an authenticated app or null if a app is not authenticated
	 */
	public static App getAuthenticatedApp() {
		App app = null;
		if (SecurityContextHolder.getContext().getAuthentication() != null) {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (auth.isAuthenticated() && auth.getPrincipal() instanceof App) {
				app = (App) auth.getPrincipal();
			}
		}
		return app;
	}

	/**
	 * getter.
	 * @return returns the current app associated with the authenticated user
	 */
	public static App getAppFromJWTAuthentication() {
		App app = null;
		if (SecurityContextHolder.getContext().getAuthentication() != null) {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (auth instanceof JWTAuthentication) {
				app = ((JWTAuthentication) auth).getApp();
			}
		}
		return app;
	}

	/**
	 * getter.
	 * @return returns the current app associated with the authenticated user
	 */
	public static App getAppFromLdapAuthentication() {
		App app = null;
		if (SecurityContextHolder.getContext().getAuthentication() != null) {
			Authentication auth = SecurityContextHolder.getContext().getAuthentication();
			if (auth instanceof LDAPAuthentication) {
				app = ((LDAPAuthentication) auth).getApp();
			}
		}
		return app;
	}

	/**
	 * Returns the current authenticated {@link App} object.
	 *
	 * @return an App object or null
	 */
	public static App getPrincipalApp() {
		App app = SecurityUtils.getAuthenticatedApp();
		if (app != null) {
			return app;
		}
		// avoid reading app from DB if it's found in the security context
		app = SecurityUtils.getAppFromJWTAuthentication();
		if (app != null) {
			return app;
		}
		app = SecurityUtils.getAppFromLdapAuthentication();
		if (app != null) {
			return app;
		}
		User user = SecurityUtils.getAuthenticatedUser();
		if (user != null) {
			return Para.getDAO().read(Para.getConfig().getRootAppIdentifier(), App.id(user.getAppid()));
		}
		logger.warn("Unauthenticated request - app not found in security context.");
		return null;
	}

	/**
	 * An app can edit itself or delete itself. It can't read, edit, overwrite or delete other apps, unless it is the
	 * root app.
	 *
	 * @param app an app
	 * @param object another object
	 * @return true if app passes the check
	 */
	public static boolean checkImplicitAppPermissions(App app, ParaObject object) {
		if (app != null && object != null) {
			return isNotAnApp(object.getType()) || app.getId().equals(object.getId()) || app.isRootApp();
		}
		return false;
	}

	/**
	 * checker.
	 * @param type some type
	 * @return true if type of object is not "app"
	 */
	public static boolean isNotAnApp(String type) {
		return !Strings.CS.equals(type, Utils.type(App.class));
	}

	/**
	 * Check if a user can modify an object. If there's no user principal found, this returns true.
	 *
	 * @param app app in context
	 * @param object some object
	 * @return true if user is the owner/creator of the object.
	 */
	public static boolean checkIfUserCanModifyObject(App app, ParaObject object) {
		User user = SecurityUtils.getAuthenticatedUser();
		if (user != null && app != null && object != null) {
			if (app.permissionsContainOwnKeyword(user, object)) {
				return user.canModify(object);
			}
		}
		return true; // skip
	}

	/**
	 * Clears the session. Deletes cookies and clears the security context.
	 * @param req HTTP request
	 */
	public static void clearSession(HttpServletRequest req) {
		SecurityContextHolder.clearContext();
		if (req != null) {
			HttpSession session = req.getSession(false);
			if (session != null) {
				session.invalidate();
			}
		}
	}

	/**
	 * Checks the sign-in attempt limit for the application and caller.
	 * @param appid application identifier
	 * @param userIdOrIp user ID or IP address to rate-limit, or blank to use the request's remote address
	 * @param request the current HTTP request
	 * @return true if the attempt can continue
	 */
	public static boolean isSignInAttemptAllowed(String appid, String userIdOrIp, HttpServletRequest request) {
		if (StringUtils.isBlank(userIdOrIp)) {
			userIdOrIp = StringUtils.trimToEmpty(request.getRemoteAddr());
		}
		if (StringUtils.isBlank(appid) || StringUtils.isBlank(userIdOrIp)) {
			return false;
		}
		return SIGNIN_LIMITER.isAllowed(appid, userIdOrIp);
	}

	/**
	 * Validates a JWT token.
	 * @param secret secret used for generating the token
	 * @param jwt token to validate
	 * @return true if token is valid
	 */
	public static boolean isValidJWToken(String secret, SignedJWT jwt) {
		try {
			if (!StringUtils.isBlank(secret) && jwt != null) {
				JWSVerifier verifier = new MACVerifier(secret);
				if (jwt.verify(verifier)) {
					JWT_CLAIMS_VERIFIER.verify(jwt.getJWTClaimsSet(), null);
					return true;
				}
			}
		} catch (BadJWTException e) {
			logger.debug("JWT claims are invalid: {}", e.getMessage());
		} catch (JOSEException | ParseException e) {
			logger.warn("Bad or invalid JWT: {}", e.getMessage());
		}
		return false;
	}

	private static DefaultJWTClaimsVerifier<?> createJWTClaimsVerifier() {
		DefaultJWTClaimsVerifier<?> verifier = new DefaultJWTClaimsVerifier<>(
				new JWTClaimsSet.Builder().build(), Set.of("exp", "nbf"));
		verifier.setMaxClockSkew(30);
		return verifier;
	}

	/**
	 * Generates a new "super" JWT token for apps.
	 * @param app the app object
	 * @return a new JWT or null
	 */
	public static SignedJWT generateSuperJWToken(App app) {
		return generateJWToken(null, app);
	}

	/**
	 * Generates a new JWT token.
	 * @param user a User object belonging to the app
	 * @param app the app object
	 * @return a new JWT or null
	 */
	public static SignedJWT generateJWToken(User user, App app) {
		if (app != null) {
			try {
				Date now = new Date();
				JWTClaimsSet.Builder claimsSet = new JWTClaimsSet.Builder();
				String userSecret = "";
				claimsSet.issueTime(now);
				claimsSet.expirationTime(new Date(now.getTime() + (app.getTokenValiditySec() * 1000)));
				claimsSet.notBeforeTime(now);
				claimsSet.claim("refresh", getNextRefresh(app.getTokenValiditySec()));
				claimsSet.claim(Config._APPID, app.getId());
				if (user != null) {
					if ("true".equals(Para.getConfig().getSettingForApp(app, "security.one_session_per_user", "true"))) {
						user.resetTokenSecret();
						CoreUtils.getInstance().overwrite(app.getAppIdentifier(), user);
					}
					claimsSet.subject(user.getId());
					claimsSet.claim("idp", user.getIdentityProvider());
					userSecret = user.getTokenSecret();
				}
				JWSSigner signer = new MACSigner(app.getSecret() + userSecret);
				SignedJWT signedJWT = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claimsSet.build());
				signedJWT.sign(signer);
				return signedJWT;
			} catch (JOSEException e) {
				logger.warn("Unable to sign JWT: {}.", e.getMessage());
			}
		}
		return null;
	}

	/**
	 * Short-lived app proof token, proving proof of app's secret key to Para.
	 * Works with the passwordless auth filter.
	 * @param app app object
	 * @param claims claims to include in the token
	 * @return a signed JWT or null
	 */
	public static SignedJWT generateIdToken(App app, Map<String, Object> claims) {
		if (app != null) {
			try {
				Date now = new Date();
				JWTClaimsSet.Builder claimsSet = new JWTClaimsSet.Builder();
				claimsSet.issueTime(now);
				claimsSet.expirationTime(new Date(now.getTime() + (Para.getConfig().idTokenExpiresAfterSec() * 1000)));
				claimsSet.notBeforeTime(now);
				claimsSet.claim(Config._APPID, app.getId());
				claims.entrySet().forEach(entry -> claimsSet.claim(entry.getKey(), entry.getValue()));
				JWSSigner signer = new MACSigner(app.getSecret());
				SignedJWT signedJWT = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claimsSet.build());
				signedJWT.sign(signer);
				return signedJWT;
			} catch (JOSEException e) {
				logger.warn("Unable to sign JWT: {}.", e.getMessage());
			}
		}
		return null;
	}

	/**
	 * Short-lived identity token, proving that a Para user has been successfully authenticated against an IDP.
	 * Works with the passwordless auth filter.
	 * @param user user object
	 * @param app app object
	 * @return a signed JWT or null
	 */
	public static SignedJWT generateIdToken(User user, App app) {
		if (app != null && user != null) {
			try {
				Date now = new Date();
				JWTClaimsSet.Builder claimsSet = new JWTClaimsSet.Builder();
				claimsSet.issueTime(now);
				claimsSet.expirationTime(new Date(now.getTime() + (Para.getConfig().idTokenExpiresAfterSec() * 1000)));
				claimsSet.notBeforeTime(now);
				claimsSet.claim(Config._APPID, app.getId());
				claimsSet.claim(Config._NAME, user.getName());
				claimsSet.claim(Config._EMAIL, user.getEmail());
				claimsSet.claim(Config._IDENTIFIER, user.getIdentifier());
				if (Strings.CI.startsWith(user.getPicture(), "http")) {
					claimsSet.claim("picture", user.getPicture());
				} else {
					claimsSet.claim("picture", "https://gravatar.com/avatar/" + Utils.md5(user.getEmail()) +
							"?size=400&d=retro&r=pg");
				}
				claimsSet.subject(user.getId());
				JWSSigner signer = new MACSigner(app.getSecret() + user.getTokenSecret());
				SignedJWT signedJWT = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claimsSet.build());
				signedJWT.sign(signer);
				return signedJWT;
			} catch (JOSEException e) {
				logger.warn("Unable to sign JWT: {}.", e.getMessage());
			}
		}
		return null;
	}

	/**
	 * Decides when the next token refresh should be.
	 * @param tokenValiditySec token validity period
	 * @return a refresh timestamp to be used by API clients
	 */
	private static long getNextRefresh(long tokenValiditySec) {
		long interval = Para.getConfig().jwtRefreshIntervalSec();
		// estimate when the next token refresh should be
		// usually every hour, or halfway until the time it expires
		if (tokenValiditySec < (2 * interval)) {
			interval = (tokenValiditySec / 2);
		}
		return System.currentTimeMillis() + (interval * 1000);
	}

	/**
	 * Checks if account is active.
	 * @param auth user or app authentication object
	 * @param throwException throw or not
	 * @return the authentication object if {@code user.active == true}
	 */
	public static Authentication checkIfActive(Authentication auth, boolean throwException) {
		try {
			if (auth instanceof UserAuthentication) {
				User user = ((AuthenticatedUserDetails) ((UserAuthentication) auth).getPrincipal()).getUser();
				if (user == null || user.getIdentifier() == null) {
					if (throwException) {
						throw new BadCredentialsException("Bad credentials.");
					} else {
						logger.debug("Bad credentials. {}", auth);
						return null;
					}
				} else if (!user.getActive()) {
					if (throwException) {
						throw new LockedException("Account " + user.getId() + " (" + user.getAppid() + "/" +
								user.getIdentifier() + ") is locked.");
					} else {
						logger.warn("Account {} ({}/{}) is locked.", user.getId(), user.getAppid(), user.getIdentifier());
						return null;
					}
				}
				return auth;
			} else if (auth instanceof AppAuthentication) {
				App app = (App) ((AppAuthentication) auth).getPrincipal();
				if (app == null || StringUtils.isBlank(app.getAppIdentifier())) {
					if (throwException) {
						throw new BadCredentialsException("Bad credentials.");
					} else {
						logger.debug("Bad credentials. {}", auth);
						return null;
					}
				} else if (!app.getActive()) {
					if (throwException) {
						throw new LockedException("App " + app.getId() + " is locked.");
					} else {
						logger.warn("Appp {} is locked.", app.getId());
						return null;
					}
				}
				return auth;
			}
		} catch (Exception e) {
			logger.warn("Failed to check authentication object: {}", e.getMessage());
		}
		return null;
	}

	/**
	 * Validates the signature of the request.
	 * @param incoming the incoming HTTP request containing a signature
	 * @param secretKey the app's secret key
	 * @return true if the signature is valid
	 */
	public static boolean isValidSignature(HttpServletRequest incoming, String secretKey) {
		if (incoming == null || StringUtils.isBlank(secretKey)) {
			return false;
		}
		String auth = incoming.getHeader(HttpHeaders.AUTHORIZATION);
		String givenSig = StringUtils.substringAfter(auth, "Signature=");
		String sigHeaders = StringUtils.substringBetween(auth, "SignedHeaders=", ",");
		String credential = StringUtils.substringBetween(auth, "Credential=", ",");
		String accessKey = StringUtils.substringBefore(credential, "/");

		if (StringUtils.isBlank(auth)) {
			givenSig = incoming.getParameter("X-Amz-Signature");
			sigHeaders = incoming.getParameter("X-Amz-SignedHeaders");
			credential = incoming.getParameter("X-Amz-Credential");
			accessKey = StringUtils.substringBefore(credential, "/");
		}

		Set<String> headersUsed = new HashSet<>(Arrays.asList(sigHeaders.split(";")));
		Map<String, String> headers = new HashMap<>();
		for (Enumeration<String> e = incoming.getHeaderNames(); e.hasMoreElements();) {
			String head = e.nextElement().toLowerCase();
			if (headersUsed.contains(head)) {
				headers.put(head, incoming.getHeader(head));
			}
		}

		Map<String, String> params = new HashMap<>();
		for (Map.Entry<String, String[]> param : incoming.getParameterMap().entrySet()) {
			params.put(param.getKey(), param.getValue()[0]);
		}

		String path = incoming.getRequestURI(); // DO NOT USE req.getServletPath() here!
		String endpoint = Strings.CI.removeEnd(incoming.getRequestURL().toString(), path);
		String httpMethod = incoming.getMethod();
		Map<String, String> sig;
		try (InputStream entity = incoming.getInputStream()) {
			Signer signer = new Signer();
			sig = signer.sign(httpMethod, endpoint, path, headers, params, entity, accessKey, secretKey);
		} catch (IOException ex) {
			logger.error("Failed to read signed request.", ex);
			return false;
		}

		String auth2 = sig.get(HttpHeaders.AUTHORIZATION);
		String recreatedSig = StringUtils.substringAfter(auth2, "Signature=");

		boolean signaturesMatch = Strings.CS.equals(givenSig, recreatedSig);
		if (Para.getConfig().debugRequestSignaturesEnabled()) {
			logger.info("Incoming client signature for request {} {}: {} == {} calculated by server, matching: {}",
					httpMethod, path, givenSig, recreatedSig, signaturesMatch);
		}
		return signaturesMatch;
	}

	/**
	 * getter.
	 * @param request HTTP request
	 * @return the URL with the correct protocol, read from X-Forwarded-Proto and CloudFront-Forwarded-Proto headers.
	 */
	public static String getRedirectUrl(HttpServletRequest request) {
		String url = request.getRequestURL().toString();
		boolean hasQueryString = false;
		List<String> qs = new LinkedList<>();
		// allow clients to use /oauth2_auth?appid={appid} as an alternative to ?state={appid}
		if (!StringUtils.isBlank(request.getParameter(Config._APPID))) {
			qs.add(Config._APPID + "=" + request.getParameter(Config._APPID));
			hasQueryString = true;
		}
		// allow client servers to run on multiple different public URLs and to override "signin_success/failure"
		if (!StringUtils.isBlank(request.getParameter("host_url"))) {
			qs.add("host_url=" + request.getParameter("host_url"));
			hasQueryString = true;
		}
		if (hasQueryString) {
			url += "?" + String.join("&", qs.toArray(String[]::new));
		}
		if (!StringUtils.isBlank(request.getHeader("X-Forwarded-Proto"))) {
			return request.getHeader("X-Forwarded-Proto") + url.substring(url.indexOf(':'));
		} else if (!StringUtils.isBlank(request.getHeader("CloudFront-Forwarded-Proto"))) {
			return request.getHeader("CloudFront-Forwarded-Proto") + url.substring(url.indexOf(':'));
		}
		return url;
	}

	/**
	 * getter.
	 * @param request HTTP request
	 * @return the appid if it's present in either the 'state' or 'appid' query parameters
	 */
	public static String getAppidFromAuthRequest(HttpServletRequest request) {
		return getAppidFromAuthRequest(request, request.getParameter("token"));
	}

	/**
	 * getter.
	 * @param request HTTP request
	 * @param token the security token (ID or JWT)
	 * @return the appid if it's present in either the 'state' or 'appid' query parameters
	 */
	public static String getAppidFromAuthRequest(HttpServletRequest request, String token) {
		String appidFromState = request.getParameter("state");
		String appidFromAppid = request.getParameter(Config._APPID);
		if (StringUtils.isBlank(appidFromState) && StringUtils.isBlank(appidFromAppid)) {
			if (Strings.CS.startsWith(request.getServletPath(), SAMLAuthFilter.SAML_ACTION + "/")) {
				return StringUtils.trimToNull(request.getServletPath().substring(SAMLAuthFilter.SAML_ACTION.length() + 1));
			} else if (Strings.CS.startsWith(request.getServletPath(), "/" + PasswordlessAuthFilter.PASSWORDLESS_ACTION)
					&& !StringUtils.isBlank(token)) {
				JWTClaimsSet claims = null;
				try {
					SignedJWT jwt = new SignedJWT(Base64URL.from(StringUtils.substringBefore(token, ".")),
							Base64URL.from(StringUtils.substringBetween(token, ".")),
							Base64URL.from(StringUtils.substringAfterLast(token, ".")));
					claims = jwt.getJWTClaimsSet();
				} catch (ParseException ex) {
					logger.error(null, ex);
				}
				return claims != null ? (String) claims.getClaim(Config._APPID) : null;
			} else {
				return null;
			}
		} else if (!StringUtils.isBlank(appidFromAppid)) {
			return StringUtils.trimToNull(appidFromAppid);
		} else  {
			// allow state parameter to contain appid and an index of "host_url" to return to, i.e. ?state={appid}|2
			return StringUtils.trimToNull(StringUtils.substringBefore(appidFromState, "|"));
		}
	}

	/**
	 * getter.
	 * @param app the Para app object
	 * @return a set of host URLs if found in app settings
	 */
	public static Set<String> getHostUrlAliasesForReturn(App app) {
		String hostUrlAliases = (String) app.getSetting("security.hosturl_aliases");
		if (!StringUtils.isBlank(hostUrlAliases)) {
			String[] domains = hostUrlAliases.split("\\s*,\\s*");
			if (domains != null && domains.length > 0) {
				Set<String> list = new LinkedHashSet<>();
				for (String domain : domains) {
					if (Strings.CS.startsWithAny(domain, "http://", "https://")) {
						list.add(domain);
					}
				}
				return list;
			}
		}
		return Collections.emptySet();
	}

	/**
	 * getter.
	 * @param hostUrlAliases host URL aliases
	 * @param request request
	 * @return a host URL or null
	 */
	public static String getHostUrlFromQueryStringOrStateParam(Set<String> hostUrlAliases, HttpServletRequest request) {
		if (request != null) {
			String hostUrlParam = request.getParameter("host_url");
			if (StringUtils.isBlank(hostUrlParam)) {
				String state = request.getParameter("state");
				if (Strings.CS.contains(state, "|") && NumberUtils.isDigits(StringUtils.substringAfterLast(state, "|"))) {
					int index = Math.abs(NumberUtils.toInt(StringUtils.substringAfterLast(state, "|"), 0));
					if (hostUrlAliases != null && index < hostUrlAliases.size() && index >= 0) {
						return hostUrlAliases.toArray(String[]::new)[index];
					} else {
						return null;
					}
				}
			}
			return hostUrlParam;
		}
		return null;
	}

	static String resolveSignInRedirect(String configuredTarget, App app, HttpServletRequest request) {
		if (StringUtils.isBlank(configuredTarget)) {
			return configuredTarget;
		}
		Set<String> aliases = getHostUrlAliasesForReturn(app);
		URI requested = parseUri(getHostUrlFromQueryStringOrStateParam(aliases, request));
		if (!isHttpOrigin(requested)) {
			return configuredTarget;
		}
		URI target = parseUri(configuredTarget);
		if (!isHttpUrl(target) && !isLocalReturnPath(configuredTarget)) {
			return configuredTarget;
		}
		// A request for the configured origin needs no rewrite. Only a configured alias can change it.
		if (isHttpUrl(target) && sameOrigin(target, requested)) {
			return configuredTarget;
		}
		for (String alias : aliases) {
			URI approved = parseUri(alias);
			if (isHttpOrigin(approved) && sameOrigin(approved, requested)) {
				String query = target.getRawQuery();
				String fragment = target.getRawFragment();
				return approved.getScheme() + "://" + approved.getRawAuthority() + target.getRawPath()
						+ (query == null ? "" : "?" + query) + (fragment == null ? "" : "#" + fragment);
			}
		}
		return configuredTarget;
	}

	static boolean isLocalReturnPath(String target) {
		if (target == null || !target.startsWith("/") || target.startsWith("//")) {
			return false;
		}
		URI uri = parseUri(target);
		if (uri == null || uri.getRawAuthority() != null) {
			return false;
		}
		String path = uri.getPath();
		return !path.startsWith("//") && path.indexOf('\\') < 0 && path.chars().noneMatch(Character::isISOControl);
	}

	private static URI parseUri(String value) {
		if (value != null) {
			try {
				return new URI(value);
			} catch (URISyntaxException ignored) {
				// A malformed redirect override must never affect the configured destination.
			}
		}
		return null;
	}

	private static boolean isHttpOrigin(URI uri) {
		return isHttpUrl(uri) && (uri.getRawPath().isEmpty() || "/".equals(uri.getRawPath()))
				&& uri.getRawQuery() == null && uri.getRawFragment() == null;
	}

	private static boolean isHttpUrl(URI uri) {
		return uri != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
				&& uri.getHost() != null && uri.getRawUserInfo() == null && uri.getPort() <= 65535;
	}

	private static boolean sameOrigin(URI a, URI b) {
		return a.getScheme().equalsIgnoreCase(b.getScheme()) && a.getHost().equalsIgnoreCase(b.getHost())
				&& effectivePort(a) == effectivePort(b);
	}

	private static int effectivePort(URI uri) {
		if (uri.getPort() >= 0) {
			return uri.getPort();
		}
		return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
	}
}
