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
package com.erudika.para.server.rest;

import com.erudika.para.core.App;
import com.erudika.para.core.Form;
import com.erudika.para.core.ParaObject;
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.User;
import com.erudika.para.core.utils.Config;
import com.erudika.para.core.utils.CoreUtils;
import com.erudika.para.core.utils.HumanTime;
import com.erudika.para.core.utils.Pager;
import com.erudika.para.core.utils.Para;
import static com.erudika.para.core.utils.Para.getDAO;
import static com.erudika.para.core.utils.Para.getRevision;
import static com.erudika.para.core.utils.Para.getSearch;
import static com.erudika.para.core.utils.Para.getVersion;
import com.erudika.para.core.utils.ParaObjectUtils;
import com.erudika.para.core.utils.Utils;
import com.erudika.para.core.validation.Constraint;
import com.erudika.para.core.validation.ValidationUtils;
import com.erudika.para.server.ParaServer;
import static com.erudika.para.server.rest.RestUtils.getBatchCreateResponse;
import static com.erudika.para.server.rest.RestUtils.getBatchDeleteResponse;
import static com.erudika.para.server.rest.RestUtils.getBatchReadResponse;
import static com.erudika.para.server.rest.RestUtils.getBatchUpdateResponse;
import static com.erudika.para.server.rest.RestUtils.getCreateResponse;
import static com.erudika.para.server.rest.RestUtils.getDeleteResponse;
import static com.erudika.para.server.rest.RestUtils.getEntity;
import static com.erudika.para.server.rest.RestUtils.getOverwriteResponse;
import static com.erudika.para.server.rest.RestUtils.getReadResponse;
import static com.erudika.para.server.rest.RestUtils.getStatusResponse;
import static com.erudika.para.server.rest.RestUtils.getUpdateResponse;
import static com.erudika.para.server.rest.RestUtils.pagerFromParams;
import com.erudika.para.server.security.SecurityUtils;
import static com.erudika.para.server.security.SecurityUtils.getPrincipalApp;
import com.erudika.para.server.utils.HealthUtils;
import com.erudika.para.server.utils.HttpUtils;
import com.erudika.para.server.utils.imports.FileBackedRequestWrapper;
import com.erudika.para.server.utils.imports.ImportDeadline;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.ObjectReadContext;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.core.exc.StreamConstraintsException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.util.TokenBuffer;
import com.nimbusds.jwt.SignedJWT;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.commons.lang3.math.NumberUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.util.UriComponentsBuilder;
import tools.jackson.core.JacksonException;
import tools.jackson.core.json.JsonFactory;

/**
 * This is the main REST API configuration class which defines all endpoints for all resources and the way API request
 * will be handled. This is API version 1.0.
 *
 * @author Alex Bogdanovski [alex@erudika.com]
 */
@RestController
@ConditionalOnProperty(value = "para.api_enabled", havingValue = "true")
@RequestMapping(value = ParaServer.API_PATH, produces = MediaType.APPLICATION_JSON_VALUE)
public final class Api1 {

	private static final Logger logger = LoggerFactory.getLogger(Api1.class);

	/**
	 * No-args constructor.
	 */
	public Api1() {
	}

	/**
	 * Returns the welcome message and version info.
	 * @return a response containing info and version
	 */
	@GetMapping({"", "/"})
	public ResponseEntity<?> intro() {
		Map<String, String> info = new TreeMap<>();
		info.put("info", "Para - the backend for busy developers.");
		if (Para.getConfig().versionBannerEnabled()) {
			info.put("version", Strings.CS.replace(getVersion(), "-SNAPSHOT", ""));
			info.put("revision", StringUtils.trimToEmpty(getRevision()));
		}
		return ResponseEntity.ok(info);
	}

	/**
	 * Initializes the root app.
	 * @return a response
	 */
	@GetMapping("/_setup")
	public ResponseEntity<?> setup() {
		return setupInternal(null, null, null, null, null);
	}

	/**
	 * Initializes a new app.
	 * @param appid the app id
	 * @param name the app name
	 * @param creatorid the app creator id
	 * @param sharedIndex whether to share the search index
	 * @param sharedTable whether to share the database table
	 * @return a response
	 */
	@GetMapping("/_setup/{appid}")
	public ResponseEntity<?> setup(@PathVariable String appid,
			@RequestParam(name = Config._NAME, required = false) String name,
			@RequestParam(name = Config._CREATORID, required = false) String creatorid,
			@RequestParam(name = "sharedIndex", required = false) String sharedIndex,
			@RequestParam(name = "sharedTable", required = false) String sharedTable) {
		return setupInternal(appid, name, creatorid, sharedIndex, sharedTable);
	}

	/**
	 * Generates a new set of API keys for the current app.
	 * @return a response
	 */
	@PostMapping("/_newkeys")
	public ResponseEntity<?> newKeys() {
		return newKeysHandler(SecurityUtils.getAuthenticatedApp());
	}

	/**
	 * Handles the generation of new API keys.
	 * @param app the app
	 * @return a response
	 */
	public ResponseEntity<?> newKeysHandler(App app) {
		if (app != null) {
			app.resetSecret();
			CoreUtils.getInstance().overwrite(app);
			Map<String, String> creds = app.getCredentials();
			creds.put("info", "Save the secret key! It is showed only once!");
			return ResponseEntity.ok(creds);
		}
		return getStatusResponse(HttpStatus.UNAUTHORIZED, "Not an app.");
	}

	/**
	 * Creates a new object of a given type.
	 * @param type the object type
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PostMapping("/{type:[^_].*}")
	public ResponseEntity<?> create(@PathVariable String type, HttpServletRequest req) throws IOException {
		return createHandler(getPrincipalApp(), type, req);
	}

	/**
	 * Handles the creation of a new object.
	 * @param app the app
	 * @param type the object type
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	public ResponseEntity<?> createHandler(App app, String type, HttpServletRequest req) throws IOException {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		String resolvedType = resolveType(app, type);
		return respondToClient(req, () -> getCreateResponse(app, resolvedType, req.getInputStream()));
	}

	/**
	 * Reads an object of a given type.
	 * @param type the object type
	 * @param id the object id
	 * @return a response
	 */
	@GetMapping("/{type}/{id}")
	public ResponseEntity<?> read(@PathVariable String type, @PathVariable String id) {
		return readHandler(getPrincipalApp(), type, id);
	}

