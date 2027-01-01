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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.namespace.QName;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Removes encounter, observation, order, and diagnosis objects from visit and FHIR JSON. A keeper failure
 * drops that node. A document that cannot be safely parsed or filtered is emptied.
 */
public final class ClinicalJson {

	public interface Keeper {

		boolean keep(String kind, String uuid, String formUuid, String typeUuid);
	}

	/** The encounter type's view privilege, answered for every uuid in a payload at once. */
	public interface ViewRule {

		/** True or false for a uuid that names an encounter, observation, or diagnosis. Absent for any other. */
		Map<String, Boolean> viewable(Set<String> uuids);
	}

	/** Asks whether an encounter that is left out keeps its uuid and its visit. */
	static final String VISIT_ONLY = "visitOnly";

	/** Fields whose objects belong to an encounter. One without a uuid is decided from the record around it. */
	private static final Set<String> ENCOUNTER_RECORDS = new HashSet<>(Arrays.asList("encounters", "encounter", "obs",
	        "groupMembers", "diagnoses", "visitNotes"));

	/** Fields that lead from one encounter's records to something that can hold another encounter. */
	private static final Set<String> OTHER_ENCOUNTERS = new HashSet<>(Arrays.asList("visit", "order", "orders",
	        "encounters"));

	/** The names under which REST can render the encounters of a visit. */
	static final Set<String> ENCOUNTER_LISTS = new HashSet<>(Arrays.asList("encounters", "nonVoidedEncounters"));

	/** The names under which REST can render an encounter's observations, or those an observation leads to. */
	static final Set<String> OBSERVATIONS = new HashSet<>(Arrays.asList("obs", "allObs", "groupMembers", "obsGroup",
	        "relatedObservations", "previousVersion"));

	/** Observations that emrapi renders outside an encounter. */
	private static final Set<String> LOOSE_OBSERVATIONS = new HashSet<>(Arrays.asList("visitNotes", "dispositionObsGroup"));

	static final Set<String> ORDERS = new HashSet<>(Arrays.asList("order", "orders", "ordersWithoutOrderGroups",
	        "previousOrder"));

	private static final Pattern THROUGH_A_RECORD = Pattern.compile(
	    "(?i)(encounter|visit|obs|observation|diagnos|order|groupmember|previousversion)[a-z]*(\\.|\\[)");

	private static final Log log = LogFactory.getLog(ClinicalJson.class);

	/** An answer is one document. What follows it would not be decided, so it is an error. */
	private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

	private ClinicalJson() {
	}

	public static byte[] filter(byte[] body, Keeper keeper) {
		if (body == null || body.length == 0 || keeper == null) {
			return body;
		}
		try {
			JsonNode root = MAPPER.readTree(body);
			JsonNode filtered = walk(root, null, keeper);
			return MAPPER.writeValueAsBytes(filtered == null ? MAPPER.createObjectNode() : filtered);
		}
		catch (Exception e) {
			log.warn("Clinical JSON filter failed closed", e);
			return empty(body);
		}
	}

	public static String filter(String body, Keeper keeper) {
		return new String(filter(body == null ? null : body.getBytes(StandardCharsets.UTF_8), keeper),
		        StandardCharsets.UTF_8);
	}

	private static JsonNode walk(JsonNode node, String field, Keeper keeper) {
		if (node == null || node.isNull()) { return node; }
		if (node.isArray()) {
			ArrayNode copy = MAPPER.createArrayNode();
			for (JsonNode child : node) {
				JsonNode walked = walk(child, field, keeper);
				if (walked != null) { copy.add(walked); }
			}
			return copy;
		}
		if (!node.isObject()) { return node; }
		if (drop((ObjectNode) node, field, keeper)) { return visitOnly((ObjectNode) node, field, keeper); }
		ObjectNode copy = MAPPER.createObjectNode();
		node.fields().forEachRemaining(entry -> {
			if (path(entry.getKey())) { return; }
			JsonNode walked = walk(entry.getValue(), entry.getKey(), keeper);
			if (walked != null) { copy.set(entry.getKey(), walked); }
		});
		// A bundle entry is only its resource, so it goes with it.
		return "entry".equals(field) && node.path("resource").isObject() && !copy.has("resource") ? null : copy;
	}

