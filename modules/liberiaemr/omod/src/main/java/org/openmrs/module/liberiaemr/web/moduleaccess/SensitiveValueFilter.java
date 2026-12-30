/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ReadListener;
import javax.servlet.ServletException;
import javax.servlet.ServletInputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Entry;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Kind;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;

/**
 * Hides sensitive values in REST and FHIR responses, and refuses a change that would lose one (ADR 0016).
 *
 * <p>It runs outside {@link ClinicalResponseFilter}, so the view privileges have already been applied and
 * this can only hide more. While the switch is off the request and the response go through untouched,
 * except that a change that carries the placeholder is refused: a page opened while the switch was on can
 * still send one.
 */
public class SensitiveValueFilter implements Filter {
	private static final Log log = LogFactory.getLog(SensitiveValueFilter.class);
	/** A resource of REST version 1, with what follows its name. */
	private static final Pattern REST = Pattern.compile("/ws/rest/v1/([^/]+)(/.*)?$");
	private static final Pattern FHIR = Pattern.compile("/(?:ws/fhir2|ms/fhir2(?:R3)?Servlet)(?:/.*)?$");
	private static final Pattern FHIR_RECORD = Pattern.compile("/(Observation|Encounter|Condition)/([^/]+)");
	/**
	 * Definitions, accounts, and settings, which hold no patient's values. Our own endpoints and the
	 * reports are here too: the trial does not cover them. Anything not named is covered.
	 */
	private static final Set<String> NOT_COVERED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("session",
	    "password", "user", "role", "privilege", "provider", "providerattributetype", "location", "locationtag",
	    "locationattributetype", "concept", "conceptclass", "conceptdatatype", "conceptsource", "conceptreferenceterm",
	    "conceptsearch", "conceptset", "conceptreferencerange", "drug", "form", "o3", "clobdata", "encountertype",
	    "encounterrole", "visittype", "visitattributetype", "program", "workflow", "ordertype", "orderset", "orderfrequency",
	    "orderentryconfig", "caresetting", "relationshiptype", "personattributetype", "patientidentifiertype",
	    "systemsetting", "systeminformation", "module", "moduleaction", "taskdefinition", "taskaction", "field", "fieldtype",
	    "addresshierarchy", "metadatamapping", "idgen", "liberiaemr", "reportingrest", "catalog", "loggedinusers")));
	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		HttpServletResponse answer = (HttpServletResponse) response;
		String path = covered(http);
		if (path == null) {
			chain.doFilter(request, response);
			return;
		}
		boolean opened = false;
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			filter(http, answer, chain, path);
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	private void filter(HttpServletRequest http, HttpServletResponse answer, FilterChain chain, String path)
	        throws IOException, ServletException {
		HttpServletRequest request = http;
		boolean change = !Arrays.asList("GET", "HEAD", "OPTIONS").contains(http.getMethod());
		byte[] sent = new byte[0];
		if (change && isJson(http.getContentType())) {
			sent = read(http.getInputStream());
			request = new Replay(http, sent);
			if (carriesPlaceholder(sent)) {
				refuse(answer, path, 400, "This record still holds a hidden value, so it was not saved. "
				        + "Show the sensitive values, open it again, and repeat the change.", false);
				return;
			}
		}
		SensitiveSettings settings = SensitiveSettings.read();
		if (!settings.enabled()) {
			chain.doFilter(request, answer);
			return;
		}
		if (change && touchesHidden(http, path, sent, settings.rules())) {
			refuse(answer, path, 403, "This record holds sensitive values that are hidden from you. "
			        + "Show them before you change it, so that none is lost.", false);
			return;
		}
		answer.setHeader("Cache-Control", "no-store");
		ClinicalResponseFilter.Buffer buffer = new ClinicalResponseFilter.Buffer(new NoValidator(answer));
		chain.doFilter(new Unconditional(request), buffer);
		byte[] body = buffer.bytes();
		if (body.length == 0 || answer.isCommitted()) { return; }
		boolean compressed = ClinicalResponseFilter.isGzip(body);
		byte[] plain = compressed ? ClinicalResponseFilter.gunzip(body) : body;
		byte[] masked;
		try { masked = mask(http, answer, path, plain, settings.rules(), compressed); }
		catch (Exception e) {
			// An empty list would look like "not recorded".
			log.error("Sensitive values could not be checked, so the response is not sent", e);
			refuse(answer, path, 503, "The sensitive values could not be checked, so this record is not shown.", compressed);
			return;
		}
		if (masked == null) { return; }
		ClinicalResponseFilter.write(answer, masked == plain ? body : compressed ? ClinicalResponseFilter.gzip(masked) : masked);
	}

	/** Null when the response was refused. */
	private byte[] mask(HttpServletRequest http, HttpServletResponse answer, String path, byte[] plain, SensitiveRules rules,
	        boolean compressed) throws IOException {
		if (first(plain) == '{' || first(plain) == '[') {
			Matcher rest = REST.matcher(path);
			String resource = rest.find() ? rest.group(1).toLowerCase(Locale.ROOT) : "";
			return SensitiveJson.mask(plain, rules, records(rules), patient -> SensitiveReveals.left(http, patient) > 0,
			    listed(resource), "obstree".equals(resource) ? http.getParameter("patient") : null);
		}
		// XML and the other FHIR formats are not read here, and our screens do not ask for them.
		if (FHIR.matcher(path).find() || first(plain) == '<') {
			refuse(answer, path, 406, "Only JSON is available while sensitive values are hidden.", compressed);
			return null;
		}
		// A file, such as the content of a complex observation, is hidden with its record.
		if (anyHidden(http, SensitiveRecords.find(Arrays.asList(path.split("/")), rules))) {
			refuse(answer, path, 403, SensitiveJson.TEXT, compressed);
			return null;
		}
		return plain;
	}

	private static SensitiveJson.Records records(SensitiveRules rules) {
		return new SensitiveJson.Records() {
			@Override
			public Map<String, Entry> find(Collection<String> uuids) { return SensitiveRecords.find(uuids, rules); }

			@Override
			public List<Object[]> hiddenTimes(String patient, Collection<String> concepts) {
				return SensitiveRecords.hiddenTimes(patient, concepts, rules);
			}
		};
	}

	private static Kind listed(String resource) {
		switch (resource) {
			case "obs": return Kind.OBS;
			case "encounter": return Kind.ENCOUNTER;
			case "visit": return Kind.VISIT;
			case "programenrollment": return Kind.PROGRAM;
			case "condition":
			case "patientdiagnoses":
			case "patientuniquediagnoses": return Kind.CONDITION;
			default: return null;
		}
	}

	/** The dispatched path when this filter covers it, or null. Both ways to write the path must agree to leave it out. */
	static String covered(HttpServletRequest http) {
		String path = ClinicalResponseFilter.resolved(http);
		String uri = http.getRequestURI();
		if (covers(path)) { return path; }
		return covers(uri) ? (path == null || path.isEmpty() ? uri : path) : null;
	}

	private static boolean covers(String path) {
		if (path == null) { return false; }
		if (FHIR.matcher(path).find()) { return !path.endsWith("/metadata"); }
		Matcher rest = REST.matcher(path);
		if (rest.find()) { return !NOT_COVERED.contains(rest.group(1).toLowerCase(Locale.ROOT)); }
		return path.contains("/ws/rest/") && !path.endsWith("/ws/rest/v1") && !path.endsWith("/ws/rest/v1/");
	}

	// --- changes ----------------------------------------------------------------------------------

	static boolean carriesPlaceholder(byte[] sent) {
		String text = new String(sent, StandardCharsets.UTF_8);
		if (text.contains(SensitiveJson.TOKEN) || text.contains(SensitiveJson.TEXT)) { return true; }
		if (!text.contains("\\u")) { return false; }
		// The same words written with escapes.
		try {
			String plain = MAPPER.writeValueAsString(MAPPER.readTree(sent));
			return plain.contains(SensitiveJson.TOKEN) || plain.contains(SensitiveJson.TEXT);
		}
		catch (IOException e) { return false; }
	}

	/**
	 * Whether a change is to a record whose hidden values this user has not been shown. A form that could
	 * not read an answer clears it or records a second one, so the whole record waits for a reveal.
	 */
	private boolean touchesHidden(HttpServletRequest http, String path, byte[] sent, SensitiveRules rules) {
		Set<String> encounters = new HashSet<>();
		Set<String> records = new HashSet<>();
		Matcher rest = REST.matcher(path);
		Matcher fhir = FHIR_RECORD.matcher(path);
		String[] parts = rest.find() ? (rest.group(2) == null ? "" : rest.group(2)).split("/") : new String[0];
		if (parts.length > 1 && listed(rest.group(1).toLowerCase(Locale.ROOT)) != null) {
			records.add(parts[1]);
			encounters.add(parts[1]);
			// Deleting a visit deletes its encounters. Ending or editing one does not.
			if ("visit".equalsIgnoreCase(rest.group(1)) && "DELETE".equals(http.getMethod())) {
				encounters.addAll(SensitiveRecords.encountersOf(Collections.singleton(parts[1])));
			}
			if ("visit".equalsIgnoreCase(rest.group(1)) && !"DELETE".equals(http.getMethod())) { records.clear(); }
		} else if (fhir.find()) {
			records.add(fhir.group(2));
			encounters.add(fhir.group(2));
		}
		if (sent.length > 0) {
			try { changed(MAPPER.readTree(sent), null, records, encounters); }
			catch (IOException e) {
				// Not JSON after all. The resource will refuse it.
				return false;
			}
		}
		return anyHidden(http, SensitiveRecords.find(records, rules)) || anyHidden(http, SensitiveRecords.contents(encounters, rules));
	}

	/** Existing observations and diagnoses that a body names in order to change them. */
	private static void changed(JsonNode node, String field, Set<String> records, Set<String> encounters) {
		if (node == null) { return; }
		if (node.isObject()) {
			if (Arrays.asList("obs", "groupMembers", "observations", "diagnoses").contains(field) && node.path("uuid").isTextual()) {
				records.add(node.get("uuid").textValue());
			}
			if (node.path("encounterUuid").isTextual()) { encounters.add(node.get("encounterUuid").textValue()); }
			node.fields().forEachRemaining(child -> changed(child.getValue(), child.getKey(), records, encounters));
			return;
		}
		for (JsonNode child : node) { changed(child, field, records, encounters); }
	}

	private static boolean anyHidden(HttpServletRequest http, Map<String, Entry> entries) {
		for (Entry entry : entries.values()) {
			if ((entry.hidden() || entry.holdsHidden()) && SensitiveReveals.left(http, entry.patient) <= 0) { return true; }
		}
		return false;
	}

	/**
	 * In the shape that the caller's screens read a server message from.
	 *
	 * @param compressed the response already says that it is compressed, and that cannot be taken back
	 */
	private static void refuse(HttpServletResponse answer, String path, int status, String message, boolean compressed)
	        throws IOException {
		ObjectNode body = MAPPER.createObjectNode();
		if (FHIR.matcher(path).find()) {
			body.put("resourceType", "OperationOutcome");
			body.putArray("issue").addObject().put("severity", "error").put("code", "business-rule").put("diagnostics", message);
		} else {
			body.putObject("error").put("message", message).put("code", "liberiaemr.sensitiveValues").put("detail", "");
		}
		answer.setStatus(status);
		answer.setContentType("application/json;charset=UTF-8");
		byte[] bytes = MAPPER.writeValueAsBytes(body);
		ClinicalResponseFilter.write(answer, compressed ? ClinicalResponseFilter.gzip(bytes) : bytes);
	}

	// --- requests and responses -------------------------------------------------------------------

	private static boolean isJson(String type) { return type != null && type.toLowerCase(Locale.ROOT).contains("json"); }

	private static int first(byte[] body) {
		int at = body.length > 2 && (body[0] & 0xff) == 0xef ? 3 : 0;
		while (at < body.length && Character.isWhitespace(body[at])) { at++; }
		return at < body.length ? body[at] : -1;
	}

	private static byte[] read(InputStream in) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		byte[] chunk = new byte[8192];
		for (int read = in.read(chunk); read >= 0; read = in.read(chunk)) { out.write(chunk, 0, read); }
		return out.toByteArray();
	}

	/** The request with the body it came with. */
	private static final class Replay extends HttpServletRequestWrapper {
		private final ServletInputStream stream;

		Replay(HttpServletRequest request, byte[] body) {
			super(request);
			ByteArrayInputStream in = new ByteArrayInputStream(body);
			stream = new ServletInputStream() {
				@Override
				public int read() { return in.read(); }

				@Override
				public int read(byte[] to, int from, int length) { return in.read(to, from, length); }

				@Override
				public boolean isFinished() { return in.available() == 0; }

				@Override
				public boolean isReady() { return true; }

				@Override
				public void setReadListener(ReadListener listener) { }
			};
		}

		@Override
		public ServletInputStream getInputStream() { return stream; }

		@Override
		public BufferedReader getReader() throws IOException {
			String encoding = getCharacterEncoding();
			return new BufferedReader(new InputStreamReader(getInputStream(), encoding == null ? "UTF-8" : encoding));
		}
	}

	/**
	 * Hides the browser's "has this changed" question. REST answers it inside this filter, about the real
	 * values, so "not changed" would leave the browser with the copy it kept from a reveal.
	 */
	private static final class Unconditional extends HttpServletRequestWrapper {
		Unconditional(HttpServletRequest request) { super(request); }

		private static boolean conditional(String name) {
			return "If-None-Match".equalsIgnoreCase(name) || "If-Modified-Since".equalsIgnoreCase(name);
		}

		@Override
		public String getHeader(String name) { return conditional(name) ? null : super.getHeader(name); }

		@Override
		public Enumeration<String> getHeaders(String name) {
			return conditional(name) ? Collections.<String> emptyEnumeration() : super.getHeaders(name);
		}

		@Override
		public long getDateHeader(String name) { return conditional(name) ? -1 : super.getDateHeader(name); }
	}

	/** Leaves out the validators, which describe the real values, and keeps the browser from storing the answer. */
	private static final class NoValidator extends HttpServletResponseWrapper {
		NoValidator(HttpServletResponse response) { super(response); }

		private static boolean dropped(String name) {
			return "ETag".equalsIgnoreCase(name) || "Last-Modified".equalsIgnoreCase(name) || "Cache-Control".equalsIgnoreCase(name);
		}

		@Override
		public void setHeader(String name, String value) {
			if (!dropped(name)) { super.setHeader(name, value); }
		}

		@Override
		public void addHeader(String name, String value) {
			if (!dropped(name)) { super.addHeader(name, value); }
		}

		@Override
		public void setDateHeader(String name, long value) {
			if (!dropped(name)) { super.setDateHeader(name, value); }
		}
	}
}
