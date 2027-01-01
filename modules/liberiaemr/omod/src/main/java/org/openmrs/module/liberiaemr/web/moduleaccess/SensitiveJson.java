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

import java.io.IOException;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.databind.node.TextNode;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Entry;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Kind;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;

/**
 * Puts a placeholder in REST and FHIR JSON where the rules name a value or a name as sensitive (ADR 0016).
 * It works on the bytes about to be sent, so nothing it does can reach the database.
 *
 * <p>A hidden record keeps only the fields named here, so a field that a later version adds is left out
 * rather than sent. What cannot be decided is hidden.
 */
final class SensitiveJson {
	/** What a person reads. */
	static final String TEXT = "Hidden: sensitive";
	/** What stands in for a uuid or a code. No record can have it. */
	static final String TOKEN = "hidden-sensitive-value";
	/** The label of a question that is hidden itself. */
	static final String LABEL = "Hidden";
	/** Marks a masked object for our own screens. */
	static final String FLAG = "sensitive";

	/** What the database says about the records a payload names. */
	interface Records {
		Map<String, Entry> find(Collection<String> uuids);

		/** Concept uuid and time of the patient's hidden observations of these concepts. */
		List<Object[]> hiddenTimes(String patient, Collection<String> concepts);
	}

	private static final ObjectMapper MAPPER = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS,
	        DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
	        .setNodeFactory(JsonNodeFactory.withExactBigDecimals(true));

	private static final Set<String> OBS_FIELDS = set("obs", "groupMembers", "obsGroup", "visitNotes", "previousVersions",
	    "observations");
	private static final Set<String> ENCOUNTER_FIELDS = set("encounter", "encounters");
	private static final Set<String> DIAGNOSIS_FIELDS = set("diagnoses", "conditions");
	/** A listed value here also shows in the display of the object that holds it. */
	private static final Set<String> SHOWN_IN_DISPLAY = set("value", "coded", "diagnosis", "condition", "valueCoded", "answer");
	/** Definitions and links. They say nothing about a patient. */
	private static final Set<String> DEFINITIONS = set("concept", "links", "auditInfo");

	private static final Set<String> KEPT_OBS = set("uuid", "conceptUuid", "person", "patient", "obsDatetime", "location",
	    "voided", "status", "formFieldNamespace", "formFieldPath", "links", "order", "resourceVersion", "encounterUuid",
	    "encounterDateTime", "observationDateTime");
	private static final Set<String> KEPT_DIAGNOSIS = set("uuid", "rank", "certainty", "voided", "patient", "encounter",
	    "formFieldNamespace", "formFieldPath", "links", "clinicalStatus", "verificationStatus", "onsetDate", "endDate",
	    "resourceVersion");
	private static final Set<String> KEPT_FHIR = set("resourceType", "id", "meta", "status", "category", "code", "subject",
	    "encounter", "context", "issued", "performer", "basedOn", "hasMember", "effectiveDateTime", "effectiveInstant",
	    "effectivePeriod", "clinicalStatus", "verificationStatus", "onsetDateTime", "recordedDate", "recorder");

	/** Where an object is. Nested records take their encounter's or group's decision. */
	private enum Scope { TOP, IN_ENCOUNTER, HIDDEN, HIDDEN_ENCOUNTER }

	private final SensitiveRules rules;
	private final Predicate<String> revealed;
	private final String treePatient;
	private final Kind listed;
	private Map<String, Entry> entries = Collections.emptyMap();
	private Map<String, Set<Long>> treeTimes = Collections.emptyMap();

	private SensitiveJson(SensitiveRules rules, Predicate<String> revealed, Kind listed, String treePatient) {
		this.rules = rules;
		this.listed = listed;
		this.revealed = revealed;
		this.treePatient = treePatient;
	}

