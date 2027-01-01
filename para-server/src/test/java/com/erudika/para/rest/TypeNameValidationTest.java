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
package com.erudika.para.rest;

import com.erudika.para.core.App;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.server.rest.Api1;
import com.erudika.para.server.rest.RestUtils;
import com.erudika.para.server.security.AppAuthentication;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.context.SecurityContextHolder;
import static org.hamcrest.Matchers.containsString;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class TypeNameValidationTest {

	private final Api1 api = new Api1();
	private final App app = new App("type-validation-test");
	private final MockHttpServletRequest request = new MockHttpServletRequest();

	@BeforeEach
	void setUp() {
		SecurityContextHolder.getContext().setAuthentication(new AppAuthentication(app));
	}

	@AfterEach
	void tearDown() {
		SecurityContextHolder.clearContext();
	}

	@Test
	void crudHandlersRejectInvalidTypes() {
		assertAll(
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.createHandler(app, "_permissions", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.createHandler(app, "search", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.readHandler(app, "_permissions", app.getId()).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.updateHandler(app, "_permissions", "id", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.overwriteHandler(app, "_permissions", "id", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.deleteHandler(app, "_permissions", "id", request).getStatusCode())
		);
	}

	@Test
	void searchRejectsInvalidType() {
		assertEquals(HttpStatus.BAD_REQUEST, api.searchHandler(app, "default", "_permissions",
				null, null, null, null, null, null, null, null, null, null, null, null,
				false, false, new Pager(), request).getStatusCode());
	}

	@Test
	void linkHandlersRejectInvalidTypes() {
		assertAll(
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.readLink("_permissions", "id", "tag", "id2", false, request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.readLink("tag", "id", "_permissions", "id2", false, request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.readLinksForType("_permissions", "id", "tag", null, null, null,
								false, false, null, null, null, null, null, request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.createLink("_permissions", "id", "id2", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.deleteLink("_permissions", "id", "tag", "id2", false, request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.deleteAllLinks("_permissions", "id", false, request).getStatusCode())
		);
	}

	@Test
	void constraintHandlersRejectInvalidTypes() {
		assertAll(
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.getConstraintsHandler(app, "_permissions").getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.addConstraintHandler(app, "_permissions", "name", "required", request).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						api.removeConstraintHandler(app, "_permissions", "name", "required").getStatusCode()),
				() -> assertEquals(HttpStatus.OK,
						api.getConstraintsHandler(app, "tag").getStatusCode())
		);
	}

	@Test
	void requestBodyTypesAreValidated() throws Exception {
		assertAll(
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						RestUtils.getCreateResponse(app, "sysprop",
								body("{\"type\":\"_permissions\",\"name\":\"x\"}")).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						RestUtils.getCreateResponse(app, "_permissions", body("{}")).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						RestUtils.getOverwriteResponse(app, "id", "sysprop",
								body("{\"type\":\"_permissions\",\"name\":\"x\"}")).getStatusCode()),
				() -> assertEquals(HttpStatus.BAD_REQUEST,
						RestUtils.getBatchCreateResponse(app,
								body("[{\"type\":\"_permissions\",\"name\":\"x\"}]")).getStatusCode())
		);
	}

	@Test
	void searchRouteRejectsReservedPrefixType() throws Exception {
		MockMvc mvc = MockMvcBuilders.standaloneSetup(new Api1()).build();
		mvc.perform(get("/v1/_permissions/search/ids"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(containsString("Invalid type name: _permissions")));
		mvc.perform(get("/v1/_foo"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(containsString("Invalid type name: _foo")));
		mvc.perform(get("/v1/search").param("type", "_permissions"))
				.andExpect(status().isBadRequest())
				.andExpect(content().string(containsString("Invalid type name: _permissions")));
	}

	private InputStream body(String json) {
		return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
	}
}
