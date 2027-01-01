/*
 * Copyright 2013-2026 Erudika. https://erudika.com
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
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

import com.erudika.para.core.utils.Para;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.server.security.filters.PasswordAuthFilter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.web.DefaultRedirectStrategy;

class BrowserLoginSecurityTest {

	@Test
	void acceptsOnlyApplicationLocalReturnPaths() {
		var handler = new SimpleAuthenticationSuccessHandler();
		handler.setTargetUrlParameter("returnto");
		handler.setDefaultTargetUrl("/home");
		var request = new MockHttpServletRequest();

		request.setParameter("returnto", "/reports?period=last%20month#totals");
		assertEquals("/reports?period=last%20month#totals",
				handler.determineTargetUrl(request, new MockHttpServletResponse()));
		request.setParameter("returnto", "reports");
		assertEquals("/home", handler.determineTargetUrl(request, new MockHttpServletResponse()));
	}

	@Test
	void consumesLegacyCookieAndUsesDefaultTarget() {
		var handler = new SimpleAuthenticationSuccessHandler();
		handler.setDefaultTargetUrl("/home");
		String cookieName = Para.getConfig().returnToCookieName();
		var request = new MockHttpServletRequest();
		request.setCookies(new Cookie(cookieName,
				Utils.base64enc("http://localhost/reports".getBytes(StandardCharsets.UTF_8))));
		var response = new MockHttpServletResponse();

		assertEquals("/home", handler.determineTargetUrl(request, response));
		assertNotNull(response.getCookie(cookieName));
		assertEquals(0, response.getCookie(cookieName).getMaxAge());
	}

	@Test
	void savesApplicationRelativeTargetWithQuery() throws Exception {
		var savedRequest = new MockHttpServletRequest("GET", "/para/reports");
		savedRequest.setContextPath("/para");
		savedRequest.setQueryString("period=last%20month");
		var savedResponse = new MockHttpServletResponse();
		new SimpleRequestCache().saveRequest(savedRequest, savedResponse);
		Cookie cookie = savedResponse.getCookie(Para.getConfig().returnToCookieName());
		assertNotNull(cookie);

		var loginRequest = new MockHttpServletRequest("POST", "/para/password_auth");
		loginRequest.setContextPath("/para");
		loginRequest.setCookies(cookie);
		var loginResponse = new MockHttpServletResponse();
		var handler = new SimpleAuthenticationSuccessHandler();
		new DefaultRedirectStrategy().sendRedirect(loginRequest, loginResponse,
				handler.determineTargetUrl(loginRequest, loginResponse));

		assertEquals("/para/reports?period=last%20month", loginResponse.getRedirectedUrl());
	}

	@Test
	void requiresCsrfForPasswordPostIndependentlyOfQuery() {
		var request = new MockHttpServletRequest("POST", "/password_auth");
		request.setServletPath("/password_auth");
		for (String query : Arrays.asList(null, "", "source=signin")) {
			request.setQueryString(query);
			assertTrue(CsrfProtectionRequestMatcher.INSTANCE.matches(request), "Query: " + query);
		}
	}

	@Test
	void browserPasswordFilterLetsGetPassWithoutAuthenticating() throws Exception {
		var filter = spy(new PasswordAuthFilter("/password_auth"));
		var request = new MockHttpServletRequest("GET", "/password_auth");
		request.setServletPath("/password_auth");
		var response = new MockHttpServletResponse();
		FilterChain chain = mock(FilterChain.class);
		doReturn(null).when(filter).attemptAuthentication(request, response);

		filter.doFilter(request, response, chain);

		verify(chain).doFilter(request, response);
	}
}