	/** What a record nested in another resource is, by the name of its property. */
	enum Nested { ENCOUNTER, ENCOUNTER_LIST, OBSERVATION, ORDER, DIAGNOSIS, PREVIOUS_VERSION }

	/** Loads the decisions for every record of a payload together. */
	interface NestedRule {

		/** Of these uuids, the ones the caller may read. */
		Set<String> readable(Nested kind, Set<String> uuids);

		/** The date of an encounter that {@link #readable} left out, as text, or null. */
		default String date(String uuid) { return null; }
	}

	private static final Pattern NESTED_ENCOUNTER = Pattern.compile("encounter|\\w+Encounter|encounterAssigningTo\\w+|mostRecentVisitNote");
	private static final Pattern NESTED_ENCOUNTERS = Pattern.compile("encounters|\\w+Encounters");
	private static final Pattern NESTED_OBSERVATION = Pattern.compile("obs|\\w+Obs|obsGroup|\\w+ObsGroup|groupMembers|observations?|"
	        + "\\w+Observations?|visitNotes");
	private static final Pattern NESTED_ORDER = Pattern.compile("orders?|\\w+Orders?|ordersWithoutOrderGroups");
	private static final Pattern NESTED_DIAGNOSES = Pattern.compile("diagnoses|\\w+Diagnoses");
	private static final Pattern NESTED_PREVIOUS = Pattern.compile("previousVersions?");
	private static final QName SVG = new QName("http://www.w3.org/2000/svg", "svg");
	private static final Pattern MAY_NEST = Pattern.compile("encounter|obs|diagnos|order|groupMembers|visitNote|previousVersion",
	    Pattern.CASE_INSENSITIVE);

	/** What is left of an encounter of another module. Its display names the service, so the date takes its place. */
	private static final Set<String> ENCOUNTER_HEADER = new HashSet<>(Arrays.asList("uuid", "links", "resourceVersion",
	        "encounterDatetime", "patient", "voided"));
	/** The ward page shows who asked for a bed, and where. */
	private static final String BED_REQUEST = "dispositionEncounter";
	private static final Set<String> NAMED = new HashSet<>(Arrays.asList("uuid", "display"));
	/** The laboratory and the medicines page record an order in the visit of its encounter. */
	private static final Set<String> VISIT = new HashSet<>(Arrays.asList("uuid", "startDatetime", "stopDatetime", "patient"));
	/** What a role that does not read providers is told of one: who it is. */
	private static final Pattern PROVIDER = Pattern.compile("provider|orderer|dispenser");
	private static final Set<String> PERSON_NAMES = new HashSet<>(Arrays.asList("uuid", "display", "links", "resourceVersion"));
	private static final Set<String> PROVIDER_NAMES = new HashSet<>(Arrays.asList("uuid", "name", "display", "person", "links", "resourceVersion"));
	/** A form, such as the admission form in the settings of emrapi, names its encounter type as an encounter does. */
	private static final Pattern FORM = Pattern.compile("form|\\w+Form");

	/** Whether {@link #filterNested} has anything to decide. A body that is not text, such as a file, has not. */
	static boolean mayNest(byte[] body) {
		return structured(body) && (wide(body) || MAY_NEST.matcher(new String(body, StandardCharsets.UTF_8)).find());
	}

