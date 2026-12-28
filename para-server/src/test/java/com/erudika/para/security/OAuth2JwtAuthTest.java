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
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.server.security.JWTRestfulAuthFilter;
import com.erudika.para.server.security.filters.GenericOAuth2Filter;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class OAuth2JwtAuthTest {

	private DAO originalDao;
	private App app;

	@BeforeEach
	void setUp() {
		originalDao = CoreUtils.getInstance().getDao();
		DAO dao = Mockito.mock(DAO.class);
		CoreUtils.getInstance().setDao(dao);
		app = new App("t1");
		when(dao.read(App.id("t1"))).thenReturn(app);
	}

	@AfterEach
	void tearDown() {
		CoreUtils.getInstance().setDao(originalDao);
	}

	@Test
	void clientIdTokenIsRemovedForAllOAuth2Providers() throws Exception {
		assertIdTokenRemoved("oauth2", null);
		assertIdTokenRemoved("oauth2second", "second");
		assertIdTokenRemoved("oauth2third", "third");
	}

	@Test
	void accessTokenWithoutIdTokenIsPassedThrough() throws Exception {
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		postJwtAuth(oauth2, "oauth2", "access:refresh");
		verify(oauth2).getOrCreateUser(app, "access:refresh");
	}

	private void assertIdTokenRemoved(String provider, String alias) throws Exception {
		GenericOAuth2Filter oauth2 = Mockito.mock(GenericOAuth2Filter.class);
		String token = "access:refresh:forged.payload.signature";
		postJwtAuth(oauth2, provider, token);
		if (alias == null) {
			verify(oauth2).getOrCreateUser(app, "access:refresh");
			verify(oauth2, never()).getOrCreateUser(app, token);
		} else {
			verify(oauth2).getOrCreateUser(app, "access:refresh", alias);
			verify(oauth2, never()).getOrCreateUser(app, token, alias);
		}
	}

	private void postJwtAuth(GenericOAuth2Filter oauth2, String provider, String token) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("POST", "/jwt_auth");
		request.setServletPath("/jwt_auth");
		request.setContentType("application/json");
		request.setContent(("{\"provider\":\"" + provider + "\",\"appid\":\"t1\",\"token\":\"" + token + "\"}")
				.getBytes(StandardCharsets.UTF_8));
		MockHttpServletResponse response = new MockHttpServletResponse();
		JWTRestfulAuthFilter filter = new JWTRestfulAuthFilter(null, null, null, null, null, null,
				null, null, null, oauth2, null, null, null);
		filter.doFilter(request, response, (req, res) -> { });
	}
}
