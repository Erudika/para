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
import com.erudika.para.core.User;
import com.erudika.para.core.rest.Signer;
import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.rest.RestUtils;
import com.erudika.para.server.ParaServer;
import com.erudika.para.server.utils.BufferedRequestWrapper;
import com.erudika.para.server.utils.imports.FileBackedRequestWrapper;
import com.erudika.para.server.utils.imports.ImportDeadline;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Base64;
import java.util.Date;
import java.util.concurrent.Semaphore;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.GenericFilterBean;

/**
 * Authenticates API access for {@link com.erudika.para.core.App} and {@link com.erudika.para.core.User} objects.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
public class RestAuthFilter extends GenericFilterBean implements InitializingBean {

	private static final Logger LOG = LoggerFactory.getLogger(SecurityUtils.class);
	private static final Semaphore IMPORT_CAPACITY = new Semaphore(1);
	private static final Pattern PERMISSION_CHECK_PATH = Pattern.compile(
			"^_permissions/[^/;]+(?:/([A-Za-z0-9_-]+)/(?i:GET|HEAD|POST|PUT|PATCH|DELETE|OPTIONS|TRACE))?$");
	private final boolean apiSecurityEnabled;

	/**
	 * Default constructor.
	 */
	public RestAuthFilter() {
		this.apiSecurityEnabled = true;
	}

	/**
	 * Creates the filter and optionally disables request signing checks.
	 * @param apiSecurityEnabled true if API security is enabled
	 */
	public RestAuthFilter(boolean apiSecurityEnabled) {
		this.apiSecurityEnabled = apiSecurityEnabled;
	}

	/**
	 * Authenticates an application or user or guest.
	 * @param req a request
	 * @param res a response
	 * @param chain filter chain
	 * @throws IOException ex
	 * @throws ServletException ex
	 */
	@Override
	public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
			throws IOException, ServletException {
		HttpServletRequest incoming = (HttpServletRequest) req;
		HttpServletResponse response = (HttpServletResponse) res;
		if (HttpMethod.PUT.matches(incoming.getMethod())
				&& (ParaServer.API_PATH + "/_import").equals(incoming.getServletPath())) {
			if (!IMPORT_CAPACITY.tryAcquire()) {
				RestUtils.returnStatusResponse(response, 429, "Another import is in progress.");
				return;
			}
			try {
				long maxCompressedBytes;
				ImportDeadline deadline;
				try {
					maxCompressedBytes = Para.getConfig().importMaxCompressedBytes();
					deadline = new ImportDeadline(Para.getConfig().importMaxDurationSec());
				} catch (RuntimeException e) {
					LOG.error("Invalid import configuration ({}).", e.getClass().getSimpleName());
					RestUtils.returnStatusResponse(response, 500, "Import configuration error.");
					return;
				}
				incoming.setAttribute(ImportDeadline.ATTRIBUTE, deadline);
				try (FileBackedRequestWrapper staged = new FileBackedRequestWrapper(incoming, maxCompressedBytes,
						deadline)) {
					staged.setAttribute(FileBackedRequestWrapper.ATTRIBUTE, staged);
					filterRequest(staged, response, chain);
				} catch (FileBackedRequestWrapper.BodyTooLargeException e) {
					RestUtils.returnStatusResponse(response, 413, "Import request is too large.");
				} catch (FileBackedRequestWrapper.StagingInUseException e) {
					RestUtils.returnStatusResponse(response, 429, "Another import is in progress.");
				} catch (ImportDeadline.ExpiredException e) {
					RestUtils.returnStatusResponse(response, 408, "Import time limit exceeded.");
				}
			} finally {
				IMPORT_CAPACITY.release();
			}
			return;
		}
		filterRequest(incoming, response, chain);
	}

	private void filterRequest(HttpServletRequest incoming, HttpServletResponse response, FilterChain chain)
			throws IOException, ServletException {
		// We must wrap the request in order to read the InputStream twice:
		// - first read - used to calculate the signature
		// - second read - used as request payload
		HttpServletRequest request = incoming;
		boolean proceed = false;
		try {
			// users are allowed to GET '/_me' - used on the client-side for checking authentication
			String appid = RestUtils.extractAccessKey(request);
			boolean isApp = !StringUtils.isBlank(appid);
			boolean isGuest = RestUtils.isAnonymousRequest(request);

			if (isGuest && RestRequestMatcher.INSTANCE.matches(request)) {
				proceed = guestAuthRequestHandler(appid, request, response);
			} else if (!isApp && RestRequestMatcher.INSTANCE.matches(request)) {
				proceed = userAuthRequestHandler(request, response);
			} else if (isApp && RestRequestMatcher.INSTANCE_STRICT.matches(request)) {
				if (!(request instanceof FileBackedRequestWrapper)) {
					request = new BufferedRequestWrapper(request);
				}
				proceed = appAuthRequestHandler(appid, request, response);
			} else {
				// Non-REST requests and '/_me' are handled by the other security filters.
				proceed = true;
			}
		} catch (ImportDeadline.ExpiredException e) {
			throw e;
		} catch (Exception e) {
			if (apiSecurityEnabled) {
				SecurityContextHolder.clearContext();
				if (request instanceof FileBackedRequestWrapper) {
					LOG.warn("Import authorization failed ({}).", e.getClass().getSimpleName());
					RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN,
							"Import authorization failed.");
				} else {
					LOG.error("Failed to authorize request.", e);
					RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN,
							"Authorization failed.");
				}
				return;
			}
			LOG.error("Failed to authorize request.", e);
		}

		if (proceed || !apiSecurityEnabled) {
			checkImportDeadline(request);
			chain.doFilter(request, response);
		}
	}

	private void checkImportDeadline(HttpServletRequest request) throws ImportDeadline.ExpiredException {
		Object deadline = request.getAttribute(ImportDeadline.ATTRIBUTE);
		if (deadline instanceof ImportDeadline) {
			((ImportDeadline) deadline).check();
		}
	}

	private boolean guestAuthRequestHandler(String appid, HttpServletRequest request, HttpServletResponse response) {
		String reqUri = request.getRequestURI();
		String method = request.getMethod();
		if (!StringUtils.isBlank(appid)) {
			App parentApp = Para.getDAO().read(App.id(appid));
			if (hasPermission(parentApp, null, request)) {
				SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(parentApp));
				return true;
			} else {
				RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN,
						Utils.formatMessage("You don't have permission to access this resource. "
								+ "[user: {0}, resource: {1} {2}]", "[GUEST]", method, reqUri));
				return false;
			}
		}
		if (!Para.getConfig().apiEnabled()) {
			RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN, "Para API is disabled.");
		} else {
			RestUtils.returnStatusResponse(response, HttpServletResponse.SC_UNAUTHORIZED,
					Utils.formatMessage("You don't have permission to access this resource. [{0} {1}]", method, reqUri));
		}
		return false;
	}

	private boolean userAuthRequestHandler(HttpServletRequest request, HttpServletResponse response) {
		Authentication userAuth = SecurityContextHolder.getContext().getAuthentication();
		User user = SecurityUtils.getAuthenticatedUser(userAuth);
		String reqUri = request.getRequestURI();
		String method = request.getMethod();
		App parentApp;
		if (userAuth instanceof JWTAuthentication) {
			parentApp = ((JWTAuthentication) userAuth).getApp();
		} else {
			parentApp = SecurityUtils.getAuthenticatedApp();
		}

		if (userAuth != null) {
			if (user == null) {
				// special case: app authenticated with JWT token (admin token)
				Object[] fail = doAppChecks(parentApp, request);
				if (fail == null) {
					return true;
				} else {
					RestUtils.returnStatusResponse(response, (Integer) fail[0], (String) fail[1]);
					return false;
				}
			} else if (user.getActive()) {
				if (parentApp == null) {
					parentApp = Para.getDAO().read(App.id(user.getAppid()));
				}
				if (hasPermission(parentApp, user, request)) {
					return true;
				} else {
					RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN,
							Utils.formatMessage("You don't have permission to access this resource. "
									+ "[user: {0}, resource: {1} {2}]", user.getId(), method, reqUri));
					return false;
				}
			}
		}
		RestUtils.returnStatusResponse(response, HttpServletResponse.SC_UNAUTHORIZED, Utils.
				formatMessage("You don't have permission to access this resource. [{0} {1}]", method, reqUri));
		return false;
	}

	private boolean appAuthRequestHandler(String appid, HttpServletRequest request, HttpServletResponse response)
			throws ImportDeadline.ExpiredException {
		String date = RestUtils.extractDate(request);
		Date d = Signer.parseAWSDate(date);
		boolean requestExpired = (d != null) && (System.currentTimeMillis()
				> (d.getTime() + (Para.getConfig().requestExpiresAfterSec() * 1000)));

		if (apiSecurityEnabled && (StringUtils.isBlank(date) || requestExpired)) {
			RestUtils.returnStatusResponse(response, HttpServletResponse.SC_BAD_REQUEST, "Request has expired.");
			return false;
		}

		App app = Para.getDAO().read(App.id(appid));
		Object[] failures = doAppChecks(app, request);

		if (failures == null) {
			boolean validSignature = !apiSecurityEnabled || SecurityUtils.isValidSignature(request, app.getSecret());
			checkImportDeadline(request);
			if (validSignature) {
				SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(app));
				return true;
			}
			RestUtils.returnStatusResponse(response, HttpServletResponse.SC_FORBIDDEN,
					Utils.formatMessage("Invalid signature for request {0} {1} coming from app {2}",
							request.getMethod(), request.getRequestURI(), app.getAppIdentifier()));
			LOG.warn("Invalid signature for request {} {} coming from app '{}' ({})", request.getMethod(),
					request.getRequestURI() + (StringUtils.isBlank(request.getQueryString()) ? "" :
							"?" + request.getQueryString()), app.getAppIdentifier(), request.getHeader("User-Agent"));
		} else {
			RestUtils.returnStatusResponse(response, (Integer) failures[0], (String) failures[1]);
		}
		return false;
	}

	private boolean hasPermission(App parentApp, User user, HttpServletRequest request) {
		if (parentApp == null) {
			return false;
		}
		// App admin should have unlimited access
		if (user != null && user.isAdmin()) {
			return true;
		}
		String resourcePath = RestUtils.extractResourcePath(request);
		if (!Utils.isValidUrlEncoding(resourcePath)) {
			return false;
		}
		if (isPermissionCheck(resourcePath, request.getMethod())) {
			return true; // allow permission checks, i.e. pc.isAllowed(), to go through
		}
		// we allow empty user ids - this means that the request is unauthenticated
		String subjectid = (user == null) ? "" : user.getId();
		return parentApp.isAllowedTo(subjectid, resourcePath, request.getMethod());
	}

	private boolean isPermissionCheck(String resourcePath, String method) {
		if (!HttpMethod.GET.matches(method)) {
			return false;
		}
		Matcher matcher = PERMISSION_CHECK_PATH.matcher(resourcePath);
		if (!matcher.matches()) {
			return false;
		}
		String encodedType = matcher.group(1);
		if (encodedType == null) {
			return true;
		}
		try {
			Base64.getUrlDecoder().decode(encodedType);
			return true;
		} catch (IllegalArgumentException ex) {
			return false;
		}
	}

	private Object[] doAppChecks(App app, HttpServletRequest request) {
		if (app == null) {
			return new Object[]{HttpServletResponse.SC_NOT_FOUND, "App not found."};
		}
		if (!app.getActive()) {
			return new Object[]{HttpServletResponse.SC_FORBIDDEN,
				Utils.formatMessage("App not active. [{0}]", app.getId())};
		}
		if (app.getReadOnly() && isWriteRequest(request)) {
			return new Object[]{HttpServletResponse.SC_FORBIDDEN,
				Utils.formatMessage("App is in read-only mode. [{0}]", app.getId())};
		}
		return null;
	}

	private boolean isWriteRequest(HttpServletRequest req) {
		return req != null &&
				(HttpMethod.POST.matches(req.getMethod()) ||
				HttpMethod.PUT.matches(req.getMethod()) ||
				HttpMethod.DELETE.matches(req.getMethod()) ||
				HttpMethod.PATCH.matches(req.getMethod()));
	}

}