	/**
	 * Whether this is JSON, or anything that begins as XML does. What merely starts with the same byte is not. One whole
	 * JSON document is enough, whatever follows it.
	 */
	static boolean document(byte[] body) {
		int start = start(body);
		if (start == body.length) { return false; }
		if (body[start] == '<') {
			for (int next = start + 1; next < body.length; next++) {
				if (body[next] != 0) { return Character.isLetter(body[next]) || body[next] == '?' || body[next] == '!' || body[next] == '_'; }
			}
			return false;
		}
		if (body[start] != '{' && body[start] != '[') { return marked(body, start); }
		try (JsonParser parser = MAPPER.getFactory().createParser(body)) {
			if (parser.nextToken() == null) { return false; }
			parser.skipChildren();
			return parser.currentToken() == JsonToken.END_OBJECT || parser.currentToken() == JsonToken.END_ARRAY;
		}
		catch (IOException e) { return false; }
	}

	/** Whether this is certainly a drawing: one XML document that can be read to its end, with the root element of SVG. */
	static boolean drawing(byte[] body) {
		XMLInputFactory factory = XMLInputFactory.newInstance();
		factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
		factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
		factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true);
		try {
			XMLStreamReader reader = factory.createXMLStreamReader(new ByteArrayInputStream(body));
			try {
				while (reader.next() != XMLStreamConstants.START_ELEMENT) { }
				if (!SVG.equals(reader.getName())) { return false; }
				while (reader.hasNext()) { reader.next(); }
				return true;
			}
			finally { reader.close(); }
		}
		catch (XMLStreamException | RuntimeException e) { return false; }
	}

	/** Written with two or four bytes for a character, which Jackson reads and a search for a word does not. */
	static boolean wide(byte[] body) {
		for (int i = 0; i < Math.min(4, body.length); i++) { if (body[i] == 0) { return true; } }
		int start = start(body);
		return marked(body, start) && (body[start] & 0xff) >= 0xfe;
	}

	/** Where the blanks end. The length when there is nothing else. */
	private static int start(byte[] body) {
		int start = 0;
		while (start < body.length && blank(body[start])) { start++; }
		return start;
	}

	/** A byte order mark at this position, and not only its first byte. */
	private static boolean marked(byte[] body, int start) {
		int first = body.length > start ? body[start] & 0xff : 0;
		int second = body.length > start + 1 ? body[start + 1] & 0xff : 0;
		return (first == 0xfe && second == 0xff) || (first == 0xff && second == 0xfe)
		        || (first == 0xef && second == 0xbb && body.length > start + 2 && (body[start + 2] & 0xff) == 0xbf);
	}

	/** A space, or half of a wide character. */
	static boolean blank(byte b) { return b == ' ' || b == '\t' || b == '\r' || b == '\n' || b == 0; }

	/**
	 * Whether an answer that starts like this can be JSON or XML, or a compressed answer, which can be either. Null when
	 * these bytes do not tell yet.
	 */
	static Boolean startsText(byte[] start) {
		int first = start(start);
		if (first == start.length) { return null; }
		int value = start[first] & 0xff;
		if (value == '{' || value == '[' || value == '<' || value == 0x1f) { return true; }
		if (value != 0xef && value < 0xfe) { return false; }
		return start.length - first < 3 ? null : marked(start, first);
	}

	/**
	 * Decides each encounter, observation, order, and diagnosis that a resource renders inside its own records, which its
	 * service has decided. One without a uuid cannot be decided and is left out. An encounter in a list is left out
	 * when it may not be read, as in a visit.
	 *
	 * @param references whether the caller may see that an encounter took place, which Get Encounters allows
	 */
	static byte[] filterNested(byte[] body, NestedRule rule, boolean references) {
		try {
			JsonNode root = MAPPER.readTree(body);
			if (root == null) { return body; }
			NestedWalk walk = new NestedWalk(rule, references);
			walk.collect(root, null);
			for (Map.Entry<Nested, Set<String>> kind : walk.asked.entrySet()) {
				walk.readable.put(kind.getKey(), rule.readable(kind.getKey(), kind.getValue()));
			}
			JsonNode kept = walk.walk(root, null);
			if (!walk.changed) { return body; }
			return MAPPER.writeValueAsBytes(kept == null ? MAPPER.createObjectNode() : kept);
		}
		catch (Exception e) {
			log.warn("Nested record filter failed closed", e);
			return empty(body);
		}
	}

	private static final class NestedWalk {
		private final NestedRule rule;
		private final boolean references;
		private final Map<Nested, Set<String>> asked = new EnumMap<>(Nested.class);
		private final Map<Nested, Set<String>> readable = new EnumMap<>(Nested.class);
		private boolean changed;

		NestedWalk(NestedRule rule, boolean references) {
			this.rule = rule;
			this.references = references;
		}

		private static Nested kind(JsonNode node, String field) {
			if (field != null) {
				if (NESTED_ENCOUNTER.matcher(field).matches()) { return Nested.ENCOUNTER; }
				if (NESTED_ENCOUNTERS.matcher(field).matches()) { return Nested.ENCOUNTER_LIST; }
				if (NESTED_OBSERVATION.matcher(field).matches()) { return Nested.OBSERVATION; }
				if (NESTED_ORDER.matcher(field).matches()) { return Nested.ORDER; }
				if (NESTED_DIAGNOSES.matcher(field).matches()) { return Nested.DIAGNOSIS; }
				if (NESTED_PREVIOUS.matcher(field).matches()) { return Nested.PREVIOUS_VERSION; }
			}
			// An encounter under any other name. A form names its encounter type as well.
			return node.path("encounterType").isObject() && (field == null || !FORM.matcher(field).matches()) ? Nested.ENCOUNTER_LIST : null;
		}

		/** An encounter that shows no more than its header needs no decision from a caller who may see that it took place. */
		private boolean headerOnly(JsonNode node) {
			Iterator<String> names = node.fieldNames();
			while (names.hasNext()) { if (!ENCOUNTER_HEADER.contains(names.next())) { return false; } }
			return true;
		}

		void collect(JsonNode node, String field) {
			if (node.isArray()) {
				for (JsonNode child : node) { collect(child, field); }
				return;
			}
			if (!node.isObject()) { return; }
			Nested kind = kind(node, field);
			String uuid = text(node, "uuid");
			if (kind != null && uuid != null && !(kind == Nested.ENCOUNTER && references && headerOnly(node))) {
				Set<String> uuids = asked.get(stored(kind));
				if (uuids == null) { asked.put(stored(kind), uuids = new HashSet<>()); }
				uuids.add(uuid);
			}
			node.fields().forEachRemaining(entry -> collect(entry.getValue(), entry.getKey()));
		}

		private static Nested stored(Nested kind) { return kind == Nested.ENCOUNTER_LIST ? Nested.ENCOUNTER : kind; }

		private boolean reads(Nested kind, String uuid) {
			Set<String> uuids = readable.get(stored(kind));
			return uuid != null && uuids != null && uuids.contains(uuid);
		}

		JsonNode walk(JsonNode node, String field) {
			if (node.isArray()) {
				ArrayNode copy = MAPPER.createArrayNode();
				for (JsonNode child : node) {
					JsonNode walked = walk(child, field);
					if (walked != null) { copy.add(walked); }
				}
				return copy;
			}
			if (!node.isObject()) { return node; }
			Nested kind = kind(node, field);
			if (kind != null && !reads(kind, text(node, "uuid"))) {
				if (kind != Nested.ENCOUNTER || !references) {
					changed = true;
					return null;
				}
				return header((ObjectNode) node, field);
			}
			ObjectNode copy = MAPPER.createObjectNode();
			Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> entry = fields.next();
				if (path(entry.getKey())) {
					changed = true;
					continue;
				}
				JsonNode walked = walk(entry.getValue(), entry.getKey());
				if (walked != null) { copy.set(entry.getKey(), walked); }
			}
			return copy;
		}

		/** When the encounter took place, and what the pages need that name one. */
		private ObjectNode header(ObjectNode node, String field) {
			ObjectNode copy = MAPPER.createObjectNode();
			Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> entry = fields.next();
				String name = entry.getKey();
				JsonNode value = entry.getValue();
				if ("display".equals(name)) {
					String date = rule.date(text(node, "uuid"));
					if (date != null) { copy.put(name, date); }
				}
				else if (ENCOUNTER_HEADER.contains(name)) { copy.set(name, walk(value, name)); }
				else if ("visit".equals(name)) { copy.set(name, only(value, VISIT)); }
				else if (BED_REQUEST.equals(field) && "location".equals(name)) { copy.set(name, only(value, NAMED)); }
				else if (BED_REQUEST.equals(field) && "encounterProviders".equals(name)) {
					ArrayNode providers = copy.putArray(name);
					for (JsonNode provider : value) { providers.addObject().set("provider", only(provider.path("provider"), NAMED)); }
				}
			}
			changed |= !copy.equals(node);
			return copy;
		}

		private JsonNode only(JsonNode node, Set<String> names) {
			if (!node.isObject()) { return node.isValueNode() ? node : MAPPER.nullNode(); }
			ObjectNode copy = MAPPER.createObjectNode();
			node.fields().forEachRemaining(entry -> { if (names.contains(entry.getKey())) { copy.set(entry.getKey(), walk(entry.getValue(), entry.getKey())); } });
			return copy;
		}
	}

	private static JsonNode visitOnly(ObjectNode node, String field, Keeper keeper) {
		String uuid = text(node, "uuid");
		if (!"encounter".equals(field) || uuid == null || !keeper.keep(VISIT_ONLY, uuid, null, null)) { return null; }
		ObjectNode copy = MAPPER.createObjectNode();
		copy.put("uuid", uuid);
		JsonNode visit = walk(node.get("visit"), "visit", keeper);
		if (visit != null) { copy.set("visit", visit); }
		return copy;
	}

	/**
	 * Whether a property name is a path that leads through a record, such as {@code visit.encounters} or
	 * {@code encounters[0].form}. Records are named one level at a time, so such a property is left out.
	 */
	static boolean path(String name) { return THROUGH_A_RECORD.matcher(name).find(); }

	/**
	 * Leaves out each encounter, observation, or diagnosis whose encounter type names a view privilege the
	 * caller does not hold. The body is returned as it is when there is none.
	 *
	 * @param refusedTypes the encounter types the caller may not view
	 * @param decided true when a service has already decided the records at the top of the payload
	 * @param counted true when the total of a FHIR bundle already counts only what the caller may view
	 */
	public static byte[] filterViews(byte[] body, Set<String> refusedTypes, ViewRule rule, boolean decided, boolean counted) {
		if (body == null || body.length == 0) { return body; }
		try {
			JsonNode root = MAPPER.readTree(body);
			if (root == null) { return body; }
			Set<String> uuids = new HashSet<>();
			collect(root, uuids);
			ViewWalk walk = new ViewWalk(refusedTypes, counted, uuids.isEmpty() ? Collections.<String, Boolean> emptyMap()
			        : rule.viewable(uuids));
			JsonNode kept = walk.walk(root, null, decided);
			if (!walk.changed) { return body; }
			return MAPPER.writeValueAsBytes(kept == null ? MAPPER.createObjectNode() : kept);
		}
		catch (Exception e) {
			// A document such as a PDF is not a representation of records. Its own service call was decided.
			if (e instanceof JsonProcessingException && !structured(body)) { return body; }
			log.warn("Encounter view filter failed closed", e);
			return empty(body);
		}
	}

	private static boolean structured(byte[] body) {
		int start = start(body);
		return start < body.length && (body[start] == '{' || body[start] == '[' || body[start] == '<' || marked(body, start));
	}

	private static void collect(JsonNode node, Set<String> uuids) {
		if (node.isObject()) {
			for (String uuid : identities(node)) { uuids.add(uuid); }
			String reference = referenced(node);
			if (reference != null) { uuids.add(reference); }
		}
		for (JsonNode child : node) { collect(child, uuids); }
	}

	/** The uuids that say which record this object is. emrapi writes an encounter's as encounterUuid. */
	private static List<String> identities(JsonNode node) {
		List<String> found = new ArrayList<>();
		for (String field : new String[] { "uuid", "encounterUuid", node.has("resourceType") ? "id" : "uuid" }) {
			String uuid = text(node, field);
			if (uuid != null && !found.contains(uuid)) { found.add(uuid); }
		}
		return found;
	}

	/** The id in a FHIR reference such as {@code Encounter/uuid}. */
	private static String referenced(JsonNode node) {
		String reference = text(node, "reference");
		if (reference == null) { return null; }
		int history = reference.indexOf("/_history");
		String target = history < 0 ? reference : reference.substring(0, history);
		String id = target.substring(Math.max(target.lastIndexOf('/'), target.lastIndexOf(':')) + 1);
		return id.isEmpty() ? null : id;
	}

	private static final class ViewWalk {
		private final Set<String> refusedTypes;
		private final boolean counted;
		private final Map<String, Boolean> viewable;
		private boolean changed;

		ViewWalk(Set<String> refusedTypes, boolean counted, Map<String, Boolean> viewable) {
			this.refusedTypes = refusedTypes;
			this.counted = counted;
			this.viewable = viewable;
		}

		private boolean refused(String uuid) { return uuid != null && Boolean.FALSE.equals(viewable.get(uuid)); }

		/** {@code decided}: a record around this one is viewable, and this one belongs to the same encounter. */
		JsonNode walk(JsonNode node, String field, boolean decided) {
			if (node.isArray()) {
				ArrayNode copy = MAPPER.createArrayNode();
				for (JsonNode child : node) {
					JsonNode walked = walk(child, field, decided);
					if (walked != null) { copy.add(walked); }
				}
				return copy;
			}
			if (!node.isObject()) { return node; }
			boolean known = false;
			for (String uuid : identities(node)) {
				if (refused(uuid)) { return leaveOut(); }
				known |= viewable.containsKey(uuid);
			}
			if (refused(referenced(node))) { return leaveOut(); }
			// A report repeats its results, so it goes with the encounter it reports on.
			// FHIR R3 names that encounter as the context.
			if ("DiagnosticReport".equals(text(node, "resourceType"))) {
				if (refused(referenced(node.path("encounter"))) || refused(referenced(node.path("context")))) { return leaveOut(); }
				for (JsonNode result : node.path("result")) { if (refused(referenced(result))) { return leaveOut(); } }
			}
			if (!known && ENCOUNTER_RECORDS.contains(field) && text(node, "uuid") == null && !node.has("reference")) {
				String type = field.startsWith("encounter") ? text(node.get("encounterType"), "uuid") : null;
				if (type == null ? !decided || "encounters".equals(field) : refusedTypes.contains(type)) { return leaveOut(); }
				known = true;
			}
			ObjectNode copy = MAPPER.createObjectNode();
			Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
			while (fields.hasNext()) {
				Map.Entry<String, JsonNode> entry = fields.next();
				String name = entry.getKey();
				if (path(name)) {
					changed = true;
					continue;
				}
				JsonNode walked = walk(entry.getValue(), name, (decided || known) && !OTHER_ENCOUNTERS.contains(name));
				// A bundle entry is only its resource, so it goes with it.
				if (walked == null && "resource".equals(name) && "entry".equals(field)) { return null; }
				if (walked != null) { copy.set(name, walked); }
			}
			if (!counted && "Bundle".equals(text(node, "resourceType"))) { recount(node, copy); }
			return copy;
		}

		private JsonNode leaveOut() {
			changed = true;
			return null;
		}

		/** The total of a bundle counts what the bundle offers. */
		private void recount(JsonNode before, ObjectNode after) {
			if (!before.path("total").isNumber() || !before.has("entry")) { return; }
			int left = before.get("entry").size() - after.path("entry").size();
			if (left > 0) { after.put("total", Math.max(0, before.get("total").asInt() - left)); }
		}
	}

	private static boolean drop(ObjectNode node, String field, Keeper keeper) {
		String uuid = text(node, "uuid");
		String form = text(node.get("form"), "uuid");
		String type = text(node.get("encounterType"), "uuid");
		if (type == null) {
			type = text(node.get("orderType"), "uuid");
		}
		try {
			if (node.has("encounterType") || (node.has("form") && node.has("obs")) || ENCOUNTER_LISTS.contains(field)) {
				return !keeper.keep("encounter", uuid, form, type);
			}
			// Nested records are decided on their own. A custom representation can leave out uuid, so a
			// nested record without one cannot be decided and is dropped.
			if (OBSERVATIONS.contains(field)) {
				return uuid == null || !keeper.keep("obs", uuid, form, type);
			}
			if ("encounter".equals(field) && !node.has("reference")) {
				return !keeper.keep("encounterReference", uuid, null, null);
			}
			if (LOOSE_OBSERVATIONS.contains(field)) { return !keeper.keep("looseObs", uuid, null, null); }
			if (ORDERS.contains(field)) {
				return uuid == null || !keeper.keep("order", uuid, form, type);
			}
			if ("entry".equals(field) && node.has("resource")) {
				return false;
			}
			if (node.has("resourceType")) {
				String resource = text(node, "resourceType");
				if ("DiagnosticReport".equals(resource)) { return !keeper.keep(resource, text(node, "id"), null, null); }
				if ("Encounter".equals(resource) || "Observation".equals(resource) || "MedicationRequest".equals(resource)
				        || "MedicationDispense".equals(resource) || "ServiceRequest".equals(resource)
				        // The name of a ServiceRequest in FHIR R3.
				        || "ProcedureRequest".equals(resource)
				        || "Immunization".equals(resource) || "Condition".equals(resource)) {
					return !keeper.keep(resource, text(node, "id"), null, null);
				}
			}
		}
		catch (RuntimeException e) {
			return true;
		}
		return false;
	}

	static boolean looksClinical(byte[] body) {
		String text = new String(body, StandardCharsets.UTF_8);
		return text.contains("encounterType") || text.contains("\"MedicationRequest\"")
		        || text.contains("\"ServiceRequest\"") || text.contains("\"MedicationDispense\"")
		        || text.contains("\"Observation\"") || text.contains("\"Immunization\"") || text.contains("\"Encounter\"");
	}

	/** Of a provider, only the names. The body as it is when it holds no more than that. */
	static byte[] nameProviders(byte[] body) {
		try {
			JsonNode root = MAPPER.readTree(body);
			return root != null && nameProviders(root) ? MAPPER.writeValueAsBytes(root) : body;
		}
		catch (Exception e) {
			log.warn("The providers of a response could not be read", e);
			return empty(body);
		}
	}

	private static boolean nameProviders(JsonNode node) {
		boolean changed = false;
		for (Iterator<Map.Entry<String, JsonNode>> fields = node.fields(); fields.hasNext();) {
			Map.Entry<String, JsonNode> field = fields.next();
			if (field.getValue().isObject() && PROVIDER.matcher(field.getKey()).matches()) {
				ObjectNode provider = (ObjectNode) field.getValue();
				int before = provider.size();
				provider.retain(PROVIDER_NAMES);
				changed |= provider.size() != before;
				JsonNode person = provider.get("person");
				if (person != null && person.isObject()) {
					int all = person.size();
					((ObjectNode) person).retain(PERSON_NAMES);
					changed |= person.size() != all;
				}
			}
		}
		for (JsonNode child : node) { changed |= nameProviders(child); }
		return changed;
	}

	static byte[] empty(byte[] body) {
		String text = new String(body, StandardCharsets.UTF_8);
		String empty = text.contains("\"Bundle\"") ? "{\"resourceType\":\"Bundle\",\"entry\":[]}" : "{\"results\":[]}";
		return empty.getBytes(StandardCharsets.UTF_8);
	}

	private static String text(JsonNode node, String field) {
		if (node == null || !node.has(field) || node.get(field).isNull()) {
			return null;
		}
		String value = node.get(field).asText();
		return value == null || value.isEmpty() ? null : value;
	}
}