	/**
	 * @param revealed whether the caller may see this patient's sensitive values now
	 * @param listed what the resource at this address holds, for a representation that leaves out the uuid
	 * @param treePatient the patient of an obstree request, whose response does not say
	 * @return {@code body} itself when it holds nothing to hide
	 * @throws IOException when the body is not JSON
	 */
	static byte[] mask(byte[] body, SensitiveRules rules, Records records, Predicate<String> revealed, Kind listed,
	        String treePatient) throws IOException {
		JsonNode root = MAPPER.readTree(body);
		if (root == null || !root.isContainerNode()) { return body; }
		SensitiveJson json = new SensitiveJson(rules, revealed, listed, treePatient);
		Set<String> uuids = new HashSet<>();
		Set<String> concepts = new HashSet<>();
		collect(root, uuids, concepts);
		json.entries = records.find(uuids);
		if (!concepts.isEmpty() && treePatient != null) {
			json.treeTimes = new HashMap<>();
			for (Object[] hidden : records.hiddenTimes(treePatient, concepts)) {
				json.treeTimes.computeIfAbsent(hidden[0].toString(), k -> new HashSet<>()).add(((Long) hidden[1]) / 1000);
			}
		}
		JsonNode masked = json.walk(root, null, null, Scope.TOP);
		return masked == root ? body : MAPPER.writeValueAsBytes(masked);
	}

	private static void collect(JsonNode node, Set<String> uuids, Set<String> concepts) {
		if (node.isObject()) {
			add(uuids, identity(node));
			add(uuids, referenced(node));
			if (isTree(node)) { add(concepts, text(node, "conceptUuid")); }
		}
		for (JsonNode child : node) {
			if (child.isContainerNode()) { collect(child, uuids, concepts); }
		}
	}

	private static void add(Set<String> to, String value) {
		if (value != null) { to.add(value); }
	}

	private static String identity(JsonNode node) {
		String uuid = text(node, node.has("resourceType") ? "id" : "uuid");
		return uuid == null ? text(node, "encounterUuid") : uuid;
	}

	/** Returns {@code node} itself when nothing in it is hidden. */
	private JsonNode walk(JsonNode node, String field, String patient, Scope scope) {
		if (node.isArray()) {
			ArrayNode copy = null;
			for (int i = 0; i < node.size(); i++) {
				JsonNode walked = walk(node.get(i), field, patient, scope);
				if (walked != node.get(i)) {
					if (copy == null) { copy = shallow((ArrayNode) node); }
					copy.set(i, walked);
				}
			}
			return copy == null ? node : copy;
		}
		if (!node.isObject()) { return node; }
		if (node.has("resourceType")) { return resource((ObjectNode) node, patient); }
		Entry entry = entries.get(identity(node));
		String whose = entry == null ? patient : entry.patient;
		if (shown(whose)) { return children((ObjectNode) node, whose, Scope.TOP); }
		if (isTree(node)) { return tree((ObjectNode) node); }
		Kind kind = entry == null ? guess(node, field) : entry.kind;
		if (kind == Kind.OBS) { return observation((ObjectNode) node, entry, whose, scope); }
		if (kind == Kind.ENCOUNTER) { return encounter((ObjectNode) node, entry, whose); }
		if (kind == Kind.VISIT) { return visit((ObjectNode) node, entry, whose); }
		if (kind == Kind.PROGRAM) { return enrolment((ObjectNode) node, entry, whose); }
		if (kind == Kind.CONDITION) { return diagnosis((ObjectNode) node, entry, whose, scope); }
		if (rules.names(SensitiveRules.ANSWERS, text(node, "uuid"))) { return standIn(node, TEXT); }
		if (rules.names(SensitiveRules.ENCOUNTER_TYPES, text(node, "uuid"))
		        || rules.names(SensitiveRules.VISIT_TYPES, text(node, "uuid"))
		        || rules.names(SensitiveRules.PROGRAMS, text(node, "uuid"))
		        || rules.names(SensitiveRules.FORMS, text(node, "uuid"))) {
			return standIn(node, TEXT);
		}
		return children((ObjectNode) node, whose, scope);
	}

	private Kind guess(JsonNode node, String field) {
		if (OBS_FIELDS.contains(field)) { return Kind.OBS; }
		if (ENCOUNTER_FIELDS.contains(field) || node.has("encounterType")) { return Kind.ENCOUNTER; }
		if (DIAGNOSIS_FIELDS.contains(field)) { return Kind.CONDITION; }
		if ("visit".equals(field) || "visits".equals(field) || node.has("visitType")) { return Kind.VISIT; }
		if (node.path("program").isObject() && node.has("dateEnrolled")) { return Kind.PROGRAM; }
		boolean top = field == null ? !node.has("results") && !node.has("error") : "results".equals(field);
		return top ? listed : null;
	}

