/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sensitive;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * What the content packages list as sensitive (ADR 0016). Each package has its own rules property, and
 * the lists are added together, so a site can add to the national list and cannot take from it.
 *
 * <p>Rules that cannot be used hide every value and name, and say why. They never hide nothing.
 */
public final class SensitiveRules {
	public static final String QUESTIONS = "questions";
	public static final String ANSWERS = "answers";
	public static final String ENCOUNTER_TYPES = "encounterTypes";
	public static final String VISIT_TYPES = "visitTypes";
	public static final String PROGRAMS = "programs";
	public static final String FORMS = "forms";
	public static final List<String> LISTS = Collections.unmodifiableList(Arrays.asList(QUESTIONS, ANSWERS,
	    ENCOUNTER_TYPES, VISIT_TYPES, PROGRAMS, FORMS));
	/** The layer every build has. Without it the list is incomplete, whatever a site adds. */
	public static final String NATIONAL = "national";

	/** A dashed UUID, or a CIEL concept UUID. The same shapes as {@code ContentUuids}. */
	private static final Pattern UUID = Pattern
	        .compile("[0-9A-F]{8}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{4}-[0-9A-F]{12}|(?=[0-9A]{36}$)[0-9]+A+");
	private static final ObjectMapper MAPPER = new ObjectMapper();

	private final Map<String, Set<String>> lists = new HashMap<>();
	private final String problem;

	private SensitiveRules(String problem) {
		this.problem = problem;
		for (String list : LISTS) { lists.put(list, new HashSet<String>()); }
	}

	/** Every value and name is sensitive, because the rules cannot be used. */
	public static SensitiveRules hideEverything(String problem) { return new SensitiveRules(problem); }

	/** @param layers each layer's name, such as {@code national}, and its rules as JSON */
	public static SensitiveRules parse(Map<String, String> layers) {
		String national = layers.get(NATIONAL);
		if (national == null || national.trim().isEmpty()) { return hideEverything("The national rules are missing"); }
		SensitiveRules rules = new SensitiveRules(null);
		for (Map.Entry<String, String> layer : layers.entrySet()) {
			String json = layer.getValue();
			// A site may ship an empty property. It adds nothing.
			if (json == null || json.trim().isEmpty()) { continue; }
			String wrong = rules.add(json);
			if (wrong != null) { return hideEverything("The rules of '" + layer.getKey() + "' cannot be used: " + wrong); }
		}
		for (Set<String> list : rules.lists.values()) {
			if (!list.isEmpty()) { return rules; }
		}
		return hideEverything("The rules list nothing");
	}

	private String add(String json) {
		JsonNode root;
		try { root = MAPPER.readTree(json); }
		catch (Exception e) { return "not valid JSON"; }
		if (root == null || !root.isObject()) { return "not a JSON object"; }
		Iterator<Map.Entry<String, JsonNode>> fields = root.fields();
		while (fields.hasNext()) {
			Map.Entry<String, JsonNode> field = fields.next();
			if ("comment".equals(field.getKey())) { continue; }
			// A misspelt or later kind of list would otherwise be a rule that hides nothing.
			if (!LISTS.contains(field.getKey())) { return "unknown list '" + field.getKey() + "'"; }
			if (!field.getValue().isArray()) { return "'" + field.getKey() + "' is not a list"; }
			for (JsonNode entry : field.getValue()) {
				String uuid = key(entry.asText());
				if (!UUID.matcher(uuid).matches()) {
					return "'" + field.getKey() + "' has an entry that is not a UUID or an unresolved variable";
				}
				lists.get(field.getKey()).add(uuid);
			}
		}
		return null;
	}

	/** Why everything is hidden, or null when the rules can be used. */
	public String problem() { return problem; }

	public boolean hidesEverything() { return problem != null; }

	/** Whether {@code uuid} is on the list. Always true while the rules cannot be used. */
	public boolean lists(String list, String uuid) {
		return hidesEverything() || (uuid != null && lists.get(list).contains(key(uuid)));
	}

	/** As {@link #lists}, but false for every uuid while the rules cannot be used. */
	public boolean names(String list, String uuid) { return !hidesEverything() && lists(list, uuid); }

	public boolean hasAnswers() { return hidesEverything() || !lists.get(ANSWERS).isEmpty(); }

	/** The listed uuids, in upper case. */
	public Set<String> list(String list) { return Collections.unmodifiableSet(lists.get(list)); }

	private static String key(String uuid) { return uuid.trim().toUpperCase(Locale.ROOT); }
}
