/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sms;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * A provider described in JSON instead of code. The idea is the Connect for Life SMS module's template;
 * the format is our own and smaller. It is described in docs/runbooks/sms-gateway.md.
 * <p>
 * Values are put in once, after the JSON is parsed: a value is never read as part of the template, and it is
 * encoded for the place it goes to. The number, the text and the secret may not be in the address, where
 * servers and proxies log them.
 */
final class SmsHttpTemplate {

	private static final ObjectMapper STRICT = new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

	private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([^{}]*)\\}\\}");

	private static final Set<String> NAMES = names("to", "toDigits", "text", "sender", "reference", "username", "secret");

	private static final Set<String> PATH_NAMES = names("sender", "username");

	/** Set by the gateway itself; Authorization belongs in "authentication", so that no key is written here. */
	private static final Set<String> OWN_HEADERS = names("authorization", "proxy-authorization", "host",
	    "content-type", "content-length", "transfer-encoding", "connection", "accept", "cookie");

	private static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9-]{1,60}");

	/** The values that placeholders stand for. */
	static final class Values {

		private final Map<String, String> values = new LinkedHashMap<String, String>();

		Values(SmsMessage message, SmsCredentials credentials) {
			values.put("to", message.getTo());
			values.put("toDigits", message.getToDigits());
			values.put("text", message.getText());
			values.put("sender", message.getSender());
			values.put("reference", message.getReference());
			values.put("username", credentials.getUsername());
			values.put("secret", credentials.getSecret());
		}

		/** One pass: what a value itself contains is never replaced. */
		private String fill(String template, boolean encode) {
			Matcher matcher = PLACEHOLDER.matcher(template);
			StringBuffer filled = new StringBuffer();
			while (matcher.find()) {
				String value = values.get(matcher.group(1));
				matcher.appendReplacement(filled, Matcher.quoteReplacement(encode ? SmsHttp.encode(value).replace("+",
				    "%20") : value));
			}
			return matcher.appendTail(filled).toString();
		}
	}

	private String method;

	private String path;

	private boolean json;

	private JsonNode body;

	private final Map<String, String> headers = new LinkedHashMap<String, String>();

	private String authentication;

	private String authenticationHeader;

	private String authenticationPrefix;

	private String tokenUrl;

	private String scope;

	private String successPath;

	private final Set<String> successValues = new HashSet<String>();

	private String idPath;

	private String errorPath;

	private final Set<Integer> tryLaterStatuses = new HashSet<Integer>();

	private final Set<String> used = new HashSet<String>();

	private SmsHttpTemplate() {
	}

	/** @throws IllegalArgumentException saying what is wrong, without repeating a value */
	static SmsHttpTemplate parse(String text) {
		if (text == null || text.trim().isEmpty()) {
			throw new IllegalArgumentException("no template is set");
		}
		JsonNode root;
		try {
			root = STRICT.readTree(text);
		}
		catch (IOException e) {
			throw new IllegalArgumentException("not valid JSON");
		}
		SmsHttpTemplate template = new SmsHttpTemplate();
		only(root, "the template", "method", "path", "format", "headers", "authentication", "body", "response");
		template.readRequest(root);
		template.readAuthentication(root.path("authentication"));
		template.readResponse(root.path("response"));
		return template;
	}

	private void readRequest(JsonNode root) {
		method = string(root, "method", "POST").toUpperCase(Locale.ROOT);
		if (!"POST".equals(method) && !"PUT".equals(method)) {
			throw new IllegalArgumentException("method must be POST or PUT");
		}
		path = string(root, "path", "");
		if (!path.startsWith("/") || path.startsWith("//")) {
			throw new IllegalArgumentException("path must start with one / : the host is " + SmsSettings.GP_BASE_URL);
		}
		check(path, "path", PATH_NAMES);
		String format = string(root, "format", "json");
		if (!"json".equals(format) && !"form".equals(format)) {
			throw new IllegalArgumentException("format must be json or form");
		}
		json = "json".equals(format);
		body = root.path("body");
		if (!body.isObject()) {
			throw new IllegalArgumentException("body must be an object");
		}
		checkBody(body, json);
		if (!used.contains("text") || !(used.contains("to") || used.contains("toDigits"))) {
			throw new IllegalArgumentException("body must use {{text}} and {{to}} or {{toDigits}}");
		}
		Iterator<Map.Entry<String, JsonNode>> fields = root.path("headers").fields();
		while (fields.hasNext()) {
			Map.Entry<String, JsonNode> header = fields.next();
			if (!HEADER_NAME.matcher(header.getKey()).matches() || !header.getValue().isTextual()) {
				throw new IllegalArgumentException("headers must be names with text values");
			}
			if (OWN_HEADERS.contains(header.getKey().toLowerCase(Locale.ROOT))) {
				throw new IllegalArgumentException("headers must not set " + header.getKey()
				        + "; for a key use authentication");
			}
			check(header.getValue().asText(), "headers", names("sender", "reference", "username", "secret"));
			headers.put(header.getKey(), header.getValue().asText());
		}
	}

	private void checkBody(JsonNode node, boolean nested) {
		if (node.isTextual()) {
			check(node.asText(), "body", NAMES);
		}
		for (JsonNode child : node) {
			if (!nested && child.isContainerNode()) {
				throw new IllegalArgumentException("body of a form must not be nested");
			}
			checkBody(child, nested);
		}
	}

	private void check(String value, String where, Set<String> allowed) {
		Matcher matcher = PLACEHOLDER.matcher(value);
		while (matcher.find()) {
			if (!allowed.contains(matcher.group(1))) {
				throw new IllegalArgumentException(where + " may use only the placeholders " + allowed);
			}
			used.add(matcher.group(1));
		}
	}

	private void readAuthentication(JsonNode node) {
		only(node, "authentication", "type", "header", "prefix", "tokenUrl", "scope");
		authentication = string(node, "type", "");
		if (!Arrays.asList("none", "basic", "bearer", "header", "oauth2").contains(authentication)) {
			throw new IllegalArgumentException("authentication.type must be none, basic, bearer, header or oauth2");
		}
		if ("header".equals(authentication)) {
			authenticationHeader = string(node, "header", "");
			if (!HEADER_NAME.matcher(authenticationHeader).matches()) {
				throw new IllegalArgumentException("authentication.header must be a header name");
			}
			authenticationPrefix = string(node, "prefix", "");
		}
		if ("oauth2".equals(authentication)) {
			tokenUrl = string(node, "tokenUrl", "");
			if (tokenUrl.isEmpty()) {
				throw new IllegalArgumentException("authentication.tokenUrl is missing");
			}
			scope = string(node, "scope", null);
		}
	}

	private void readResponse(JsonNode node) {
		only(node, "response", "successPath", "successValues", "idPath", "errorPath", "tryLaterStatuses", "statusOnly");
		successPath = pointer(node, "successPath");
		for (JsonNode value : node.path("successValues")) {
			successValues.add(value.asText());
		}
		if ((successPath == null) != successValues.isEmpty()) {
			throw new IllegalArgumentException("response.successPath and successValues go together");
		}
		idPath = pointer(node, "idPath");
		errorPath = pointer(node, "errorPath");
		if (successPath == null && idPath == null && !node.path("statusOnly").asBoolean(false)) {
			throw new IllegalArgumentException("response needs successPath or idPath, or statusOnly: true when the "
			        + "HTTP status alone means accepted");
		}
		for (JsonNode status : node.path("tryLaterStatuses")) {
			// A 2xx or a 5xx may have been sent: repeating it could send a message twice.
			if (status.asInt() < 400 || status.asInt() > 499) {
				throw new IllegalArgumentException("response.tryLaterStatuses may hold 4xx only");
			}
			tryLaterStatuses.add(status.asInt());
		}
	}

	private static String pointer(JsonNode node, String name) {
		String pointer = string(node, name, null);
		if (pointer != null) {
			try {
				JsonPointer.compile(pointer);
			}
			catch (IllegalArgumentException e) {
				throw new IllegalArgumentException("response." + name + " must be a JSON pointer such as /messages/0/id");
			}
		}
		return pointer;
	}

	private static String string(JsonNode node, String name, String defaultValue) {
		JsonNode value = node.path(name);
		if (value.isMissingNode()) {
			return defaultValue;
		}
		if (!value.isTextual()) {
			throw new IllegalArgumentException(name + " must be text");
		}
		return value.asText();
	}

	/** A misspelt name would be ignored without a word, so it is refused. */
	private static void only(JsonNode node, String where, String... allowed) {
		if (!node.isObject()) {
			throw new IllegalArgumentException(where + " must be an object");
		}
		Iterator<String> names = node.fieldNames();
		while (names.hasNext()) {
			if (!Arrays.asList(allowed).contains(names.next())) {
				throw new IllegalArgumentException(where + " may hold only " + Arrays.asList(allowed));
			}
		}
	}

	private static Set<String> names(String... names) {
		return Collections.unmodifiableSet(new LinkedHashSet<String>(Arrays.asList(names)));
	}

	String getMethod() {
		return method;
	}

	String path(Values values) {
		return values.fill(path, true);
	}

	String getContentType() {
		return json ? SmsHttp.JSON : SmsHttp.FORM;
	}

	String body(Values values) {
		if (json) {
			return fill(body, values).toString();
		}
		Map<String, String> form = new LinkedHashMap<String, String>();
		Iterator<Map.Entry<String, JsonNode>> fields = body.fields();
		while (fields.hasNext()) {
			Map.Entry<String, JsonNode> field = fields.next();
			form.put(field.getKey(), values.fill(field.getValue().asText(), false));
		}
		return SmsHttp.form(form);
	}

	private static JsonNode fill(JsonNode node, Values values) {
		if (node.isObject()) {
			ObjectNode filled = STRICT.createObjectNode();
			Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> field = fields.next();
				filled.set(field.getKey(), fill(field.getValue(), values));
			}
			return filled;
		}
		if (node.isArray()) {
			ArrayNode filled = STRICT.createArrayNode();
			for (JsonNode child : node) {
				filled.add(fill(child, values));
			}
			return filled;
		}
		return node.isTextual() ? STRICT.getNodeFactory().textNode(values.fill(node.asText(), false)) : node;
	}

	Map<String, String> headers(Values values, SmsCredentials credentials, String token) {
		Map<String, String> filled = new LinkedHashMap<String, String>();
		for (Map.Entry<String, String> header : headers.entrySet()) {
			filled.put(header.getKey(), values.fill(header.getValue(), false));
		}
		if ("basic".equals(authentication)) {
			filled.put("Authorization", credentials.basic());
		} else if ("bearer".equals(authentication)) {
			filled.put("Authorization", "Bearer " + credentials.getSecret());
		} else if ("header".equals(authentication)) {
			filled.put(authenticationHeader, authenticationPrefix + credentials.getSecret());
		} else if ("oauth2".equals(authentication)) {
			filled.put("Authorization", "Bearer " + token);
		}
		return filled;
	}

	boolean needsUsername() {
		return used.contains("username") || "basic".equals(authentication) || "oauth2".equals(authentication);
	}

	boolean needsSecret() {
		return used.contains("secret") || !"none".equals(authentication);
	}

	String getTokenUrl() {
		return tokenUrl;
	}

	String getScope() {
		return scope;
	}

	String getSuccessPath() {
		return successPath;
	}

	Set<String> getSuccessValues() {
		return successValues;
	}

	String getIdPath() {
		return idPath;
	}

	String getErrorPath() {
		return errorPath;
	}

	Set<Integer> getTryLaterStatuses() {
		return tryLaterStatuses;
	}
}