	private boolean shown(String patient) { return patient != null && revealed.test(patient); }

	private JsonNode children(ObjectNode node, String patient, Scope scope) {
		ObjectNode copy = null;
		boolean display = false;
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			String name = child.getKey();
			if (DEFINITIONS.contains(name) || !child.getValue().isContainerNode()) { continue; }
			JsonNode walked = walk(child.getValue(), name, patient, scope);
			if (walked == child.getValue()) { continue; }
			if (copy == null) { copy = shallow(node); }
			copy.set(name, walked);
			display |= SHOWN_IN_DISPLAY.contains(name);
		}
		if (display && copy.path("display").isTextual()) { copy.put("display", TEXT); }
		return copy == null ? node : copy;
	}

	// --- REST -------------------------------------------------------------------------------------

	private JsonNode observation(ObjectNode node, Entry entry, String patient, Scope scope) {
		boolean inEncounter = scope == Scope.HIDDEN_ENCOUNTER || (entry != null && entry.inHiddenEncounter());
		boolean hidden = inEncounter || scope == Scope.HIDDEN
		        || (entry == null ? undecided(node, scope) : entry.hidden());
		if (!hidden) {
			JsonNode members = node.path("groupMembers");
			JsonNode walkedMembers = members.isContainerNode() ? walk(members, "groupMembers", patient, Scope.IN_ENCOUNTER) : members;
			JsonNode walked = children(node, patient, Scope.IN_ENCOUNTER);
			if (walkedMembers == members && (entry == null || !entry.holdsHidden())) { return walked; }
			if (!node.path("display").isTextual()) { return walked; }
			// The display of a group repeats the values of its members.
			ObjectNode copy = walked == node ? shallow(node) : (ObjectNode) walked;
			copy.put("display", display(node, false));
			return copy;
		}
		ObjectNode copy = MAPPER.createObjectNode();
		Scope inside = inEncounter ? Scope.HIDDEN_ENCOUNTER : Scope.HIDDEN;
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			String name = child.getKey();
			JsonNode value = child.getValue();
			if (inEncounter && ("order".equals(name) || "formFieldPath".equals(name))) { continue; }
			if ("conceptUuid".equals(name) && inEncounter) { copy.put(name, TOKEN); }
			else if (KEPT_OBS.contains(name)) { copy.set(name, value); }
			else if ("concept".equals(name)) { copy.set(name, inEncounter ? standIn(value, LABEL) : value); }
			else if ("display".equals(name)) { copy.put(name, display(node, inEncounter)); }
			else if ("groupMembers".equals(name)) { copy.set(name, walk(value, name, patient, inside)); }
			else if ("encounter".equals(name) || "obsGroup".equals(name)) { copy.set(name, walk(value, name, patient, Scope.TOP)); }
			// A group has no value of its own, and a missing comment is not a hidden one.
			else if ("value".equals(name) || "comment".equals(name)) { copy.set(name, value.isNull() ? value : standIn(value, TEXT)); }
		}
		copy.put(FLAG, "hidden");
		return copy;
	}

	/** An observation the database was not asked about, because its representation leaves out its uuid. */
	private boolean undecided(JsonNode node, Scope scope) {
		String question = text(node.path("concept"), "uuid");
		if (question == null) { question = text(node, "conceptUuid"); }
		// Its encounter is not known either, so nothing says that it may be shown.
		if (question == null || scope == Scope.TOP || rules.lists(SensitiveRules.QUESTIONS, question)) { return true; }
		JsonNode value = node.path("value");
		if (value.isObject()) {
			String answer = text(value, "uuid");
			return answer == null ? rules.hasAnswers() : rules.lists(SensitiveRules.ANSWERS, answer);
		}
		return value.isMissingNode() && node.has("display") && rules.hasAnswers();
	}

	/** Keeps the question, in the form "question: answer" that screens split at the first colon. */
	private static String display(JsonNode node, boolean hideQuestion) {
		String question = text(node.path("concept"), "display");
		String display = text(node, "display");
		boolean keep = !hideQuestion && question != null && display != null && display.startsWith(question + ":");
		return (keep ? question : LABEL) + ": " + TEXT;
	}

	private JsonNode encounter(ObjectNode node, Entry entry, String patient) {
		String type = text(node.path("encounterType"), "uuid");
		String form = text(node.path("form"), "uuid");
		boolean hidden = entry != null ? entry.kind == Kind.ENCOUNTER && entry.hidden()
		        : rules.lists(SensitiveRules.ENCOUNTER_TYPES, type) || rules.lists(SensitiveRules.FORMS, form)
		                || (type == null && (!rules.list(SensitiveRules.ENCOUNTER_TYPES).isEmpty()
		                        || !rules.list(SensitiveRules.FORMS).isEmpty()));
		if (!hidden) { return children(node, patient, Scope.IN_ENCOUNTER); }
		// The observations decide for themselves while the rules cannot be used, so their questions stay.
		Scope inside = rules.hidesEverything() ? Scope.HIDDEN : Scope.HIDDEN_ENCOUNTER;
		ObjectNode copy = shallow(node);
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			String name = child.getKey();
			JsonNode value = child.getValue();
			if (value.isNull()) { continue; }
			if ("display".equals(name)) { copy.put(name, TEXT); }
			else if ("encounterType".equals(name) || "form".equals(name)) { copy.set(name, standIn(value, TEXT)); }
			else if ("encounterTypeUuid".equals(name) || "formUuid".equals(name)) { copy.put(name, TOKEN); }
			else if (value.isContainerNode() && !DEFINITIONS.contains(name)) {
				boolean own = OBS_FIELDS.contains(name) || DIAGNOSIS_FIELDS.contains(name);
				copy.set(name, walk(value, name, patient, own ? inside : Scope.TOP));
			}
		}
		copy.put(FLAG, "hidden");
		return copy;
	}

	private JsonNode visit(ObjectNode node, Entry entry, String patient) {
		String type = text(node.path("visitType"), "uuid");
		boolean hidden = entry != null ? entry.kind == Kind.VISIT && entry.hidden() : rules.lists(SensitiveRules.VISIT_TYPES, type)
		        || (type == null && !rules.list(SensitiveRules.VISIT_TYPES).isEmpty());
		JsonNode walked = children(node, patient, Scope.TOP);
		if (!hidden || !(node.hasNonNull("display") || node.hasNonNull("visitType"))) { return walked; }
		ObjectNode copy = shallow((ObjectNode) walked);
		if (node.hasNonNull("display")) { copy.put("display", TEXT); }
		if (node.hasNonNull("visitType")) { copy.set("visitType", standIn(node.get("visitType"), TEXT)); }
		copy.put(FLAG, "hidden");
		return copy;
	}

	private JsonNode enrolment(ObjectNode node, Entry entry, String patient) {
		String program = text(node.path("program"), "uuid");
		boolean hidden = entry != null ? entry.kind == Kind.PROGRAM && entry.hidden() : rules.lists(SensitiveRules.PROGRAMS, program)
		        || (program == null && !rules.list(SensitiveRules.PROGRAMS).isEmpty());
		if (!hidden) { return children(node, patient, Scope.TOP); }
		ObjectNode copy = shallow(node);
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			String name = child.getKey();
			if (child.getValue().isNull()) { continue; }
			if ("display".equals(name)) { copy.put(name, TEXT); }
			else if ("program".equals(name) || "outcome".equals(name)) { copy.set(name, standIn(child.getValue(), TEXT)); }
			// The state names belong to the programme's workflow.
			else if ("states".equals(name) || "attributes".equals(name)) { copy.set(name, MAPPER.createArrayNode()); }
		}
		copy.put(FLAG, "hidden");
		return copy;
	}

	private JsonNode diagnosis(ObjectNode node, Entry entry, String patient, Scope scope) {
		boolean hidden = scope == Scope.HIDDEN || scope == Scope.HIDDEN_ENCOUNTER || (entry == null ? undecidedDiagnosis(node)
		        : entry.hidden());
		if (!hidden) { return children(node, patient, scope); }
		ObjectNode copy = MAPPER.createObjectNode();
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			String name = child.getKey();
			JsonNode value = child.getValue();
			if ("encounter".equals(name)) { copy.set(name, walk(value, name, patient, Scope.TOP)); }
			else if (KEPT_DIAGNOSIS.contains(name)) { copy.set(name, value); }
			else if ("display".equals(name)) { copy.put(name, TEXT); }
			else if (("diagnosis".equals(name) || "condition".equals(name)) && value.isObject()) {
				ObjectNode coded = MAPPER.createObjectNode();
				coded.set("coded", standIn(MAPPER.createObjectNode().put("uuid", "").put("display", ""), TEXT));
				copy.set(name, coded);
			}
		}
		copy.put(FLAG, "hidden");
		return copy;
	}

	private boolean undecidedDiagnosis(JsonNode node) {
		JsonNode what = node.path("diagnosis").isObject() ? node.get("diagnosis") : node.path("condition");
		String coded = text(what.path("coded"), "uuid");
		return coded == null ? rules.hasAnswers() : rules.lists(SensitiveRules.ANSWERS, coded);
	}

	/** An obstree leaf: a concept, and values that say only when they were recorded. */
	private static boolean isTree(JsonNode node) {
		if (!node.has("conceptUuid") || !node.path("obs").isArray()) { return false; }
		for (JsonNode obs : node.get("obs")) {
			if (obs.has("uuid")) { return false; }
		}
		return true;
	}

	private JsonNode tree(ObjectNode node) {
		if (shown(treePatient)) { return node; }
		String concept = text(node, "conceptUuid");
		boolean all = treePatient == null || concept == null || rules.lists(SensitiveRules.QUESTIONS, concept);
		Set<Long> times = treeTimes.containsKey(concept) ? treeTimes.get(concept) : Collections.<Long> emptySet();
		ArrayNode values = null;
		for (int i = 0; i < node.get("obs").size(); i++) {
			JsonNode obs = node.get("obs").get(i);
			if (!all && !hiddenAt(text(obs, "obsDatetime"), times)) { continue; }
			if (values == null) { values = shallow((ArrayNode) node.get("obs")); }
			ObjectNode copy = MAPPER.createObjectNode().put("value", TEXT);
			if (obs.has("obsDatetime")) { copy.set("obsDatetime", obs.get("obsDatetime")); }
			values.set(i, copy.put(FLAG, "hidden"));
		}
		if (values == null) { return node; }
		ObjectNode copy = shallow(node);
		copy.set("obs", values);
		return copy;
	}

	private static boolean hiddenAt(String when, Set<Long> times) {
		if (times.isEmpty()) { return false; }
		if (when == null) { return true; }
		try { return times.contains(new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ").parse(when).getTime() / 1000); }
		catch (ParseException e) { return true; }
	}

	/** The same shape with nothing of the original in it, for a screen that reads one of these fields. */
	private static JsonNode standIn(JsonNode original, String text) {
		if (!original.isObject()) { return TextNode.valueOf(text); }
		ObjectNode copy = MAPPER.createObjectNode();
		copy.put("uuid", TOKEN);
		copy.put("display", text);
		if (original.path("name").isObject()) {
			copy.set("name", MAPPER.createObjectNode().put("uuid", TOKEN).put("display", text).put("name", text));
		} else if (original.has("name")) {
			copy.put("name", text);
		}
		if (original.has("names")) { copy.set("names", MAPPER.createArrayNode()); }
		// Screens use these to decide who may edit, and a missing one means everybody.
		for (String privilege : new String[] { "viewPrivilege", "editPrivilege" }) {
			if (original.has(privilege)) { copy.set(privilege, original.get(privilege)); }
		}
		return copy.put(FLAG, "hidden");
	}

	// --- FHIR -------------------------------------------------------------------------------------

	private JsonNode resource(ObjectNode node, String patient) {
		String type = text(node, "resourceType");
		Entry entry = entries.get(text(node, "id"));
		String subject = entry != null ? entry.patient : reference(node.path("subject"));
		if (subject == null) { subject = "EpisodeOfCare".equals(type) ? reference(node.path("patient")) : patient; }
		if (shown(subject)) { return node; }
		if ("Observation".equals(type)) { return fhirObservation(node, entry, subject); }
		if ("Encounter".equals(type) || "EpisodeOfCare".equals(type)) {
			boolean hidden = entry == null ? node.has("type") && (rules.hidesEverything()
			        || lists(SensitiveRules.ENCOUNTER_TYPES, node.get("type")) || lists(SensitiveRules.VISIT_TYPES, node.get("type"))
			        || lists(SensitiveRules.PROGRAMS, node.get("type"))) : entry.hidden();
			ObjectNode walked = elements(node, subject);
			if (!hidden) { return walked; }
			ObjectNode copy = shallow(walked);
			if (node.has("type")) { copy.set("type", MAPPER.createArrayNode().add(concept(TEXT))); }
			copy.remove(Arrays.asList("extension", "contained", "reasonCode", "diagnosis"));
			return redacted(copy, node);
		}
		if ("Condition".equals(type) && (entry == null ? lists(SensitiveRules.ANSWERS, node.path("code"))
		        || (!node.has("code") && rules.hasAnswers()) : entry.hidden())) {
			ObjectNode copy = kept(node, subject);
			copy.set("code", concept(TEXT));
			return redacted(copy, node);
		}
		ObjectNode walked = elements(node, subject);
		return walked == node ? node : redacted(shallow(walked), node);
	}

	private JsonNode fhirObservation(ObjectNode node, Entry entry, String patient) {
		boolean inEncounter = entry != null && entry.inHiddenEncounter();
		boolean hidden = entry != null ? entry.hidden() : fhirUndecided(node);
		if (!hidden) {
			ObjectNode walked = elements(node, patient);
			if (entry == null || !entry.holdsHidden()) { return walked == node ? node : redacted(shallow(walked), node); }
			// fhir2 gives a group a value that repeats the values of its members.
			ObjectNode copy = shallow(walked);
			for (Map.Entry<String, JsonNode> child : fields(node)) {
				if (child.getKey().startsWith("value")) {
					copy.remove(child.getKey());
					copy.put("valueString", TEXT);
				}
			}
			return redacted(copy, node);
		}
		ObjectNode copy = kept(node, patient);
		if (inEncounter) {
			if (node.has("code")) { copy.set("code", concept(LABEL)); }
			copy.remove("basedOn");
		}
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			// valueString, not dataAbsentReason alone: screens show an observation with no value as blank.
			if (child.getKey().startsWith("value") || "component".equals(child.getKey())) { copy.put("valueString", TEXT); }
		}
		return redacted(copy, node);
	}

	/** A contained observation, or one this server does not store. */
	private boolean fhirUndecided(JsonNode node) {
		Entry encounter = entries.get(reference(node.path("encounter")));
		return encounter == null || encounter.hidden() || !node.has("code") || lists(SensitiveRules.QUESTIONS, node.get("code"))
		        || lists(SensitiveRules.ANSWERS, node.path("valueCodeableConcept"));
	}

	/** Elements of any resource: codes on the list of answers, and the display of a reference to a hidden record. */
	private ObjectNode elements(ObjectNode node, String patient) {
		ObjectNode copy = null;
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			JsonNode value = child.getValue();
			// The question of an observation is on its own list.
			if (!value.isContainerNode() || "code".equals(child.getKey()) && "Observation".equals(text(node, "resourceType"))) { continue; }
			JsonNode walked = element(value, patient);
			if (walked == value) { continue; }
			if (copy == null) { copy = shallow(node); }
			copy.set(child.getKey(), walked);
		}
		return copy == null ? node : copy;
	}

	private JsonNode element(JsonNode value, String patient) {
		if (value.isArray()) {
			ArrayNode copy = null;
			for (int i = 0; i < value.size(); i++) {
				JsonNode walked = element(value.get(i), patient);
				if (walked == value.get(i)) { continue; }
				if (copy == null) { copy = shallow((ArrayNode) value); }
				copy.set(i, walked);
			}
			return copy == null ? value : copy;
		}
		if (!value.isObject()) { return value; }
		if (value.has("resourceType")) { return resource((ObjectNode) value, patient); }
		if (value.path("coding").isArray() && !rules.hidesEverything() && lists(SensitiveRules.ANSWERS, value)) { return concept(TEXT); }
		if (value.has("reference") && value.has("display")) {
			Entry target = entries.get(referenced(value));
			if (target != null && (target.hidden() || target.holdsHidden()) && !shown(target.patient)) {
				return shallow((ObjectNode) value).put("display", TEXT);
			}
		}
		return elements((ObjectNode) value, patient);
	}

	private ObjectNode kept(ObjectNode node, String patient) {
		ObjectNode copy = MAPPER.createObjectNode();
		for (Map.Entry<String, JsonNode> child : fields(node)) {
			if (!KEPT_FHIR.contains(child.getKey())) { continue; }
			boolean members = "hasMember".equals(child.getKey());
			copy.set(child.getKey(), members ? element(child.getValue(), patient) : child.getValue());
		}
		return copy;
	}

	/** Labels the resource the way FHIR does, and drops the narrative, which repeats the values. */
	private static ObjectNode redacted(ObjectNode copy, JsonNode before) {
		if ("Bundle".equals(text(before, "resourceType"))) { return copy; }
		if (before.has("text")) {
			copy.set("text", MAPPER.createObjectNode().put("status", "empty")
			        .put("div", "<div xmlns=\"http://www.w3.org/1999/xhtml\">" + TEXT + "</div>"));
		}
		ObjectNode meta = before.path("meta").isObject() ? shallow((ObjectNode) before.get("meta")) : MAPPER.createObjectNode();
		ArrayNode security = meta.path("security").isArray() ? shallow((ArrayNode) meta.get("security")) : MAPPER.createArrayNode();
		security.add(MAPPER.createObjectNode().put("system", "http://terminology.hl7.org/CodeSystem/v3-ObservationValue")
		        .put("code", "REDACTED").put("display", "redacted"));
		meta.set("security", security);
		copy.set("meta", meta);
		return copy;
	}

	private static ObjectNode concept(String text) {
		ObjectNode concept = MAPPER.createObjectNode();
		concept.set("coding", MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("code", TOKEN).put("display", text)));
		return concept.put("text", text);
	}

	/** Whether a CodeableConcept, or one of a list of them, has a listed code. */
	private boolean lists(String list, JsonNode concept) {
		if (concept.isArray()) {
			for (JsonNode one : concept) {
				if (lists(list, one)) { return true; }
			}
			return false;
		}
		for (JsonNode coding : concept.path("coding")) {
			if (rules.lists(list, text(coding, "code"))) { return true; }
		}
		return false;
	}

	private static String reference(JsonNode node) { return node.isObject() ? referenced(node) : null; }

	/** The id in a FHIR reference such as {@code Encounter/uuid}. */
	private static String referenced(JsonNode node) {
		String reference = text(node, "reference");
		if (reference == null) { return null; }
		int history = reference.indexOf("/_history");
		String target = history < 0 ? reference : reference.substring(0, history);
		String id = target.substring(Math.max(target.lastIndexOf('/'), target.lastIndexOf(':')) + 1);
		return id.isEmpty() ? null : id;
	}

	// --- JSON -------------------------------------------------------------------------------------

	private static ObjectNode shallow(ObjectNode node) {
		ObjectNode copy = MAPPER.createObjectNode();
		copy.setAll(node);
		return copy;
	}

	private static ArrayNode shallow(ArrayNode node) {
		ArrayNode copy = MAPPER.createArrayNode();
		copy.addAll(node);
		return copy;
	}

	private static Iterable<Map.Entry<String, JsonNode>> fields(JsonNode node) {
		Iterator<Map.Entry<String, JsonNode>> fields = node.fields();
		return () -> fields;
	}

	private static String text(JsonNode node, String field) {
		JsonNode value = node.path(field);
		return value.isTextual() && !value.textValue().isEmpty() ? value.textValue() : null;
	}

	private static Set<String> set(String... values) { return new HashSet<>(Arrays.asList(values)); }
}
