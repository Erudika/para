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
package com.erudika.para.rest;

import com.erudika.para.core.App;
import com.erudika.para.core.Linker;
import com.erudika.para.core.Tag;
import com.erudika.para.core.User;
import com.erudika.para.core.persistence.DAO;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.server.rest.Api1;
import com.erudika.para.server.security.AppAuthentication;
import com.erudika.para.server.security.AuthenticatedUserDetails;
import com.erudika.para.server.security.JWTAuthentication;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;

class LinkAuthorizationTest {
	private final Api1 api = new Api1();
	private final App app = new App("link-auth-test");
	private final Tag target = new Tag("victim");
	private final DAO dao = Mockito.mock(DAO.class);
	private DAO originalDao;
	private final MockHttpServletRequest request = new MockHttpServletRequest();

	@BeforeEach
	void setUp() {
		app.setResourcePermissions(Map.of(App.ALLOW_ALL,
				Map.of("tag", List.of("GET", "POST", "PUT", "DELETE", "OWN"))));
		target.setCreatorid("owner");
		target.setAppid(app.getAppIdentifier());
		originalDao = CoreUtils.getInstance().getDao();
		CoreUtils.getInstance().setDao(dao);
		Mockito.when(dao.read(app.getAppIdentifier(), target.getId())).thenReturn(target);
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
		CoreUtils.getInstance().setDao(originalDao);
	}

	private void authenticate(String userId) {
		User user = new User(userId);
		SecurityContextHolder.getContext().setAuthentication(
				new JWTAuthentication(new AuthenticatedUserDetails(user)).withApp(app));
	}

	@Test
	void nonOwnerCannotReadOrModifyLinks() {
		authenticate("other-user");
		assertEquals(HttpStatus.NOT_FOUND, api.readLink("tag", target.getId(), "tag", "tag:other",
				false, request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.readLinksForType("tag", target.getId(), "tag",
				null, null, null, true, false, null, null, null, null, null, request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.createLink("tag", target.getId(), "tag:other", request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.putLink("tag", target.getId(), "tag:other", request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.deleteLink("tag", target.getId(), "tag", "tag:other",
				false, request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.deleteAllLinks("tag", target.getId(), false, request).getStatusCode());
	}

	@Test
	void ownerCanReadLinks() {
		authenticate("owner");
		assertEquals(HttpStatus.OK, api.readLink("tag", target.getId(), "tag", "tag:other",
				false, request).getStatusCode());
	}

	@Test
	void ownerCanCreateAndRemoveLinks() {
		authenticate("owner");
		Tag second = new Tag("other");
		Mockito.when(dao.read(app.getAppIdentifier(), second.getId())).thenReturn(second);
		Mockito.when(dao.create(Mockito.eq(app.getAppIdentifier()), Mockito.any(Linker.class))).thenReturn("link");
		assertEquals(HttpStatus.OK, api.createLink("tag", target.getId(), second.getId(), request).getStatusCode());
		assertEquals(HttpStatus.OK, api.putLink("tag", target.getId(), second.getId(), request).getStatusCode());
		assertEquals(HttpStatus.OK, api.deleteLink("tag", target.getId(), "tag", second.getId(),
				false, request).getStatusCode());
	}

	@Test
	void nonOwnerCanReadWhenOwnIsNotRequired() {
		app.setResourcePermissions(Map.of(App.ALLOW_ALL, Map.of("tag", List.of("GET"))));
		authenticate("other-user");
		assertEquals(HttpStatus.OK, api.readLink("tag", target.getId(), "tag", "tag:other",
				false, request).getStatusCode());
	}

	@Test
	void appPrincipalCanReadLinks() {
		SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(app));
		assertEquals(HttpStatus.OK, api.readLink("tag", target.getId(), "tag", "tag:other",
				false, request).getStatusCode());
	}

	@Test
	void cannotAccessAnotherAppThroughLinks() {
		App otherApp = new App("other-app");
		Mockito.when(dao.read(app.getAppIdentifier(), otherApp.getId())).thenReturn(otherApp);
		SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(app));
		assertEquals(HttpStatus.NOT_FOUND, api.readLink("app", otherApp.getId(), "tag", "tag:other",
				false, request).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.createLink("app", otherApp.getId(), "tag:other", request)
				.getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, api.deleteAllLinks("app", otherApp.getId(), false, request)
				.getStatusCode());
	}
}
