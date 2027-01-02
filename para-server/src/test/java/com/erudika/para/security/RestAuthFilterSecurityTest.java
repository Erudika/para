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
import com.erudika.para.core.User;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.JWTAuthentication;
import com.erudika.para.server.security.RestAuthFilter;
import com.erudika.para.server.security.SecurityUtils;
import ch.qos.logback.classic.Level;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class RestAuthFilterSecurityTest {

	private DAO previousDao;
	private DAO dao;
	private App app;
	private User user;

	@BeforeEach
	void setUp() {
		previousDao = CoreUtils.getInstance().getDao();
		dao = Mockito.mock(DAO.class);
		app = new App("sec-" + Utils.getNewId());
		app.setSecret("0123456789abcdef0123456789abcdef");
		Mockito.when(dao.read(App.id(app.getAppIdentifier()))).thenReturn(app);
		CoreUtils.getInstance().setDao(dao);
		user = new User("lowpriv-" + Utils.getNewId());
		user.setAppid(app.getAppIdentifier());
		user.setActive(true);
		JWTAuthentication auth = new JWTAuthentication(new AuthenticatedUserDetails(user)).withApp(app);
		SecurityContextHolder.getContext().setAuthentication(auth);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
		CoreUtils.getInstance().setDao(previousDao);
	}

	@Test
	void malformedResourcePathIsDeniedWithoutReachingTheApplication() throws Exception {
		String method = "GET";
		MockHttpServletRequest request = request(method, "/v1/_settings;%20=%zz/verify_marker");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	@Test
	void unexpectedAuthorizationErrorFailsClosed() throws Exception {
		App failingApp = Mockito.spy(app);
		Mockito.doThrow(new IllegalStateException("boom")).when(failingApp)
				.isAllowedTo(Mockito.anyString(), Mockito.anyString(), Mockito.anyString());
		JWTAuthentication auth = new JWTAuthentication(new AuthenticatedUserDetails(user)).withApp(failingApp);
		SecurityContextHolder.getContext().setAuthentication(auth);
		MockHttpServletRequest request = request("GET", "/v1/_settings");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		ch.qos.logback.classic.Logger logger = (ch.qos.logback.classic.Logger)
				LoggerFactory.getLogger(SecurityUtils.class);
		Level previousLevel = logger.getLevel();
		logger.setLevel(Level.OFF);
		try {
			new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);
		} finally {
			logger.setLevel(previousLevel);
		}

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	@Test
	void mexPathRequiresApiPermission() throws Exception {
		MockHttpServletRequest request = request("GET", "/v1/_mex/" + user.getId());
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	@Test
	void mePathStillReachesTheApplication() throws Exception {
		MockHttpServletRequest request = request("GET", "/v1/_me");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertTrue(called[0]);
	}

	@Test
	void allowedResourcePathStillReachesTheApplication() throws Exception {
		app.grantResourcePermission(user.getId(), "_settings", App.AllowedMethods.READ);
		MockHttpServletRequest request = request("GET", "/v1/_settings/verify_marker");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertTrue(called[0]);
	}

	@Test
	void guestCannotReachSearchThroughPermissionsPrefix() throws Exception {
		MockHttpServletRequest request = guestRequest("GET", "/v1/_permissions/search/ids");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	@Test
	void userCannotReachSearchThroughPermissionsPrefix() throws Exception {
		MockHttpServletRequest request = request("GET", "/v1/_permissions/search/ids");
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	@Test
	void guestCannotReachLinksThroughPermissionsPrefix() throws Exception {
		assertGuestDenied("/v1/_permissions/verify_marker/links/posts");
		assertGuestDenied("/v1/_permissions/verify_marker/links/GET");
		assertGuestDenied("/v1/_permissions/verify_marker/%6Cinks/posts");
		assertGuestDenied("/v1/_permissions/verify_marker/links;param/posts");
	}

	@Test
	void guestPermissionChecksStillReachTheApplication() throws Exception {
		assertGuestAllowed("/v1/_permissions/bob%40example.test/dGVzdA/GET");
		assertGuestAllowed("/v1/_permissions/bob%40example.test");
	}

	private void assertGuestDenied(String path) throws Exception {
		MockHttpServletRequest request = guestRequest("GET", path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertEquals(403, response.getStatus());
		assertFalse(called[0]);
	}

	private void assertGuestAllowed(String path) throws Exception {
		MockHttpServletRequest request = guestRequest("GET", path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		boolean[] called = {false};

		new RestAuthFilter().doFilter(request, response, (req, res) -> called[0] = true);

		assertTrue(called[0]);
	}

	private MockHttpServletRequest request(String method, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.setServletPath(path);
		request.addHeader("Authorization", "Bearer test-token");
		return request;
	}

	private MockHttpServletRequest guestRequest(String method, String path) {
		SecurityContextHolder.clearContext();
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.setServletPath(path);
		request.addHeader("Authorization", "Anonymous " + App.id(app.getAppIdentifier()));
		return request;
	}
}