	/**
	 * Handles the reading of an object.
	 * @param app the app
	 * @param type the object type
	 * @param id the object id
	 * @return a response
	 */
	public ResponseEntity<?> readHandler(App app, String type, String id) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		if (app.getId().equals(id)) {
			return getReadResponse(app, app);
		}
		ParaObject obj = loadObject(app, type, id);
		return getReadResponse(app, obj);
	}

	/**
	 * Updates an object of a given type.
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PatchMapping("/{type}/{id}")
	public ResponseEntity<?> update(@PathVariable String type, @PathVariable String id, HttpServletRequest req)
			throws IOException {
		return updateHandler(getPrincipalApp(), type, id, req);
	}

	/**
	 * Handles the update of an object.
	 * @param app the app
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	public ResponseEntity<?> updateHandler(App app, String type, String id, HttpServletRequest req)
			throws IOException {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		ParaObject obj = ParaObjectUtils.toObject(app, type);
		obj.setId(id);
		String resolvedType = resolveType(app, type);
		String appid = Strings.CS.equals(resolvedType, Utils.type(App.class)) ? app.getAppid() : app.getAppIdentifier();
		return respondToClient(req, () -> getUpdateResponse(app,  getDAO().read(appid, obj.getId()), req.getInputStream()));
	}

	/**
	 * Overwrites an object of a given type.
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/{type}/{id}")
	public ResponseEntity<?> overwrite(@PathVariable String type, @PathVariable String id, HttpServletRequest req)
			throws IOException {
		return overwriteHandler(getPrincipalApp(), type, id, req);
	}

	/**
	 * Handles the overwrite of an object.
	 * @param app the app
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	public ResponseEntity<?> overwriteHandler(App app, String type, String id, HttpServletRequest req)
			throws IOException {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		String resolvedType = resolveType(app, type);
		return respondToClient(req, () -> getOverwriteResponse(app, id, resolvedType, req.getInputStream()));
	}

	/**
	 * Deletes an object of a given type.
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 */
	@DeleteMapping("/{type}/{id}")
	public ResponseEntity<?> delete(@PathVariable String type, @PathVariable String id, HttpServletRequest req) {
		return deleteHandler(getPrincipalApp(), type, id, req);
	}

	/**
	 * Handles the deletion of an object.
	 * @param app the app
	 * @param type the object type
	 * @param id the object id
	 * @param req the request
	 * @return a response
	 */
	public ResponseEntity<?> deleteHandler(App app, String type, String id, HttpServletRequest req) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		ParaObject obj = loadObject(app, type, id);
		return respondToClient(req, () -> getDeleteResponse(app, obj));
	}

	/**
	 * Batch creates objects.
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PostMapping("/_batch")
	public ResponseEntity<?> batchCreate(HttpServletRequest req) throws IOException {
		return batchCreateHandler(getPrincipalApp(), req);
	}

	/**
	 * Batch creates or overwrites objects.
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/_batch")
	public ResponseEntity<?> batchPut(HttpServletRequest req) throws IOException {
		return batchCreateHandler(getPrincipalApp(), req);
	}

	/**
	 * Handles batch creation of objects.
	 * @param app the app
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	public ResponseEntity<?> batchCreateHandler(App app, HttpServletRequest req) throws IOException {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		return respondToClient(req, () -> getBatchCreateResponse(app, req.getInputStream()));
	}

	/**
	 * Batch reads objects.
	 * @param ids the object ids to read
	 * @return a response
	 */
	@GetMapping("/_batch")
	public ResponseEntity<?> batchRead(@RequestParam(name = "ids", required = false) List<String> ids) {
		return batchReadHandler(getPrincipalApp(), ids);
	}

	/**
	 * Handles batch reading of objects.
	 * @param app the app
	 * @param ids the object ids
	 * @return a response
	 */
	public ResponseEntity<?> batchReadHandler(App app, List<String> ids) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		return getBatchReadResponse(app, ids == null ? Collections.emptyList() : ids);
	}

	/**
	 * Batch updates objects.
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PatchMapping("_batch")
	public ResponseEntity<?> batchUpdate(HttpServletRequest req) throws IOException {
		return batchUpdateHandler(getPrincipalApp(), req);
	}

	/**
	 * Handles batch update of objects.
	 * @param app the app
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@SuppressWarnings("unchecked")
	public ResponseEntity<?> batchUpdateHandler(App app, HttpServletRequest req) throws IOException {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		ResponseEntity<?> entityRes = getEntity(req.getInputStream(), List.class, true);
		if (entityRes.getStatusCode().is2xxSuccessful()) {
			List<Map<String, Object>> newProps = (List<Map<String, Object>>) entityRes.getBody();
			ArrayList<String> ids = new ArrayList<>(newProps.size());
			for (Map<String, Object> props : newProps) {
				if (props != null && props.containsKey(Config._ID)) {
					ids.add((String) props.get(Config._ID));
				}
			}
			return respondToClient(req, () -> getBatchUpdateResponse(app,
					getDAO().readAll(app.getAppIdentifier(), ids, true), newProps));
		}
		return entityRes;
	}

	/**
	 * Batch deletes objects.
	 * @param ids the object ids to delete
	 * @param req the request
	 * @return a response
	 */
	@DeleteMapping("/_batch")
	public ResponseEntity<?> batchDelete(@RequestParam(name = "ids", required = false) List<String> ids,
			HttpServletRequest req) {
		return batchDeleteHandler(getPrincipalApp(), ids, req);
	}

	/**
	 * Handles batch deletion of objects.
	 * @param app the app
	 * @param ids the object ids
	 * @param req the request
	 * @return a response
	 */
	public ResponseEntity<?> batchDeleteHandler(App app, List<String> ids, HttpServletRequest req) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		List<String> objectIds = ids == null ? Collections.emptyList() : ids;
		return respondToClient(req, () -> getBatchDeleteResponse(app, objectIds));
	}

	/**
	 * Searches for objects.
	 * @param type the object type
	 * @param query the search query
	 * @param count whether to return only the result count
	 * @param page the page number
	 * @param limit the maximum number of results
	 * @param desc whether to sort in descending order
	 * @param sort the field to sort by
	 * @param lastKey the key for the next page
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/search")
	public ResponseEntity<?> search(
			@RequestParam(name = "type", required = false) String type,
			@RequestParam(name = "q", required = false) String query,
			@RequestParam(required = false, defaultValue = "false") Boolean count,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Boolean desc,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) String lastKey,
			HttpServletRequest req) {
		Pager pager = pagerFromParams(page, sort, limit, desc, lastKey);
		return searchHandler(getPrincipalApp(), "default", type, query, null, null, null, null, null, null, null,
				null, null, null, null, true, count, pager, req);
	}

	/**
	 * Searches for objects of a specific type.
	 * @param type the object type
	 * @param query the search query
	 * @param count whether to return only the result count
	 * @param page the page number
	 * @param limit the maximum number of results
	 * @param desc whether to sort in descending order
	 * @param sort the field to sort by
	 * @param lastKey the key for the next page
	 * @param req the request
	 * @return a response
	 */
	@GetMapping({"/{type}", "/{type}/search"})
	public ResponseEntity<?> searchType(@PathVariable String type,
			@RequestParam(name = "q", required = false) String query,
			@RequestParam(required = false, defaultValue = "false") Boolean count,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Boolean desc,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) String lastKey,
			HttpServletRequest req) {
		Pager pager = pagerFromParams(page, sort, limit, desc, lastKey);
		return searchHandler(getPrincipalApp(), "default", type, query, null, null, null, null, null, null, null,
				null, null, null, null, true, count, pager, req);
	}

	/**
	 * Searches for objects using a specific query type.
	 * @param querytype the query type
	 * @param type the object type
	 * @param query the search query
	 * @param id the object id for an id query
	 * @param ids the object ids for an ids query
	 * @param field the field to search
	 * @param prefix the prefix to match
	 * @param latlng the latitude and longitude for a nearby query
	 * @param radius the search radius
	 * @param like the value to use for a similar query
	 * @param fields the fields to use for a similar query
	 * @param filterid the object id to exclude from a similar query
	 * @param tags the tags to match
	 * @param terms the terms to match
	 * @param matchall whether all terms must match
	 * @param count whether to return only the result count
	 * @param page the page number
	 * @param limit the maximum number of results
	 * @param desc whether to sort in descending order
	 * @param sort the field to sort by
	 * @param lastKey the key for the next page
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/search/{querytype}")
	public ResponseEntity<?> search(@PathVariable String querytype,
			@RequestParam(name = "type", required = false) String type,
			@RequestParam(name = "q", required = false) String query,
			@RequestParam(required = false) String id,
			@RequestParam(required = false) List<String> ids,
			@RequestParam(required = false) String field,
			@RequestParam(required = false) String prefix,
			@RequestParam(required = false) String latlng,
			@RequestParam(required = false) Integer radius,
			@RequestParam(required = false) String like,
			@RequestParam(required = false) List<String> fields,
			@RequestParam(required = false) String filterid,
			@RequestParam(required = false) List<String> tags,
			@RequestParam(required = false) List<String> terms,
			@RequestParam(required = false, defaultValue = "false") Boolean matchall,
			@RequestParam(required = false, defaultValue = "false") Boolean count,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Boolean desc,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) String lastKey,
			HttpServletRequest req) {
		Pager pager = pagerFromParams(page, sort, limit, desc, lastKey);
		return searchHandler(getPrincipalApp(), querytype, type, query, id, ids, field, prefix, latlng, radius, like,
				fields, filterid, tags, terms, matchall, count, pager, req);
	}

	/**
	 * Searches for objects of a specific type using a specific query type.
	 * @param type the object type
	 * @param querytype the query type
	 * @param query the search query
	 * @param id the object id for an id query
	 * @param ids the object ids for an ids query
	 * @param field the field to search
	 * @param prefix the prefix to match
	 * @param latlng the latitude and longitude for a nearby query
	 * @param radius the search radius
	 * @param like the value to use for a similar query
	 * @param fields the fields to use for a similar query
	 * @param filterid the object id to exclude from a similar query
	 * @param tags the tags to match
	 * @param terms the terms to match
	 * @param matchall whether all terms must match
	 * @param count whether to return only the result count
	 * @param page the page number
	 * @param limit the maximum number of results
	 * @param desc whether to sort in descending order
	 * @param sort the field to sort by
	 * @param lastKey the key for the next page
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/{type}/search/{querytype}")
	public ResponseEntity<?> searchType(@PathVariable String type, @PathVariable String querytype,
			@RequestParam(name = "q", required = false) String query,
			@RequestParam(required = false) String id,
			@RequestParam(required = false) List<String> ids,
			@RequestParam(required = false) String field,
			@RequestParam(required = false) String prefix,
			@RequestParam(required = false) String latlng,
			@RequestParam(required = false) Integer radius,
			@RequestParam(required = false) String like,
			@RequestParam(required = false) List<String> fields,
			@RequestParam(required = false) String filterid,
			@RequestParam(required = false) List<String> tags,
			@RequestParam(required = false) List<String> terms,
			@RequestParam(required = false, defaultValue = "false") Boolean matchall,
			@RequestParam(required = false, defaultValue = "false") Boolean count,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Boolean desc,
			@RequestParam(required = false) String sort,
			@RequestParam(required = false) String lastKey,
			HttpServletRequest req) {
		Pager pager = pagerFromParams(page, sort, limit, desc, lastKey);
		return searchHandler(getPrincipalApp(), querytype, type, query, id, ids, field, prefix, latlng, radius, like,
				fields, filterid, tags, terms, matchall, count, pager, req);
	}

	/**
	 * Handles search requests.
	 * @param app the app
	 * @param querytype the query type
	 * @param type the object type
	 * @param query the search query
	 * @param id the object id for an id query
	 * @param ids the object ids for an ids query
	 * @param field the field to search
	 * @param prefix the prefix to match
	 * @param latlng the latitude and longitude for a nearby query
	 * @param radius the search radius
	 * @param like the value to use for a similar query
	 * @param fields the fields to use for a similar query
	 * @param filterid the object id to exclude from a similar query
	 * @param tags the tags to match
	 * @param terms the terms to match
	 * @param matchall whether all terms must match
	 * @param count whether to return only the result count
	 * @param pager the result page settings
	 * @param req the request
	 * @return a response
	 */
	public ResponseEntity<?> searchHandler(App app,
			String querytype,
			String type,
			String query,
			String id,
			List<String> ids,
			String field,
			String prefix,
			String latlng,
			Integer radius,
			String like,
			List<String> fields,
			String filterid,
			List<String> tags,
			List<String> terms,
			Boolean matchall,
			Boolean count,
			Pager pager,
			HttpServletRequest req) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		if (StringUtils.isNotBlank(type)) {
			ResponseEntity<?> invalidType = validateTypeName(type);
			if (invalidType != null) {
				return invalidType;
			}
		}
		if (!StringUtils.isBlank(query) && !getSearch().isValidQueryString(query)) {
			return getStatusResponse(HttpStatus.BAD_REQUEST, "Invalid query string syntax q=" + query
					+ " in request " + req.getMethod() + " " + req.getRequestURI());
		}
		type = StringUtils.isBlank(type) || "search".equalsIgnoreCase(type) ? null : resolveType(app, type);

		Map<String, Object> result = RestUtils.buildQueryAndSearch(app, querytype, type, query, id, ids, field, prefix,
				latlng, radius, like, fields, filterid, tags, terms, matchall, count, pager);
		return ResponseEntity.ok(result);
	}

	/**
	 * Provides utility functions like ID generation and date formatting.
	 * @param method the utility method
	 * @param methodParam the method query parameter fallback
	 * @param format the date format
	 * @param locale the locale
	 * @param message the message
	 * @param fields the message fields
	 * @param string the input string
	 * @param replacement the replacement for spaces
	 * @param md the Markdown input
	 * @param delta the time delta
	 * @return a response
	 */
	@GetMapping("/utils/{method}")
	public ResponseEntity<?> utilsHandler(@PathVariable String method,
			@RequestParam(name = "method", required = false) String methodParam,
			@RequestParam(name = "format", required = false) String format,
			@RequestParam(name = "locale", required = false) String locale,
			@RequestParam(name = "message", required = false) String message,
			@RequestParam(name = "fields", required = false) List<String> fields,
			@RequestParam(name = "string", required = false) String string,
			@RequestParam(name = "replacement", required = false) String replacement,
			@RequestParam(name = "md", required = false) String md,
			@RequestParam(name = "delta", required = false) String delta) {
		method = StringUtils.isBlank(method) ? methodParam : method;
		if ("newid".equals(method)) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Utils.getNewId());
		} else if ("timestamp".equals(method)) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Long.toString(Utils.timestamp()));
		} else if ("formatdate".equals(method)) {
			Locale loc = Utils.getLocale(locale);
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Utils.formatDate(format, loc));
		} else if ("formatmessage".equals(method)) {
			Object[] fieldValues = fields == null ? null : fields.toArray();
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Utils.formatMessage(message, fieldValues));
		} else if ("nospaces".equals(method)) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Utils.noSpaces(string, replacement));
		} else if ("nosymbols".equals(method)) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(Utils.stripAndTrim(string));
		} else if ("md2html".equals(method)) {
			return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(Utils.markdownToHtml(md));
		} else if ("timeago".equals(method)) {
			long deltaValue = NumberUtils.toLong(delta, 1);
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).body(HumanTime.approximately(deltaValue));
		}
		return getStatusResponse(HttpStatus.BAD_REQUEST, "Unknown method: " + ((method == null) ? "empty" : method));
	}

	/**
	 * Lists all types for the current app.
	 * @param count whether to return object counts
	 * @return a response
	 */
	@GetMapping("/_types")
	public ResponseEntity<?> listTypes(@RequestParam(name = "count", required = false) String count) {
		return listTypesHandler(getPrincipalApp(), count);
	}

	/**
	 * Handles the listing of types.
	 * @param app the app
	 * @param count whether to return object counts
	 * @return a response
	 */
	public ResponseEntity<?> listTypesHandler(App app, String count) {
		if (app != null) {
			Map<String, String> types = ParaObjectUtils.getAllTypes(app);
			if ("true".equalsIgnoreCase(count)) {
				Map<String, Long> typesCount = new HashMap<>(types.size());
				types.values().forEach(v -> typesCount.put(v, getSearch().getCount(app.getAppIdentifier(), v)));
				return ResponseEntity.ok(typesCount);
			}
			return ResponseEntity.ok(types);
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Returns the current authenticated user or app.
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/_me")
	public ResponseEntity<?> me(HttpServletRequest req) {
		User user = SecurityUtils.getAuthenticatedUser();
		App app = SecurityUtils.getAuthenticatedApp();
		if (user != null) {
			return ResponseEntity.ok(user);
		}
		if (app != null) {
			String bearer = req.getHeader(HttpHeaders.AUTHORIZATION);
			if (app.isRootApp() && Strings.CS.startsWith(bearer, "Bearer")) {
				try {
					String token = bearer.substring(6).trim();
					SignedJWT jwt = SignedJWT.parse(token);
					if (SecurityUtils.isValidJWToken(app.getSecret(), jwt) &&
							jwt.getJWTClaimsSet().getClaim("getCredentials") != null) {
						App a = getDAO().read(App.id((String) jwt.getJWTClaimsSet().getClaim("getCredentials")));
						if (a != null) {
							Map<String, Object> obj = ParaObjectUtils.getJsonReader(Map.class)
									.readValue(ParaObjectUtils.toJSON(a));
							obj.put("credentials", a.getCredentials());
							return ResponseEntity.ok(obj);
						}
					}
				} catch (Exception ex) {
					logger.error("Operation failed: {}", ex.getMessage());
				}
			}
			return ResponseEntity.ok(app);
		}
		return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
	}

	/**
	 * Reads an object by its ID.
	 * @param id the object id
	 * @return a response
	 */
	@GetMapping("/_id/{id}")
	public ResponseEntity<?> readId(@PathVariable String id) {
		return readIdHandler(getPrincipalApp(), id);
	}

	/**
	 * Handles reading an object by ID.
	 * @param app the app
	 * @param id the object id
	 * @return a response
	 */
	public ResponseEntity<?> readIdHandler(App app, String id) {
		if (app != null) {
			return getReadResponse(app, getDAO().read(app.getAppIdentifier(), id));
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Returns the configuration documentation.
	 * @param format the output format
	 * @param groupby the grouping mode
	 * @return a response
	 */
	@GetMapping("/_config/options")
	public ResponseEntity<?> configOptions(@RequestParam(name = "format", required = false) String format,
			@RequestParam(name = "groupby", required = false) String groupby) {
		String type = "text/plain";
		if ("markdown".equalsIgnoreCase(format)) {
			type = "text/markdown";
		} else if ("hocon".equalsIgnoreCase(format)) {
			type = "application/hocon";
		} else if (StringUtils.isBlank(format) || "json".equalsIgnoreCase(format)) {
			type = "application/json";
		}
		return ResponseEntity.ok().contentType(MediaType.parseMediaType(type)).body(
				Para.getConfig().renderConfigDocumentation(format,
						StringUtils.isBlank(groupby) || "category".equalsIgnoreCase(groupby)));
	}

	/**
	 * Returns all validation constraints.
	 * @return a response
	 */
	@GetMapping("/_constraints")
	public ResponseEntity<?> getConstraints() {
		return getConstraintsHandler(getPrincipalApp(), null);
	}

	/**
	 * Returns validation constraints for a specific type.
	 * @param type the object type
	 * @return a response
	 */
	@GetMapping("/_constraints/{type}")
	public ResponseEntity<?> getConstraints(@PathVariable String type) {
		return getConstraintsHandler(getPrincipalApp(), type);
	}

	/**
	 * Handles the retrieval of validation constraints.
	 * @param app the app
	 * @param type the object type
	 * @return a response
	 */
	public ResponseEntity<?> getConstraintsHandler(App app, String type) {
		if (app != null) {
			if (type != null) {
				ResponseEntity<?> invalidType = validateTypeName(type);
				if (invalidType != null) {
					return invalidType;
				}
				return ResponseEntity.ok(app.getAllValidationConstraints(type));
			}
			return ResponseEntity.ok(app.getAllValidationConstraints());
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Adds a validation constraint.
	 * @param type the object type
	 * @param field the field name
	 * @param cname the constraint name
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/_constraints/{type}/{field}/{cname}")
	public ResponseEntity<?> addConstraint(@PathVariable String type, @PathVariable String field,
			@PathVariable String cname, HttpServletRequest req) throws IOException {
		return addConstraintHandler(getPrincipalApp(), type, field, cname, req);
	}

	/**
	 * Handles the addition of a validation constraint.
	 * @param app the app
	 * @param type the object type
	 * @param field the field name
	 * @param cname the constraint name
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@SuppressWarnings("unchecked")
	public ResponseEntity<?> addConstraintHandler(App app, String type, String field, String cname, HttpServletRequest req)
			throws IOException {
		if (app != null) {
			ResponseEntity<?> invalidType = validateTypeName(type);
			if (invalidType != null) {
				return invalidType;
			}
			ResponseEntity<?> payloadRes = getEntity(req.getInputStream(), Map.class);
			if (payloadRes.getStatusCode().is2xxSuccessful()) {
				Map<String, Object> payload = (Map<String, Object>) payloadRes.getBody();
				if (app.addValidationConstraint(type, field, Constraint.build(cname, payload))) {
					app.update();
				}
			}
			return ResponseEntity.ok(app.getAllValidationConstraints(type));
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Removes a validation constraint.
	 * @param type the object type
	 * @param field the field name
	 * @param cname the constraint name
	 * @return a response
	 */
	@DeleteMapping("/_constraints/{type}/{field}/{cname}")
	public ResponseEntity<?> removeConstraint(@PathVariable String type, @PathVariable String field,
			@PathVariable String cname) {
		return removeConstraintHandler(getPrincipalApp(), type, field, cname);
	}

	/**
	 * Handles the removal of a validation constraint.
	 * @param app the app
	 * @param type the object type
	 * @param field the field name
	 * @param cname the constraint name
	 * @return a response
	 */
	public ResponseEntity<?> removeConstraintHandler(App app, String type, String field, String cname) {
		if (app != null) {
			ResponseEntity<?> invalidType = validateTypeName(type);
			if (invalidType != null) {
				return invalidType;
			}
			if (app.removeValidationConstraint(type, field, cname)) {
				app.update();
			}
			return ResponseEntity.ok(app.getAllValidationConstraints(type));
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Returns all resource permissions.
	 * @return a response
	 */
	@GetMapping("/_permissions")
	public ResponseEntity<?> getPermissions() {
		return getPermissionsHandler(getPrincipalApp(), null);
	}

	/**
	 * Returns resource permissions for a specific subject.
	 * @param subjectid the subject id
	 * @return a response
	 */
	@GetMapping("/_permissions/{subjectid}")
	public ResponseEntity<?> getPermissions(@PathVariable String subjectid) {
		return getPermissionsHandler(getPrincipalApp(), subjectid);
	}

	/**
	 * Handles the retrieval of resource permissions.
	 * @param app the app
	 * @param subjectid the subject id
	 * @return a response
	 */
	public ResponseEntity<?> getPermissionsHandler(App app, String subjectid) {
		if (app != null) {
			if (subjectid != null) {
				return ResponseEntity.ok(app.getAllResourcePermissions(subjectid));
			}
			return ResponseEntity.ok(app.getAllResourcePermissions());
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Checks if a subject has permission for a resource.
	 * @param subjectid the subject id
	 * @param type the resource type (base64 encoded path)
	 * @param method the HTTP method
	 * @return a response
	 */
	@GetMapping("/_permissions/{subjectid}/{type}/{method}")
	public ResponseEntity<?> checkPermission(@PathVariable String subjectid, @PathVariable String type,
			@PathVariable String method) {
		return checkPermissionHandler(getPrincipalApp(), subjectid, type, method);
	}

	/**
	 * Handles the checking of permissions.
	 * @param app the app
	 * @param subjectid the subject id
	 * @param type the resource type
	 * @param method the HTTP method
	 * @return a response
	 */
	public ResponseEntity<?> checkPermissionHandler(App app, String subjectid, String type, String method) {
		if (app != null) {
			String resourcePath = Utils.base64dec(type);
			return ResponseEntity.ok().contentType(MediaType.TEXT_PLAIN).
					body(Boolean.toString(app.isAllowedTo(subjectid, resourcePath, method)));
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Grants a resource permission.
	 * @param subjectid the subject id
	 * @param type the resource type
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/_permissions/{subjectid}/{type}")
	public ResponseEntity<?> grantPermission(@PathVariable String subjectid, @PathVariable String type,
			HttpServletRequest req) throws IOException {
		return grantPermissionHandler(getPrincipalApp(), subjectid, type, req);
	}

	/**
	 * Handles the granting of permissions.
	 * @param app the app
	 * @param subjectid the subject id
	 * @param type the resource type
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@SuppressWarnings("unchecked")
	public ResponseEntity<?> grantPermissionHandler(App app, String subjectid, String type, HttpServletRequest req)
			throws IOException {
		if (app != null) {
			String resourcePath = Utils.base64dec(type);
			ResponseEntity<?> resp = getEntity(req.getInputStream(), List.class);
			if (resp.getStatusCode().is2xxSuccessful()) {
				List<String> permission = (List<String>) resp.getBody();
				Set<App.AllowedMethods> set = new HashSet<>(permission.size());
				for (String perm : permission) {
					if (!StringUtils.isBlank(perm)) {
						App.AllowedMethods method = App.AllowedMethods.fromString(perm);
						if (method != null) {
							set.add(method);
						}
					}
				}
				if (!set.isEmpty()) {
					if (app.grantResourcePermission(subjectid, resourcePath, EnumSet.copyOf(set))) {
						app.update();
					}
					return ResponseEntity.ok(app.getAllResourcePermissions(subjectid));
				}
				return getStatusResponse(HttpStatus.BAD_REQUEST, "No allowed methods specified.");
			}
			return resp;
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Revokes a resource permission.
	 * @param subjectid the subject id
	 * @param type the resource type
	 * @return a response
	 */
	@DeleteMapping("/_permissions/{subjectid}/{type}")
	public ResponseEntity<?> revokePermission(@PathVariable String subjectid, @PathVariable String type) {
		return revokePermissionHandler(getPrincipalApp(), subjectid, type);
	}

	/**
	 * Revokes all resource permissions for a subject.
	 * @param subjectid the subject id
	 * @return a response
	 */
	@DeleteMapping("/_permissions/{subjectid}")
	public ResponseEntity<?> revokeAllPermissions(@PathVariable String subjectid) {
		return revokePermissionHandler(getPrincipalApp(), subjectid, null);
	}

	/**
	 * Handles the revocation of permissions.
	 * @param app the app
	 * @param subjectid the subject id
	 * @param type the resource type
	 * @return a response
	 */
	public ResponseEntity<?> revokePermissionHandler(App app, String subjectid, String type) {
		if (app != null) {
			String resourcePath = Utils.base64dec(type);
			boolean revoked = StringUtils.isBlank(resourcePath)
					? app.revokeAllResourcePermissions(subjectid)
					: app.revokeResourcePermission(subjectid, resourcePath);
			if (revoked) {
				app.update();
			}
			return ResponseEntity.ok(app.getAllResourcePermissions(subjectid));
		}
		return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
	}

	/**
	 * Returns all app settings.
	 * @return a response
	 */
	@GetMapping("/_settings")
	public ResponseEntity<?> getSettings() {
		return getSettingHandler(getPrincipalApp(), null);
	}

	/**
	 * Returns a specific app setting.
	 * @param key the setting key
	 * @return a response
	 */
	@GetMapping("/_settings/{key}")
	public ResponseEntity<?> getSetting(@PathVariable String key) {
		return getSettingHandler(getPrincipalApp(), key);
	}

	/**
	 * Handles the retrieval of settings.
	 * @param app the app
	 * @param key the setting key
	 * @return a response
	 */
	public ResponseEntity<?> getSettingHandler(App app, String key) {
		if (app != null) {
			if (key == null) {
				return ResponseEntity.ok(app.getSettings());
			} else {
				return ResponseEntity.ok(Collections.singletonMap("value", app.getSetting(key)));
			}
		}
		return getStatusResponse(HttpStatus.FORBIDDEN, "Not allowed.");
	}

	/**
	 * Updates all app settings.
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/_settings")
	public ResponseEntity<?> putSettings(HttpServletRequest req) throws IOException {
		return putSettingHandler(getPrincipalApp(), null, req);
	}

	/**
	 * Updates a specific app setting.
	 * @param key the setting key
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PutMapping("/_settings/{key}")
	public ResponseEntity<?> putSetting(@PathVariable String key, HttpServletRequest req) throws IOException {
		return putSettingHandler(getPrincipalApp(), key, req);
	}

	/**
	 * Handles the update of settings.
	 * @param app the app
	 * @param key the setting key
	 * @param req the request
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@SuppressWarnings("unchecked")
	public ResponseEntity<?> putSettingHandler(App app, String key, HttpServletRequest req) throws IOException {
		if (app != null) {
			ResponseEntity<?> resp = getEntity(req.getInputStream(), Map.class);
			if (resp.getStatusCode().is2xxSuccessful()) {
				Map<String, Object> setting = (Map<String, Object>) resp.getBody();
				if (!StringUtils.isBlank(key) && setting.containsKey("value")) {
					app.addSetting(key, setting.get("value"));
				} else {
					app.clearSettings().addAllSettings(setting);
				}
				app.update();
				return ResponseEntity.ok().build();
			}
			return getStatusResponse(HttpStatus.BAD_REQUEST);
		}
		return getStatusResponse(HttpStatus.FORBIDDEN, "Not allowed.");
	}

	/**
	 * Deletes an app setting.
	 * @param key the setting key
	 * @return a response
	 */
	@DeleteMapping("/_settings/{key}")
	public ResponseEntity<?> deleteSetting(@PathVariable String key) {
		return deleteSettingHandler(getPrincipalApp(), key);
	}

	/**
	 * Handles the deletion of a setting.
	 * @param app the app
	 * @param key the setting key
	 * @return a response
	 */
	public ResponseEntity<?> deleteSettingHandler(App app, String key) {
		if (app != null) {
			app.removeSetting(key);
			app.update();
			return ResponseEntity.ok().build();
		}
		return getStatusResponse(HttpStatus.FORBIDDEN, "Not allowed.");
	}

	/**
	 * Returns the health status of the server.
	 * @return a response
	 */
	@GetMapping("/_health")
	public ResponseEntity<?> health() {
		if (HealthUtils.getInstance().isHealthy()) {
			return ResponseEntity.ok(Collections.singletonMap("message", "healthy"));
		}
		return getStatusResponse(HttpStatus.INTERNAL_SERVER_ERROR, "unhealthy");
	}

	/**
	 * Rebuilds the search index.
	 * @param req the request
	 * @return a response
	 */
	@PostMapping("/_reindex")
	public ResponseEntity<?> reindex(HttpServletRequest req) {
		return reindexHandler(getPrincipalApp(), pagerFromParams(0, null, null, true, null), req);
	}

	/**
	 * Handles the reindexing request.
	 * @param app the app
	 * @param pager the page settings for reindexing
	 * @param req the request
	 * @return a response
	 */
	public ResponseEntity<?> reindexHandler(App app, Pager pager, HttpServletRequest req) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		return respondToClient(req, () -> {
			long startTime = System.nanoTime();
//			Pager pager = RestUtils.getPagerFromParams(req);
			app.reindex(pager);
			long tookMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startTime);
			Map<String, Object> response = new HashMap<>(2);
			response.put("reindexed", pager.getCount());
			response.put("tookMillis", tookMillis);
			return ResponseEntity.ok().body(response);
		});
	}

	/**
	 * Exports the app data as a ZIP file.
	 * @return a response
	 */
	@GetMapping(value = "/_export", produces = "application/zip")
	public ResponseEntity<StreamingResponseBody> backup() {
		return backupHandler(getPrincipalApp());
	}

	/**
	 * Handles the backup request.
	 * @param app the app
	 * @return a response
	 */
	public ResponseEntity<StreamingResponseBody> backupHandler(App app) {
		if (app == null) {
			return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
		}
		String fileName = app.getAppIdentifier().trim() + "_" + Utils.formatDate("YYYYMMdd_HHmmss", Locale.US);
		StreamingResponseBody stream = os -> {
			ObjectWriter writer = JsonMapper.builder().disable(MapperFeature.USE_ANNOTATIONS).build().writer()
					.without(SerializationFeature.INDENT_OUTPUT)
					.without(StreamWriteFeature.AUTO_CLOSE_TARGET);
			try (ZipOutputStream zipOut = new ZipOutputStream(os)) {
				long count = 0;
				int partNum = 0;
				Pager pager = new Pager();
				List<ParaObject> objects;
				do {
					objects = getDAO().readPage(app.getAppIdentifier(), pager);
					ZipEntry zipEntry = new ZipEntry(fileName + "_part" + (++partNum) + ".json");
					zipOut.putNextEntry(zipEntry);
					writer.writeValue(zipOut, objects);
					count += objects.size();
				} while (!objects.isEmpty());
				logger.info("Exported {} objects from app '{}'. (pager.count={})",
						count, app.getId(), pager.getCount());
			} catch (JacksonException | IOException e) {
				logger.error("Failed to export data.", e);
			}
		};
		return ResponseEntity.ok()
				.contentType(MediaType.parseMediaType("application/zip"))
				.header(HttpHeaders.CONTENT_DISPOSITION, "attachment;filename=" + fileName + ".zip")
				.body(stream);
	}

	/**
	 * Imports app data from a ZIP file.
	 * @param filename the imported file name
	 * @param req the request
	 * @return a response
	 */
	@PutMapping(value = "/_import", consumes = "application/zip")
	public ResponseEntity<?> restore(@RequestParam(name = "filename", required = false) String filename,
			HttpServletRequest req) {
		return restoreHandler(getPrincipalApp(), filename, req);
	}

	/**
	 * Handles the restore request.
	 * @param app the app
	 * @param filename the imported file name
	 * @param req the request
	 * @return a response
	 */
	public ResponseEntity<?> restoreHandler(App app, String filename, HttpServletRequest req) {
		if (app == null) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "App not found.");
		}
		return respondToClient(req, false, "Import failed.", () -> {
			ObjectReader reader = ParaObjectUtils.getJsonMapper()
					.readerFor(new TypeReference<Map<String, Object>>() {
					});
			int count = 0;
			int importBatchSize = Para.getConfig().importBatchSize();
			if (importBatchSize <= 0 || importBatchSize > 1000) {
				throw new IllegalArgumentException("import_batch_size must be between 1 and 1000");
			}
			long maxEntryBytes = Para.getConfig().importMaxEntryBytes();
			long maxTotalBytes = Para.getConfig().importMaxTotalBytes();
			long maxEntries = Para.getConfig().importMaxEntries();
			long maxObjects = Para.getConfig().importMaxObjects();
			long maxObjectBytes = Para.getConfig().importMaxObjectBytes();
			long maxBatchBytes = Para.getConfig().importMaxBatchBytes();
			Object requestDeadline = req.getAttribute(ImportDeadline.ATTRIBUTE);
			ImportDeadline deadline = requestDeadline instanceof ImportDeadline
					? (ImportDeadline) requestDeadline : new ImportDeadline(Para.getConfig().importMaxDurationSec());
			String importFilename = filename == null
					? app.getAppIdentifier().trim() + "_backup.zip" : filename;
			Sysprop s = new Sysprop();
			s.setType("paraimport");
			try (InputStream inputStream = req.getInputStream(); ZipInputStream zipIn = new ZipInputStream(inputStream)) {
				deadline.check();
				Object staged = req.getAttribute(FileBackedRequestWrapper.ATTRIBUTE);
				if (staged instanceof FileBackedRequestWrapper) {
					((FileBackedRequestWrapper) staged).validateZipStructure();
				}
				ZipEntry zipEntry;
				List<ParaObject> toCreate = new LinkedList<>();
				long[] totalBytes = {0};
				long[] pendingBudget = {0, 0};
				long entries = 0;
				while ((zipEntry = zipIn.getNextEntry()) != null) {
					deadline.check();
					if (++entries > maxEntries) {
						throw new ImportLimitException();
					}
					InputStream entry = new ImportEntryStream(zipIn, maxEntryBytes, maxTotalBytes, totalBytes, deadline);
					if (zipEntry.getName().endsWith(".json")) {
						count = Math.addExact(count, importEntry(entry, reader, app, importBatchSize,
								toCreate, maxObjects - count, maxObjectBytes, maxBatchBytes, pendingBudget, deadline));
					}
					byte[] discard = new byte[8192];
					int drained;
					while ((drained = entry.read(discard)) != -1) {
						if (drained == 0) {
							throw new IOException("Unable to read import entry.");
						}
					}
				}
				if (entries == 0) {
					throw new IOException("Import archive contains no entries.");
				}
				if (!toCreate.isEmpty()) {
					deadline.check();
					getDAO().createAll(app.getAppIdentifier(), toCreate);
				}
				deadline.check();
				s.setCreatorid(app.getAppIdentifier());
				s.setName(importFilename);
				s.addProperty("count", count);
				if (count > 0 && getDAO().create(app.getAppIdentifier(), s) == null) {
					throw new IllegalStateException("Failed to create import summary.");
				}
				logger.info("Processed {} objects from import for app '{}'", count, app.getId());
				return ResponseEntity.ok(s);
			} catch (Exception e) {
				return importFailure(e, app);
			}
		});
	}

	private ResponseEntity<?> importFailure(Exception e, App app) {
		for (Throwable cause = e; cause != null; cause = cause.getCause()) {
			if (cause instanceof ImportDeadline.ExpiredException) {
				return getStatusResponse(HttpStatus.REQUEST_TIMEOUT, "Import time limit exceeded.");
			}
			if (cause instanceof FileBackedRequestWrapper.BodyTooLargeException) {
				return getStatusResponse(HttpStatus.CONTENT_TOO_LARGE, "Request entity too large.");
			}
			if (cause instanceof FileBackedRequestWrapper.ArchiveLimitException
					|| cause instanceof ImportLimitException || cause instanceof StreamConstraintsException) {
				return getStatusResponse(HttpStatus.CONTENT_TOO_LARGE, "Import exceeds configured limits.");
			}
		}
		if (e instanceof IOException || e instanceof JacksonException) {
			logger.warn("Rejected malformed import for app '{}'.", app.getId());
			return getStatusResponse(HttpStatus.BAD_REQUEST, "Invalid import data.");
		}
		logger.error("Import failed for app '{}' ({}).", app.getId(), e.getClass().getSimpleName());
		return getStatusResponse(HttpStatus.INTERNAL_SERVER_ERROR, "Import failed.");
	}

	private int importEntry(InputStream entry, ObjectReader reader, App app, int batchSize,
			List<ParaObject> pending, long remainingObjects, long maxObjectBytes, long maxBatchBytes,
			long[] pendingBudget, ImportDeadline deadline) throws IOException {
		int count = 0;
		JsonFactory factory = ((JsonFactory) ParaObjectUtils.getJsonMapper().tokenStreamFactory()).rebuild()
				.streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(128)
						.maxStringLength((int) maxObjectBytes).maxNameLength((int) maxObjectBytes).build())
				.build();
		try (JsonParser parser = factory.createParser(ObjectReadContext.empty(), entry)) {
			if (parser.nextToken() != JsonToken.START_ARRAY) {
				throw new IOException("Import entry must contain an array.");
			}
			JsonToken token;
			while ((token = parser.nextToken()) != JsonToken.END_ARRAY) {
				deadline.check();
				if (token != JsonToken.START_OBJECT) {
					throw new IOException("Import array must contain objects.");
				}
				if (count >= remainingObjects) {
					throw new ImportLimitException();
				}
				long[] objectBudget = new long[2];
				ParaObject converted = readImportObject(parser, reader, maxObjectBytes, objectBudget, deadline);
				if (objectBudget[0] > maxBatchBytes || objectBudget[1] > 65536) {
					throw new ImportLimitException();
				}
				if (!pending.isEmpty() && (pending.size() >= batchSize
						|| pendingBudget[0] > maxBatchBytes - objectBudget[0]
						|| pendingBudget[1] > 65536 - objectBudget[1])) {
					deadline.check();
					getDAO().createAll(app.getAppIdentifier(), pending);
					pending.clear();
					pendingBudget[0] = 0;
					pendingBudget[1] = 0;
				}
				pending.add(converted);
				pendingBudget[0] += objectBudget[0];
				pendingBudget[1] += objectBudget[1];
				if (pending.size() >= batchSize) {
					deadline.check();
					getDAO().createAll(app.getAppIdentifier(), pending);
					pending.clear();
					pendingBudget[0] = 0;
					pendingBudget[1] = 0;
				}
				count = Math.addExact(count, 1);
			}
			if (parser.nextToken() != null) {
				throw new IOException("Unexpected data after import array.");
			}
		}
		return count;
	}

	private ParaObject readImportObject(JsonParser parser, ObjectReader reader, long maxBytes, long[] budget,
			ImportDeadline deadline)
			throws IOException {
		long start = parser.currentTokenLocation().getByteOffset();
		if (start < 0) {
			throw new IOException("Import JSON must use UTF-8.");
		}
		int depth = 0;
		try (TokenBuffer tokens = TokenBuffer.forBuffering(parser, parser.objectReadContext())) {
			do {
				deadline.check();
				JsonToken token = parser.currentToken();
				if (token == null) {
					throw new IOException("Incomplete import object.");
				}
				if (++budget[1] > 16384) {
					throw new ImportLimitException();
				}
				if (token == JsonToken.START_OBJECT || token == JsonToken.START_ARRAY) {
					depth++;
				} else if (token == JsonToken.END_OBJECT || token == JsonToken.END_ARRAY) {
					depth--;
				}
				tokens.copyCurrentEvent(parser);
				budget[0] = parser.currentLocation().getByteOffset() - start;
				if (budget[0] < 0 || budget[0] > maxBytes) {
					throw new ImportLimitException();
				}
				if (depth > 0) {
					parser.nextToken();
				}
			} while (depth > 0);
			Map<String, Object> object = reader.readValue(tokens);
			ParaObject converted = ParaObjectUtils.setAnnotatedFields(object);
			if (converted == null) {
				throw new IOException("Invalid import object.");
			}
			return converted;
		}
	}

	private static final class ImportLimitException extends IOException {
		private static final long serialVersionUID = 1L;
	}

	private static final class ImportEntryStream extends FilterInputStream {
		private final long entryLimit;
		private final long totalLimit;
		private final long[] total;
		private final ImportDeadline deadline;
		private long entryBytes;

		ImportEntryStream(InputStream in, long entryLimit, long totalLimit, long[] total, ImportDeadline deadline) {
			super(in);
			this.entryLimit = entryLimit;
			this.totalLimit = totalLimit;
			this.total = total;
			this.deadline = deadline;
		}

		@Override
		public int read() throws IOException {
			byte[] single = new byte[1];
			return read(single, 0, 1) == -1 ? -1 : single[0] & 0xff;
		}

		@Override
		public int read(byte[] b, int off, int len) throws IOException {
			deadline.check();
			if (len == 0) {
				return 0;
			}
			long remaining = Math.min(entryLimit - entryBytes, totalLimit - total[0]);
			int n = in.read(b, off, (int) Math.min(len, remaining < len ? remaining + 1 : len));
			deadline.check();
			if (n > remaining) {
				throw new ImportLimitException();
			}
			if (n > 0) {
				entryBytes += n;
				total[0] += n;
			}
			return n;
		}

		@Override
		public void close() {
			// The enclosing import owns the ZIP stream.
		}
	}

	/**
	 * Sends an email (authenticated).
	 * @param req the request
	 * @param res the response
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PostMapping("/_emails")
	public ResponseEntity<?> emails(HttpServletRequest req, HttpServletResponse res) throws IOException {
		HttpUtils.MultipartForm formData = HttpUtils.MultipartForm.fromJson(req.getInputStream());
		if (formData != null) {
			return respondToClient(req, () -> emailsHandler(getPrincipalApp(), null, formData, req, res));
		}
		return getStatusResponse(HttpStatus.BAD_REQUEST, "Invalid form data.");
	}

	// Public (unauthenticated) resource

	/**
	 * Sends an email (unauthenticated via public form).
	 * @param formData the form data
	 * @param appid the app id
	 * @param formid the form id
	 * @param req the request
	 * @param res the response
	 * @return a response
	 * @throws IOException if operation fails
	 */
	@PostMapping(value = "/_forms/{appid}/{formid}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
	public ResponseEntity<?> emails(HttpUtils.MultipartForm formData,
			@PathVariable String appid, @PathVariable String formid,
			HttpServletRequest req, HttpServletResponse res) throws IOException {
		return respondToClient(req, () -> emailsHandler(getDAO().read(App.id(appid)), formid, formData, req, res));
	}

	/**
	 * Handles email sending.
	 * @param app the app
	 * @param formId the form id
	 * @param formData the form data
	 * @param req the request
	 * @param res the response
	 * @return a response
	 * @throws IOException if operation fails
	 */
	public ResponseEntity<?> emailsHandler(App app, String formId, HttpUtils.MultipartForm formData,
			HttpServletRequest req, HttpServletResponse res) throws IOException {
		String redirectTo = null;
		HttpStatus status;
		String responseMsg;

		List<String> err = new LinkedList<>();
		err.addAll(List.of(ValidationUtils.validateObject(formData)));
		err.addAll(List.of(ValidationUtils.validateEmails(formData.getToEmails())));
		err.addAll(List.of(ValidationUtils.validateEmails(formData.getEmail())));
		String[] errors = err.toArray(String[]::new);

		if (app == null || errors.length > 0) {
			status = HttpStatus.BAD_REQUEST;
			responseMsg = "Invalid form data: " + String.join(", ", errors);
			if (!StringUtils.isBlank(formId) && app != null) {
				Form form = getDAO().read(app.getAppIdentifier(), formId);
				if (form != null) {
					redirectTo = form.getRedirectTo();
				}
			}
		} else {
			if (StringUtils.isBlank(formId)) {
				// scenario 1: authenticated email sending
				status = HttpUtils.sendEmail(formData, app, null);
				responseMsg = status.getReasonPhrase();
			} else {
				// scenario 2: unauthenticated email sending via HTML forms
				Form form = getDAO().read(app.getAppIdentifier(), formId);
				if (form != null) {
					redirectTo = form.getRedirectTo();
					// form settings take precedence
					formData.setToEmails(form.getNotifyEmails());
					formData.setPlaintextOnly(form.isPlaintextOnly());
					formData.setMarkdownEnabled(form.isMarkdownEnabled());

					if (HttpUtils.isValidCaptchaResponse(form.getCaptchaSecretKey(), req)) {
						status = HttpUtils.sendEmail(formData, app, form);
						responseMsg = status.getReasonPhrase();
						if (status.is2xxSuccessful() && form.isMessageStorageEnabled()) {
							Sysprop msg = new Sysprop();
							msg.setType("formdata");
							msg.setParentid(formId);
							msg.setName(formData.getName());
							msg.addProperty("email", formData.getEmail());
							msg.addProperty("subject", formData.getSubject());
							msg.addProperty("message", formData.getMessage());
							getDAO().create(app.getAppIdentifier(), msg);
						}
					} else {
						status = HttpStatus.FORBIDDEN;
						responseMsg = "Form validation failed due to invalid CAPTCHA response.";
						logger.warn("Email not sent via public API request for app '{}' "
								+ "because of invalid CAPTCHA response. form: {}", app.getAppIdentifier(), formId);
					}
				} else {
					redirectTo = req.getHeader(HttpHeaders.REFERER);
					status = HttpStatus.NOT_FOUND;
					responseMsg = "Form '" + formId + "' not found.";
				}
			}
		}
		if (Utils.isValidURL(redirectTo)) {
			UriComponentsBuilder uriBuilder = UriComponentsBuilder.fromUriString(redirectTo);
			if (!status.is2xxSuccessful()) {
				uriBuilder.queryParam("status", status.value()).queryParam("message", Utils.urlEncode(responseMsg));
			}
			return ResponseEntity.
					status(HttpStatus.FOUND).
					location(uriBuilder.build().toUri()).
					build();
		} else if (status.is2xxSuccessful()) {
			return ResponseEntity.status(status).build();
		} else {
			return getStatusResponse(status, responseMsg);
		}
	}

	/**
	 * Reads a link between two objects.
	 * @param type the type of first object
	 * @param id the id of first object
	 * @param type2 the type of second object
	 * @param id2 the id of second object
	 * @param childrenonly whether to include only direct child objects
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/{type}/{id}/links/{type2}/{id2}")
	public ResponseEntity<?> readLink(@PathVariable String type, @PathVariable String id,
			@PathVariable String type2, @PathVariable String id2,
			@RequestParam(required = false, defaultValue = "false") Boolean childrenonly, HttpServletRequest req) {
		Pager pager = pagerFromParams(0, null, null, true, null);
		return readLinks(type, id, type2, id2, null, null, null, false, childrenonly, pager);
	}

	/**
	 * Reads all links of a certain type for an object.
	 * @param type the object type
	 * @param id the object id
	 * @param type2 the linked object type
	 * @param query the search query
	 * @param field the field to search
	 * @param term the field value to match
	 * @param count whether to return only the result count
	 * @param childrenonly whether to include only direct child objects
	 * @param page the page number
	 * @param limit the maximum number of results
	 * @param desc whether to sort in descending order
	 * @param sort the field to sort by
	 * @param lastKey the key for the next page
	 * @param req the request
	 * @return a response
	 */
	@GetMapping("/{type}/{id}/links/{type2}")
	public ResponseEntity<?> readLinksForType(
			@PathVariable String type,
			@PathVariable String id,
			@PathVariable String type2,
			@RequestParam(name = "q", required = false) String query,
			@RequestParam(required = false) String field,
			@RequestParam(required = false) String term,
			@RequestParam(required = false, defaultValue = "false") Boolean count,
			@RequestParam(required = false, defaultValue = "false") Boolean childrenonly,
			@RequestParam(required = false) Integer page,
			@RequestParam(required = false) Integer limit,
			@RequestParam(required = false) Boolean desc,
			@RequestParam(name = "sort", required = false) String sort,
			@RequestParam(required = false) String lastKey,
			HttpServletRequest req) {
		Pager pager = pagerFromParams(page, sort, limit, desc, lastKey);
		return readLinks(type, id, type2, null, query, field, term, count, childrenonly, pager);
	}

	/**
	 * Creates a link between two objects.
	 * @param type the type of first object
	 * @param id the id of first object
	 * @param id2 the id of second object
	 * @param req the request
	 * @return a response
	 */
	@PostMapping("/{type}/{id}/links/{id2}")
	public ResponseEntity<?> createLink(@PathVariable String type, @PathVariable String id,
			@PathVariable String id2, HttpServletRequest req) {
		return respondToClient(req, () -> modifyLink(type, id, id2));
	}

	/**
	 * Creates or updates a link between two objects.
	 * @param type the type of first object
	 * @param id the id of first object
	 * @param id2 the id of second object
	 * @param req the request
	 * @return a response
	 */
	@PutMapping("/{type}/{id}/links/{id2}")
	public ResponseEntity<?> putLink(@PathVariable String type, @PathVariable String id,
			@PathVariable String id2, HttpServletRequest req) {
		return respondToClient(req, () -> modifyLink(type, id, id2));
	}

	/**
	 * Deletes a link between two objects.
	 * @param type the type of first object
	 * @param id the id of first object
	 * @param type2 the type of second object
	 * @param id2 the id of second object
	 * @param childrenonly whether to delete direct child objects only
	 * @param req the request
	 * @return a response
	 */
	@DeleteMapping("/{type}/{id}/links/{type2}/{id2}")
	public ResponseEntity<?> deleteLink(@PathVariable String type, @PathVariable String id,
			@PathVariable String type2, @PathVariable String id2,
			@RequestParam(required = false, defaultValue = "false") Boolean childrenonly, HttpServletRequest req) {
		return respondToClient(req, () -> deleteLinks(type, id, type2, id2, childrenonly));
	}

	/**
	 * Deletes all links for an object.
	 * @param type the object type
	 * @param id the object id
	 * @param childrenonly whether to delete direct child objects only
	 * @param req the request
	 * @return a response
	 */
	@DeleteMapping("/{type}/{id}/links")
	public ResponseEntity<?> deleteAllLinks(@PathVariable String type, @PathVariable String id,
			@RequestParam(required = false, defaultValue = "false") Boolean childrenonly, HttpServletRequest req) {
		return respondToClient(req, () -> deleteLinks(type, id, null, null, childrenonly));
	}

	private ResponseEntity<?> readLinks(String type, String id, String type2, String id2,
			String query, String field, String term, Boolean count, Boolean childrenOnly,
			Pager pager) {
		App app = getPrincipalApp();
		if (app == null) {
			return getStatusResponse(HttpStatus.BAD_REQUEST);
		}
		ResponseEntity<?> invalidType = validateLinkTypes(type, type2);
		if (invalidType != null) {
			return invalidType;
		}
		ParaObject pobj = loadObject(app, type, id);
		if (pobj == null || !SecurityUtils.checkImplicitAppPermissions(app, pobj) ||
				!SecurityUtils.checkIfUserCanModifyObject(app, pobj)) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "Object not found: " + id);
		}
		String resolvedType2 = StringUtils.isBlank(type2) ? null : ParaObjectUtils.toObject(app, type2).getType();
		return RestUtils.readLinksHandler(pobj, id2, resolvedType2, query, field, term, count, childrenOnly, pager);
	}

	private ResponseEntity<?> modifyLink(String type, String id, String id2) {
		App app = getPrincipalApp();
		if (app == null) {
			return getStatusResponse(HttpStatus.BAD_REQUEST);
		}
		ResponseEntity<?> invalidType = validateLinkTypes(type, null);
		if (invalidType != null) {
			return invalidType;
		}
		ParaObject pobj = loadObject(app, type, id);
		if (pobj == null || !SecurityUtils.checkImplicitAppPermissions(app, pobj) ||
				!SecurityUtils.checkIfUserCanModifyObject(app, pobj)) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "Object not found: " + id);
		}
		return RestUtils.createLinksHandler(pobj, id2);
	}

	private ResponseEntity<?> deleteLinks(String type, String id, String type2, String id2, Boolean childrenOnly) {
		App app = getPrincipalApp();
		if (app == null) {
			return getStatusResponse(HttpStatus.BAD_REQUEST);
		}
		ResponseEntity<?> invalidType = validateLinkTypes(type, type2);
		if (invalidType != null) {
			return invalidType;
		}
		ParaObject pobj = loadObject(app, type, id);
		if (pobj == null || !SecurityUtils.checkImplicitAppPermissions(app, pobj) ||
				!SecurityUtils.checkIfUserCanModifyObject(app, pobj)) {
			return getStatusResponse(HttpStatus.NOT_FOUND, "Object not found: " + id);
		}
		String resolvedType2 = StringUtils.isBlank(type2) ? null : ParaObjectUtils.toObject(app, type2).getType();
		return RestUtils.deleteLinksHandler(pobj, id2, resolvedType2, childrenOnly);
	}

	private ResponseEntity<?> setupInternal(String appid, String name, String creatorid, String sharedIndex,
			String sharedTable) {
		if (StringUtils.isBlank(appid)) {
			return ResponseEntity.ok(Para.setup());
		}
		App app = SecurityUtils.getAuthenticatedApp();
		if (app != null && app.isRootApp()) {
			boolean useSharedIndex = "true".equalsIgnoreCase(sharedIndex);
			boolean useSharedTable = "true".equalsIgnoreCase(sharedTable);
			return ResponseEntity.ok(Para.newApp(appid, name, creatorid, useSharedIndex, useSharedTable));
		}
		return getStatusResponse(HttpStatus.FORBIDDEN, "Only root app can create and initialize other apps.");
	}

	private ResponseEntity<?> validateTypeName(String type) {
		if (ParaObjectUtils.isValidTypeName(type)) {
			return null;
		}
		return getStatusResponse(HttpStatus.BAD_REQUEST, "Invalid type name: " + type);
	}

	private ResponseEntity<?> validateLinkTypes(String type, String type2) {
		ResponseEntity<?> invalidType = validateTypeName(type);
		if (invalidType != null) {
			return invalidType;
		}
		if (StringUtils.isNotBlank(type2)) {
			return validateTypeName(type2);
		}
		return null;
	}

	private String resolveType(App app, String typeParam) {
		if (app == null || StringUtils.isBlank(typeParam)) {
			return typeParam;
		}
		Map<String, String> types = ParaObjectUtils.getAllTypes(app);
		String resolved = types.get(typeParam);
		return (resolved == null) ? typeParam : resolved;
	}

	private ParaObject loadObject(App app, String typeParam, String id) {
		if (app == null || StringUtils.isBlank(typeParam) || StringUtils.isBlank(id)) {
			return null;
		}
		String type = resolveType(app, typeParam);
		if (StringUtils.isBlank(type)) {
			return null;
		}
		ParaObject pobj = ParaObjectUtils.toObject(app, type);
		if (pobj != null) {
			pobj.setId(id);
			return getDAO().read(app.getAppIdentifier(), pobj.getId());
		}
		return null;
	}

	private ResponseEntity<?> respondToClient(HttpServletRequest req, Callable<ResponseEntity<?>> r) {
		return respondToClient(req, true, null, r);
	}

	private ResponseEntity<?> respondToClient(HttpServletRequest req, boolean allowImmediate,
			String safeErrorMessage, Callable<ResponseEntity<?>> r) {
		if (allowImmediate && "true".equals(req.getHeader("X-Para-Respond-Immediately"))) {
			Para.getExecutorService().submit(r);
			return ResponseEntity.ok().build();
		} else {
			try {
				return r.call();
			} catch (Exception e) {
				if (safeErrorMessage == null) {
					logger.error(null, e);
					return getStatusResponse(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage());
				}
				logger.error("Request failed ({}).", e.getClass().getSimpleName());
				return getStatusResponse(HttpStatus.INTERNAL_SERVER_ERROR, safeErrorMessage);
			}
		}
	}
}
