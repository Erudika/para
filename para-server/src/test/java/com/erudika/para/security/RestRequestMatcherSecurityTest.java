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
 */
package com.erudika.para.security;

import com.erudika.para.server.security.RestRequestMatcher;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RestRequestMatcherSecurityTest {

	@Test
	void onlyGetOfExactMePathIsExcludedFromRestMatching() {
		assertFalse(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_me", null, null)));
		assertFalse(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_me", "foo=bar", null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_me/", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("POST", "/v1/_me", null, null)));
	}

	@Test
	void pathsWithMePrefixAreRestRequests() {
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_mex/id", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_me%3F/id", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/_meg/id", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("PATCH", "/v1/_mex/identifier", null, null)));
	}

	@Test
	void regularRestAndStrictMatcherStillWork() {
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v1/note/id", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE.matches(request("GET", "/v2.0/note/id", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE_STRICT.matches(request("GET", "/v1/_me", null, null)));
		assertTrue(RestRequestMatcher.INSTANCE_STRICT.matches(request("GET", "/v1/_mex/id", null, null)));
	}

	private MockHttpServletRequest request(String method, String path, String queryString, String pathInfo) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, path);
		request.setServletPath(path);
		request.setQueryString(queryString);
		request.setPathInfo(pathInfo);
		return request;
	}
}
