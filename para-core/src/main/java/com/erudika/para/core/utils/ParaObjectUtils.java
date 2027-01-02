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
package com.erudika.para.core.utils;

import com.erudika.para.core.Address;
import com.erudika.para.core.App;
import com.erudika.para.core.Form;
import com.erudika.para.core.Linker;
import com.erudika.para.core.ParaObject;
import com.erudika.para.core.Sysprop;
import com.erudika.para.core.Tag;
import com.erudika.para.core.Translation;
import com.erudika.para.core.User;
import com.erudika.para.core.Vote;
import com.erudika.para.core.Webhook;
import com.erudika.para.core.annotations.Stored;
import static com.erudika.para.core.utils.Utils.getAllDeclaredFields;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.beanutils.BeanUtils;
import org.apache.commons.beanutils.PropertyUtils;
import org.apache.commons.collections.bidimap.DualHashBidiMap;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Contains methods for object/grid mapping, JSON serialization, class scanning and resolution.
 * @author Alex Bogdanovski [alex@erudika.com]
 */
@SuppressWarnings("unchecked")
public final class ParaObjectUtils {

	private static final Logger logger = LoggerFactory.getLogger(ParaObjectUtils.class);
	// maps plural to singular type definitions
	// maps lowercase simple names to class objects
	private static final Map<String, Class<? extends ParaObject>> CORE_CLASSES = new DualHashBidiMap();
	private static final Map<String, Class<? extends ParaObject>> CORE_PARA_CLASSES = new DualHashBidiMap();
	private static final ObjectMapper JSON_MAPPER = JsonMapper.builder()
			.enable(DeserializationFeature.ACCEPT_EMPTY_STRING_AS_NULL_OBJECT)
			.disable(SerializationFeature.INDENT_OUTPUT)
			.changeDefaultPropertyInclusion(incl -> incl.
					withContentInclusion(JsonInclude.Include.NON_NULL).
					withValueInclusion(JsonInclude.Include.NON_NULL))
			.findAndAddModules()
			.build();
	private static final Set<String> RESERVED_TYPE_NAMES = Set.of("search", "utils", "para");
	private static final Pattern VALID_TYPE_NAME = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._-]*$");

	static {

		CORE_PARA_CLASSES.put(Address.class.getSimpleName().toLowerCase(), Address.class);
		CORE_PARA_CLASSES.put(App.class.getSimpleName().toLowerCase(), App.class);
		CORE_PARA_CLASSES.put(Linker.class.getSimpleName().toLowerCase(), Linker.class);
		CORE_PARA_CLASSES.put(Sysprop.class.getSimpleName().toLowerCase(), Sysprop.class);
		CORE_PARA_CLASSES.put(Tag.class.getSimpleName().toLowerCase(), Tag.class);
		CORE_PARA_CLASSES.put(Translation.class.getSimpleName().toLowerCase(), Translation.class);
		CORE_PARA_CLASSES.put(User.class.getSimpleName().toLowerCase(), User.class);
		CORE_PARA_CLASSES.put(Vote.class.getSimpleName().toLowerCase(), Vote.class);
		CORE_PARA_CLASSES.put(Webhook.class.getSimpleName().toLowerCase(), Webhook.class);
		CORE_PARA_CLASSES.put(Form.class.getSimpleName().toLowerCase(), Form.class);
	}

	private ParaObjectUtils() { }

	/**
	 * A Jackson {@code ObjectMapper}.
	 *
	 * @return JSON object mapper
	 */
	static ObjectMapper getJsonMapper() {
		return JSON_MAPPER;
	}

	/**
	 * A Jackson JSON reader.
	 *
	 * @param type the type to read
	 * @return JSON object reader
	 */
	public static JsonReader jsonReader(Class<?> type) {
		return new JsonReader(JSON_MAPPER.reader().forType(type));
	}

	/**
	 * Returns a configured JSON reader for a generic type.
	 * @param typeReference the type to read
	 * @return JSON reader
	 */
	public static JsonReader jsonReader(tools.jackson.core.type.TypeReference<?> typeReference) {
		return new JsonReader(JSON_MAPPER.readerFor(typeReference));
	}

	/**
	 * Converts an object to a JSON tree using the internal object mapper.
	 * @param obj an object
	 * @return JSON tree
	 */
	public static JsonNode toJsonNode(Object obj) {
		return JSON_MAPPER.valueToTree(obj);
	}

	/**
	 * Returns a copy of the configured JSON stream factory.
	 * @return configured JSON factory
	 */
	public static tools.jackson.core.json.JsonFactory jsonFactory() {
		return ((tools.jackson.core.json.JsonFactory) JSON_MAPPER.tokenStreamFactory()).rebuild().build();
	}

	/**
	 * A Jackson JSON writer. Pretty print is on.
	 *
	 * @return JSON object writer
	 */
	public static JsonWriter jsonWriter() {
		return new JsonWriter(JSON_MAPPER.writer());
	}

	/**
	 * A Jackson JSON writer. Pretty print is off.
	 *
	 * @return JSON object writer with indentation disabled
	 */
	public static JsonWriter jsonWriterNoIndent() {
		return new JsonWriter(JSON_MAPPER.writer().without(SerializationFeature.INDENT_OUTPUT));
	}

	/**
	 * Converts an object to JSON string using the internal object mapper.
	 * @param obj an object
	 * @return JSON string
	 */
	public static String serializeToJson(Object obj) {
		return jsonWriterNoIndent().writeValueAsString(obj);
	}

	/**
	 * Reads JSON values using Para's configured mapper.
	 */
	public static final class JsonReader {
		private final ObjectReader reader;

		private JsonReader(ObjectReader reader) {
			this.reader = reader;
		}

		/**
		 * Reads a JSON string into the configured target type.
		 * @param input JSON input
		 * @param <T> target type
		 * @return the deserialized value
		 * @throws tools.jackson.core.JacksonException if the input cannot be parsed or mapped
		 */
		public <T> T readValue(String input) throws tools.jackson.core.JacksonException {
			return reader.readValue(input);
		}

		/**
		 * Reads an input stream into the configured target type.
		 * @param input JSON input stream
		 * @param <T> target type
		 * @return the deserialized value
		 * @throws java.io.IOException if the input cannot be read or mapped
		 */
		public <T> T readValue(java.io.InputStream input) throws java.io.IOException {
			return reader.readValue(input);
		}

		/**
		 * Converts a JSON tree to the configured target type.
		 * @param input JSON tree
		 * @param <T> target type
		 * @return the deserialized value
		 * @throws tools.jackson.core.JacksonException if the tree cannot be mapped
		 */
		public <T> T readValue(JsonNode input) throws tools.jackson.core.JacksonException {
			return reader.readValue(input);
		}

		/**
		 * Reads a buffered JSON value into the configured target type.
		 * @param input buffered JSON value
		 * @param <T> target type
		 * @return the deserialized value
		 * @throws java.io.IOException if the value cannot be read or mapped
		 */
		public <T> T readValue(tools.jackson.databind.util.TokenBuffer input) throws java.io.IOException {
			return reader.readValue(input);
		}

		/**
		 * Reads a JSON tree from an input stream.
		 * @param input JSON input stream
		 * @return the parsed JSON tree
		 * @throws java.io.IOException if the input cannot be read or parsed
		 */
		public JsonNode readTree(java.io.InputStream input) throws java.io.IOException {
			return reader.readTree(input);
		}

		/**
		 * Reads a sequence of values and applies an action to each value as it is parsed.
		 * @param input JSON input stream
		 * @param action action to apply to each parsed value
		 * @param <T> target type
		 * @throws java.io.IOException if the input cannot be read or mapped
		 */
		public <T> void forEachValue(java.io.InputStream input, java.util.function.Consumer<T> action)
				throws java.io.IOException {
			try (tools.jackson.databind.MappingIterator<T> values = reader.readValues(input)) {
				while (values.hasNext()) {
					action.accept(values.next());
				}
			}
		}
	}

	/**
	 * Writes JSON values using Para's configured mapper.
	 */
	public static final class JsonWriter {
		private final ObjectWriter writer;

		private JsonWriter(ObjectWriter writer) {
			this.writer = writer;
		}

		/**
		 * Returns a writer configured for the given value type.
		 * @param type value type
		 * @return a writer for the specified type
		 */
		public JsonWriter forType(Class<?> type) {
			return new JsonWriter(writer.forType(type));
		}

		/**
		 * Serializes a value as a JSON string.
		 * @param value value to serialize
		 * @return serialized JSON
		 * @throws tools.jackson.core.JacksonException if the value cannot be serialized
		 */
		public String writeValueAsString(Object value) throws tools.jackson.core.JacksonException {
			return writer.writeValueAsString(value);
		}

		/**
		 * Serializes a value as UTF-8 JSON bytes.
		 * @param value value to serialize
		 * @return serialized JSON bytes
		 * @throws tools.jackson.core.JacksonException if the value cannot be serialized
		 */
		public byte[] writeValueAsBytes(Object value) throws tools.jackson.core.JacksonException {
			return writer.writeValueAsBytes(value);
		}

		/**
		 * Writes a value as JSON to an output stream.
		 * @param output destination stream
		 * @param value value to serialize
		 * @throws java.io.IOException if writing fails
		 */
		public void writeValue(java.io.OutputStream output, Object value) throws java.io.IOException {
			writer.writeValue(output, value);
		}
	}

	/////////////////////////////////////////////
	//	     OBJECT MAPPING & CLASS UTILS
	/////////////////////////////////////////////

	/**
	 * Returns a map of the core data types.
	 * @return a map of type plural - type singular form
	 */
	public static Map<String, String> getCoreTypes() {
		return getCoreClassesMap().values().stream().
				collect(Collectors.toMap(k -> Utils.singularToPlural(Utils.type(k)), v -> Utils.type(v)));
	}

	/**
	 * Returns a map of the core data types declared in Para Core only.
	 * @return a map of type plural - type singular form
	 */
	public static Map<String, String> getCoreParaTypes() {
		return CORE_PARA_CLASSES.values().stream().
				collect(Collectors.toMap(k -> Utils.singularToPlural(Utils.type(k)), v -> Utils.type(v)));
	}

	/**
	 * Returns a map of all registered types.
	 * @param app the app to search for custom types
	 * @return a map of plural - singular form of type names
	 */
	public static Map<String, String> getAllTypes(App app) {
		Map<String, String> map = new LinkedHashMap<>(getCoreTypes());
		if (app != null) {
			map.putAll(app.getDatatypes());
		}
		return map;
	}

	/**
	 * Checks whether a type name is valid for use in API routes and request payloads.
	 * Valid names start with a letter or digit, contain only letters, digits, dots, underscores or hyphens,
	 * and are not reserved API keywords.
	 *
	 * @param type a type name
	 * @return true if the type name is valid
	 */
	public static boolean isValidTypeName(String type) {
		return type != null && VALID_TYPE_NAME.matcher(type).matches()
				&& !RESERVED_TYPE_NAMES.contains(type.toLowerCase(Locale.ROOT));
	}

	/**
	 * Object types should not start with '_' because it is in conflict with the API. Some API resources have a path
	 * which also starts with '_' like {@code  /v1/_me}. Also ignore types containing reserved keywords "utils",
	 * "search".
	 *
	 * @param <P> the object type
	 * @param obj an object
	 * @return obj - the same object with the correct type
	 */
	public static <P extends ParaObject> P checkAndFixType(P obj) {
		if (obj != null) {
			if (Strings.CS.startsWith(obj.getType(), "_")) {
				obj.setType(obj.getType().replaceAll("^[_]*", ""));
			}
			if (Strings.CS.contains(obj.getType(), "#")) {
				// ElasticSearch doesn't allow # in type mappings
				obj.setType(obj.getType().replaceAll("#", ""));
			}
			if (Strings.CS.contains(obj.getType(), "/")) {
				// type must not contain "/"
				obj.setType(obj.getType().replaceAll("/", ""));
			}
			if (StringUtils.isBlank(obj.getType()) || Strings.CI.equalsAny(obj.getType(), "search", "utils", "para")) {
				obj.setType(Utils.type(Sysprop.class));
			}
		}
		return obj;
	}

	/**
	 * Returns the app identifier by parsing the Authorization.
	 * @param authorization Authorization header
	 * @return appid
	 */
	public static String getAppidFromAuthHeader(String authorization) {
		if (StringUtils.isBlank(authorization)) {
			return "";
		}
		String appid = "";
		// JWT token
		if (Strings.CS.startsWith(authorization, "Bearer")) {
			try {
				String[] parts = StringUtils.split(authorization, '.');
				if (parts.length > 1) {
					Map<String, Object> jwt = jsonReader(Map.class).readValue(Utils.base64dec(parts[1]));
					if (jwt != null && jwt.containsKey(Config._APPID)) {
						appid = (String) jwt.get(Config._APPID);
					}
				}
			} catch (Exception e) { }
		} else if (Strings.CS.startsWith(authorization, "Anonymous")) {
			// Anonymous request - no signature or JWT
			appid = StringUtils.substringAfter(authorization, "Anonymous").trim();
		} else {
			// Amazon Signature v4
			appid = StringUtils.substringBetween(authorization, "=", "/");
		}
		if (StringUtils.isBlank(appid)) {
			return "";
		}
		return App.id(appid).substring(4);
	}

	/**
	 * Checks if the type of an object matches its real Class name.
	 *
	 * @param so an object
	 * @return true if the types match
	 */
	public static boolean typesMatch(ParaObject so) {
		return (so == null) ? false : so.getClass().equals(toClass(so.getType()));
	}

	/**
	 * Returns a map of annotated fields.
	 * @see #getAnnotatedFields(com.erudika.para.core.ParaObject, java.lang.Class, boolean)
	 * @param <P> the object type
	 * @param pojo the object to convert to a map
	 * @return a map of fields and their values
	 */
	public static <P extends ParaObject> Map<String, Object> getAnnotatedFields(P pojo) {
		return getAnnotatedFields(pojo, null);
	}

	/**
	 * Returns a map of annotated fields.
	 * @see #getAnnotatedFields(com.erudika.para.core.ParaObject, java.lang.Class, boolean)
	 * @param <P> the object type
	 * @param pojo the object to convert to a map
	 * @param filter a filter annotation. fields that have it will be skipped
	 * @return a map of fields and their values
	 */
	public static <P extends ParaObject> Map<String, Object> getAnnotatedFields(P pojo,
			Class<? extends Annotation> filter) {
		return getAnnotatedFields(pojo, filter, true);
	}

	/**
	 * Returns a map of annotated fields.
	 * @see #getAnnotatedFields(com.erudika.para.core.ParaObject, java.lang.Class, boolean)
	 * @param <P> the object type
	 * @param pojo the object to convert to a map
	 * @param flattenNestedObjectsToString flattens nested objects to a JSON string, true by default.
	 * @return a map of fields and their values
	 */
	public static <P extends ParaObject> Map<String, Object> getAnnotatedFields(P pojo,
			boolean flattenNestedObjectsToString) {
		return getAnnotatedFields(pojo, null, flattenNestedObjectsToString);
	}

	/**
	 * Returns a map of annotated fields of a domain object. Only annotated fields are returned. This method forms the
	 * basis of an Object/Grid Mapper. It converts an object to a map of key/value pairs. That map can later be
	 * persisted to a data store.
	 * <br>
	 * If {@code flattenNestedObjectsToString} is true all field values that are objects (i.e. not primitive types or
	 * wrappers) are converted to a JSON string otherwise they are left as they are and will be serialized as regular
	 * JSON objects later (structure is preserved). Null is considered a primitive type. Transient fields and
	 * serialVersionUID are skipped.
	 *
	 * @param <P> the object type
	 * @param pojo the object to convert to a map
	 * @param filter a filter annotation. fields that have it will be skipped
	 * @param flattenNestedObjectsToString true if you want to flatten the nested objects to a JSON string.
	 * @return a map of fields and their values
	 */
	public static <P extends ParaObject> Map<String, Object> getAnnotatedFields(P pojo,
			Class<? extends Annotation> filter, boolean flattenNestedObjectsToString) {
		LinkedHashMap<String, Object> map = new LinkedHashMap<>();
		if (pojo == null) {
			return map;
		}
		try {
			List<Field> fields = getAllDeclaredFields(pojo.getClass());
			Set<String> annotatedFields = new HashSet<String>(fields.size());
			boolean hasJsonAnnotations = false;
			// filter transient fields and those without annotations
			for (Field field : fields) {
				if (field.isAnnotationPresent(Stored.class) && !isIgnoredField(field, filter)) {
					String name = field.getName();
					Object value = PropertyUtils.getProperty(pojo, name);
					if (!Utils.isBasicType(field.getType()) && flattenNestedObjectsToString) {
						value = jsonWriterNoIndent().writeValueAsString(value);
					}
					if (Arrays.stream(field.getAnnotations()).
							map((a) -> a.annotationType().getSimpleName()).
							anyMatch((a) -> Strings.CI.startsWith(a, "Json"))) {
						annotatedFields.add(name);
						hasJsonAnnotations = true;
					}
					map.put(name, value);
				}
			}
			if (hasJsonAnnotations) {
				// if @Json* annotations are present - overwrite serialized values with the those from Jackson
				JsonNode dataNode = getJsonMapper().valueToTree(pojo);
				Map<String, Object> props = getJsonMapper().convertValue(dataNode, Map.class);
				for (Map.Entry<String, Object> entry : props.entrySet()) {
					if (annotatedFields.contains(entry.getKey())) {
						map.put(entry.getKey(), entry.getValue());
					}
				}
			}
		} catch (Exception ex) {
			logger.error(null, ex);
		}

		return Collections.unmodifiableMap(map);
	}

	/**
	 * Populates an object from a map of fields and values.
	 * @see #setAnnotatedFields(com.erudika.para.core.ParaObject, java.util.Map, java.lang.Class)
	 * @param <P> the object type
	 * @param data the map of fields/values
	 * @return the populated object
	 */
	public static <P extends ParaObject> P setAnnotatedFields(Map<String, Object> data) {
		return setAnnotatedFields(null, data, null);
	}

	/**
	 * Converts a map of fields/values to a domain object. Only annotated fields are populated. This method forms the
	 * basis of an Object/Grid Mapper.
	 * <br>
	 * Map values that are JSON objects are converted to their corresponding Java types. Nulls and primitive types are
	 * preserved.
	 *
	 * @param <P> the object type
	 * @param pojo the object to populate with data
	 * @param data the map of fields/values
	 * @param filter a filter annotation. fields that have it will be skipped
	 * @return the populated object
	 */
	public static <P extends ParaObject> P setAnnotatedFields(P pojo, Map<String, Object> data,
			Class<? extends Annotation> filter) {
		if (data == null || data.isEmpty()) {
			return null;
		}
		try {
			if (pojo == null) {
				// try to find a declared class in the core package
				pojo = (P) toClass((String) data.get(Config._TYPE)).getConstructor().newInstance();
			}
			List<Field> fields = getAllDeclaredFields(pojo.getClass());
			Map<String, Object> unknownProps = new LinkedHashMap<>(data);
			Map<String, Object> props = new LinkedHashMap<>(data.size());
			for (Field field : fields) {
				String name = field.getName();
				Object value = data.get(name);
				if (field.isAnnotationPresent(Stored.class) && !isIgnoredField(field, filter)) {
					// try to read a default value from the bean if any
					if (value == null && PropertyUtils.isReadable(pojo, name)) {
						value = PropertyUtils.getProperty(pojo, name);
					}
					// handle complex JSON objects deserialized to Maps, Arrays, etc.
					if (!Utils.isBasicType(field.getType()) && value instanceof String) {
						value = parseFlattenedObject(field, value.toString(), props);
					}
					setAnnotatedField(pojo, props, name, value);
				}
				unknownProps.remove(name); // filter known props
				if (isPropertiesFieldOfDifferentType(name, value)) {
					unknownProps.put("properties", value);
				}
			}
			if (!props.isEmpty()) {
				JsonNode dataNode = getJsonMapper().convertValue(props, JsonNode.class);
				getJsonMapper().readerForUpdating(pojo).readValue(dataNode);
			}
			// handle unknown (user-defined) fields
			setUserDefinedProperties(pojo, unknownProps);
		} catch (Exception ex) {
			logger.error(null, ex);
			pojo = null;
		}
		return pojo;
	}

	private static Object parseFlattenedObject(Field field, String stringValue, Map<String, Object> props) {
		try {
			return getJsonMapper().readValue(stringValue, getJsonMapper().constructType(field.getGenericType()));
		} catch (Exception e) {
			if (!isPropertiesField(field.getName())) {
				props.put(field.getName(), stringValue);
			}
		}
		return stringValue;
	}

	private static <P> void setAnnotatedField(P pojo, Map<String, Object> props, String name, Object value) {
		if (value != null && !props.containsKey(name)) {
			try {
				// perform micro conversion to the correct field type
				BeanUtils.setProperty(pojo, name, value);
			} catch (Exception e) {
				if (!isPropertiesField(name)) {
					props.put(name, value);
				}
			}
		}
	}

	private static boolean isPropertiesField(String name) {
		return Config._PROPERTIES.equals(name);
	}

	private static boolean isPropertiesFieldOfDifferentType(String name, Object value) {
		return isPropertiesField(name) && !(value instanceof Map);
	}

	private static boolean isIgnoredField(Field field, Class<? extends Annotation> filter) {
		return ((filter == null) ? false : field.isAnnotationPresent(filter));
	}

	/**
	 * Handles "unknown" or user-defined fields. The Para object is populated with custom fields
	 * which are stored within the "properties" field of {@link Sysprop}. Unknown or user-defined properties are
	 * those which are not declared inside a Java class, but come from an API request.
	 * @param pojo a Para object
	 * @param props properties to apply to the object.
	 */
	private static <P> void setUserDefinedProperties(P pojo, Map<String, Object> props) {
		if (props != null && pojo instanceof Sysprop) {
			for (Map.Entry<String, Object> entry : props.entrySet()) {
				String name = entry.getKey();
				Object value = entry.getValue();
				// handle the case where we have custom user-defined properties
				// which are not defined as Java class fields
				if (!PropertyUtils.isReadable(pojo, name) || isPropertiesFieldOfDifferentType(name, value)) {
					if (value == null) {
						((Sysprop) pojo).removeProperty(name);
					} else {
						((Sysprop) pojo).addProperty(name, value);
					}
				}
			}
		}
	}

	/**
	 * Constructs a new instance of a core object.
	 *
	 * @param <P> the object type
	 * @param app an app object
	 * @param type the simple name of a class
	 * @return a new instance of a core class. Defaults to {@link com.erudika.para.core.Sysprop}.
	 * @see #toClass(java.lang.String)
	 */
	public static <P extends ParaObject> P toObject(App app, String type) {
		try {
			if (app == null) {
				return (P) toClass(type).getConstructor().newInstance();
			} else {
				Map<String, String> alltypes = getAllTypes(app);
				String typ = alltypes.containsKey(type) ? alltypes.get(type) : type;
				P p = (P) toClass(type).getConstructor().newInstance();
				p.setType(typ);
				return p;
			}
		} catch (Exception ex) {
			logger.error(null, ex);
			return null;
		}
	}

	/**
	 * Converts a class name to a real Class object.
	 *
	 * @param type the simple name of a class
	 * @return the Class object or {@link com.erudika.para.core.Sysprop} if the class was not found.
	 * @see java.lang.Class#forName(java.lang.String)
	 */
	public static Class<? extends ParaObject> toClass(String type) {
		return toClass(type, Sysprop.class);
	}

	/**
	 * Converts a class name to a real {@link com.erudika.para.core.ParaObject} subclass. Defaults to
	 * {@link com.erudika.para.core.Sysprop} if the class was not found in the core package path.
	 *
	 * @param type the simple name of a class
	 * @param defaultClass returns this type if the requested class was not found on the classpath.
	 * @return the Class object. Returns null if defaultClass is null.
	 * @see java.lang.Class#forName(java.lang.String)
	 * @see com.erudika.para.core.Sysprop
	 */
	public static Class<? extends ParaObject> toClass(String type, Class<? extends ParaObject> defaultClass) {
		Class<? extends ParaObject> returnClass = defaultClass;
		if (StringUtils.isBlank(type) || !getCoreClassesMap().containsKey(type)) {
			return returnClass;
		}
		return getCoreClassesMap().get(type);
	}

	/**
	 * Searches through the Para core package and {@code Config.CORE_PACKAGE_NAME} package for {@link ParaObject}
	 * subclasses and adds their names them to the map.
	 *
	 * @return a map of simple class names (lowercase) to class objects
	 */
	@SuppressWarnings("unchecked")
	public static Map<String, Class<? extends ParaObject>> getCoreClassesMap() {
		if (CORE_CLASSES.isEmpty()) {
			try {
				CORE_CLASSES.putAll(CORE_PARA_CLASSES);
				if (!Para.getConfig().getConfigParam("core_package_name", "").isEmpty()) {
					logger.warn("Using deprecated configuration 'core_package_name' - "
							+ "declare all custom classes manually via Para.registerCoreClasses()");
				}
			} catch (Exception ex) {
				logger.error(null, ex);
			}
		}
		return Collections.unmodifiableMap(CORE_CLASSES);
	}

	/**
	 * Explicitly registers core classes for reflection.
	 * @param classes a list of classes
	 */
	public static void registerCoreClasses(Set<Class<? extends ParaObject>> classes) {
		if (classes != null && !classes.isEmpty()) {
			getCoreClassesMap();
			for (Class<? extends ParaObject> clazz : classes) {
				CORE_CLASSES.putIfAbsent(clazz.getSimpleName().toLowerCase(), clazz);
			}
		}
	}

	/**
	 * Converts a JSON string to a domain object. If we can't match the JSON to a core object, we fall back to
	 * {@link com.erudika.para.core.Sysprop}.
	 *
	 * @param <P> type of object to convert
	 * @param json the JSON string
	 * @return a core domain object or null if the string was blank
	 */
	public static <P extends ParaObject> P fromJSON(String json) {
		if (StringUtils.isBlank(json)) {
			return null;
		}
		try {
			Map<String, Object> map = jsonReader(Map.class).readValue(json);
			return setAnnotatedFields(map);
		} catch (Exception e) {
			logger.error(null, e);
		}
		return null;
	}

	/**
	 * Converts a domain object to JSON.
	 *
	 * @param <P> type of object to convert
	 * @param obj a domain object
	 * @return the JSON representation of that object
	 */
	public static <P extends ParaObject> String toJSON(P obj) {
		if (obj == null) {
			return "{}";
		}
		try {
			return jsonWriter().writeValueAsString(obj);
		} catch (Exception e) {
			logger.error(null, e);
		}
		return "{}";
	}

}
