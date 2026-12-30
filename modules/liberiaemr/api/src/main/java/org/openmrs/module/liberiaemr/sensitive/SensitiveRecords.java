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

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.api.context.Context;

/**
 * Says which stored records the rules cover, and whose they are, for the uuids a payload names. The
 * database decides, not the payload, because a representation can leave out the question or the answer.
 * It reads plain rows. No entity is loaded or changed.
 */
public final class SensitiveRecords {
	public enum Kind { OBS, ENCOUNTER, VISIT, PROGRAM, CONDITION }

	/** One stored record. */
	public static final class Entry {
		public final Kind kind;
		public final String patient;
		/** The value, or for an encounter, visit, or enrolment the name, is sensitive. */
		private boolean hidden;
		/** The record belongs to an encounter whose type or form is listed, so its question is hidden as well. */
		private boolean inHiddenEncounter;
		/** A group whose members are not all visible. Its display repeats their values. */
		private boolean holdsHidden;

		private Entry(Kind kind, String patient) {
			this.kind = kind;
			this.patient = patient;
		}

		public boolean hidden() { return hidden; }

		public boolean inHiddenEncounter() { return inHiddenEncounter; }

		public boolean holdsHidden() { return holdsHidden; }
	}

	private static final int BATCH = 500;
	/** More levels of groups than any form has. */
	private static final int DEPTH = 10;

	private static final String OBS = "select o.uuid, p.uuid as patient, c.uuid as question, a.uuid as answer, t.uuid as type, "
	        + "f.uuid as form, g.uuid as parent from obs o join person p on p.person_id = o.person_id "
	        + "join concept c on c.concept_id = o.concept_id left join concept a on a.concept_id = o.value_coded "
	        + "left join obs g on g.obs_id = o.obs_group_id "
	        + "left join encounter e on e.encounter_id = coalesce(o.encounter_id, g.encounter_id) "
	        + "left join encounter_type t on t.encounter_type_id = e.encounter_type "
	        + "left join form f on f.form_id = e.form_id where ";
	private static final String ENCOUNTER = "select e.uuid, p.uuid as patient, t.uuid as type, f.uuid as form "
	        + "from encounter e join person p on p.person_id = e.patient_id "
	        + "left join encounter_type t on t.encounter_type_id = e.encounter_type "
	        + "left join form f on f.form_id = e.form_id where e.uuid in (:keys)";
	private static final String VISIT = "select v.uuid, p.uuid as patient, t.uuid as type from visit v "
	        + "join person p on p.person_id = v.patient_id left join visit_type t on t.visit_type_id = v.visit_type_id "
	        + "where v.uuid in (:keys)";
	private static final String PROGRAM = "select r.uuid, p.uuid as patient, g.uuid as program from patient_program r "
	        + "join person p on p.person_id = r.patient_id left join program g on g.program_id = r.program_id "
	        + "where r.uuid in (:keys)";
	private static final String DIAGNOSIS = "select d.uuid, p.uuid as patient, c.uuid as coded, t.uuid as type, "
	        + "f.uuid as form from encounter_diagnosis d join person p on p.person_id = d.patient_id "
	        + "left join concept c on c.concept_id = d.diagnosis_coded "
	        + "left join encounter e on e.encounter_id = d.encounter_id "
	        + "left join encounter_type t on t.encounter_type_id = e.encounter_type "
	        + "left join form f on f.form_id = e.form_id where ";
	private static final String CONDITION = "select d.uuid, p.uuid as patient, c.uuid as coded from conditions d "
	        + "join person p on p.person_id = d.patient_id left join concept c on c.concept_id = d.condition_coded "
	        + "where d.uuid in (:keys)";

	private SensitiveRecords() { }

	/** The records among {@code uuids}. A uuid that names something else is absent. */
	public static Map<String, Entry> find(Collection<String> uuids, SensitiveRules rules) {
		Map<String, Entry> found = new HashMap<>();
		if (uuids.isEmpty()) { return found; }
		observations(rows(OBS + "o.uuid in (:keys)", uuids), rules, found);
		for (Object[] row : rows(ENCOUNTER, uuids)) {
			Entry entry = new Entry(Kind.ENCOUNTER, text(row[1]));
			entry.hidden = listed(rules, text(row[2]), text(row[3]));
			found.put(text(row[0]), entry);
		}
		for (Object[] row : rows(VISIT, uuids)) {
			Entry entry = new Entry(Kind.VISIT, text(row[1]));
			entry.hidden = rules.lists(SensitiveRules.VISIT_TYPES, text(row[2]));
			found.put(text(row[0]), entry);
		}
		for (Object[] row : rows(PROGRAM, uuids)) {
			Entry entry = new Entry(Kind.PROGRAM, text(row[1]));
			entry.hidden = rules.lists(SensitiveRules.PROGRAMS, text(row[2]));
			found.put(text(row[0]), entry);
		}
		diagnoses(rows(DIAGNOSIS + "d.uuid in (:keys)", uuids), rules, found);
		for (Object[] row : rows(CONDITION, uuids)) {
			Entry entry = new Entry(Kind.CONDITION, text(row[1]));
			entry.hidden = rules.lists(SensitiveRules.ANSWERS, text(row[2]));
			found.put(text(row[0]), entry);
		}
		return found;
	}

	/** The observations and diagnoses of these encounters, for a decision about a change to one of them. */
	public static Map<String, Entry> contents(Collection<String> encounters, SensitiveRules rules) {
		Map<String, Entry> found = new HashMap<>();
		if (encounters.isEmpty()) { return found; }
		observations(rows(OBS + "o.voided = false and e.uuid in (:keys)", encounters), rules, found);
		diagnoses(rows(DIAGNOSIS + "d.voided = false and e.uuid in (:keys)", encounters), rules, found);
		return found;
	}

	/** The encounters of these visits. */
	public static Set<String> encountersOf(Collection<String> visits) {
		Set<String> found = new HashSet<>();
		if (visits.isEmpty()) { return found; }
		for (Object[] row : rows("select e.uuid, v.uuid as visit from encounter e join visit v on v.visit_id = e.visit_id "
		        + "where e.voided = false and v.uuid in (:keys)", visits)) {
			found.add(text(row[0]));
		}
		return found;
	}

	/**
	 * The concept and time of each hidden observation of a patient. The obstree resource gives a value with
	 * its concept and time only.
	 */
	public static List<Object[]> hiddenTimes(String patient, Collection<String> concepts, SensitiveRules rules) {
		List<Object[]> hidden = new ArrayList<>();
		if (concepts.isEmpty()) { return hidden; }
		Map<String, Object[]> times = new HashMap<>();
		for (Object[] row : rows("select o.uuid, c.uuid as question, o.obs_datetime from obs o "
		        + "join person p on p.person_id = o.person_id join concept c on c.concept_id = o.concept_id "
		        + "where o.voided = false and p.uuid = :patient and c.uuid in (:keys)", concepts, patient)) {
			times.put(text(row[0]), new Object[] { text(row[1]), ((Date) row[2]).getTime() });
		}
		Map<String, Entry> found = new HashMap<>();
		if (!times.isEmpty()) { observations(rows(OBS + "o.uuid in (:keys)", times.keySet()), rules, found); }
		for (Map.Entry<String, Object[]> time : times.entrySet()) {
			Entry entry = found.get(time.getKey());
			if (entry == null || entry.hidden || entry.holdsHidden) { hidden.add(time.getValue()); }
		}
		return hidden;
	}

	/** Uuids on the rules that this server has no such record for. A warning: they protect nothing. */
	public static List<String> unknown(SensitiveRules rules) {
		String[][] tables = { { SensitiveRules.QUESTIONS, "concept" }, { SensitiveRules.ANSWERS, "concept" },
		        { SensitiveRules.ENCOUNTER_TYPES, "encounter_type" }, { SensitiveRules.VISIT_TYPES, "visit_type" },
		        { SensitiveRules.PROGRAMS, "program" }, { SensitiveRules.FORMS, "form" } };
		List<String> unknown = new ArrayList<>();
		for (String[] table : tables) {
			Set<String> left = new HashSet<>(rules.list(table[0]));
			if (left.isEmpty()) { continue; }
			for (Object[] row : rows("select uuid, uuid as same from " + table[1] + " where upper(uuid) in (:keys)", left)) {
				left.remove(text(row[0]).toUpperCase(java.util.Locale.ROOT));
			}
			for (String uuid : left) { unknown.add(table[0] + " " + uuid); }
		}
		Collections.sort(unknown);
		return unknown;
	}

	/** A group is sensitive with all its members, however deep. A member's rule also covers the group's display. */
	private static void observations(List<Object[]> rows, SensitiveRules rules, Map<String, Entry> found) {
		Map<String, String> parents = new HashMap<>();
		Map<String, Entry> all = new HashMap<>();
		Set<String> above = add(rows, rules, all, parents);
		List<String> asked = new ArrayList<>(all.keySet());
		for (int depth = 0; !above.isEmpty(); depth++) {
			if (depth == DEPTH) { throw new IllegalStateException("Observation groups are nested too deeply"); }
			above = add(rows(OBS + "o.uuid in (:keys)", above), rules, all, parents);
		}
		Map<String, Set<String>> groups = new HashMap<>();
		for (String uuid : asked) {
			Entry entry = all.get(uuid);
			String parent = parents.get(uuid);
			for (int depth = 0; parent != null && depth <= DEPTH; depth++, parent = parents.get(parent)) {
				Entry group = all.get(parent);
				if (group == null) { break; }
				entry.hidden |= group.hidden;
				entry.inHiddenEncounter |= group.inHiddenEncounter;
			}
			found.put(uuid, entry);
			groups.put(uuid, new HashSet<>(Collections.singleton(uuid)));
		}
		// Each member below, with the asked-for groups it is part of.
		for (int depth = 0; !groups.isEmpty(); depth++) {
			if (depth == DEPTH) { throw new IllegalStateException("Observation groups are nested too deeply"); }
			Map<String, Set<String>> below = new HashMap<>();
			for (Object[] row : rows(OBS + "o.voided = false and g.uuid in (:keys)", groups.keySet())) {
				Set<String> tops = groups.get(text(row[6]));
				if (tops == null) { continue; }
				if (observation(row, rules).hidden) {
					for (String top : tops) { found.get(top).holdsHidden = true; }
				}
				if (!below.containsKey(text(row[0]))) { below.put(text(row[0]), new HashSet<String>()); }
				below.get(text(row[0])).addAll(tops);
			}
			groups = below;
		}
	}

	private static Set<String> add(List<Object[]> rows, SensitiveRules rules, Map<String, Entry> all, Map<String, String> parents) {
		Set<String> above = new HashSet<>();
		for (Object[] row : rows) {
			all.put(text(row[0]), observation(row, rules));
			if (row[6] != null) {
				parents.put(text(row[0]), text(row[6]));
				above.add(text(row[6]));
			}
		}
		above.removeAll(all.keySet());
		return above;
	}

	private static Entry observation(Object[] row, SensitiveRules rules) {
		Entry entry = new Entry(Kind.OBS, text(row[1]));
		// With rules that cannot be used, every value is hidden but its question is still shown.
		entry.inHiddenEncounter = !rules.hidesEverything() && listed(rules, text(row[4]), text(row[5]));
		entry.hidden = entry.inHiddenEncounter || rules.lists(SensitiveRules.QUESTIONS, text(row[2]))
		        || rules.lists(SensitiveRules.ANSWERS, text(row[3]));
		return entry;
	}

	private static void diagnoses(List<Object[]> rows, SensitiveRules rules, Map<String, Entry> found) {
		for (Object[] row : rows) {
			Entry entry = new Entry(Kind.CONDITION, text(row[1]));
			entry.inHiddenEncounter = listed(rules, text(row[3]), text(row[4]));
			entry.hidden = entry.inHiddenEncounter || rules.lists(SensitiveRules.ANSWERS, text(row[2]));
			found.put(text(row[0]), entry);
		}
	}

	private static boolean listed(SensitiveRules rules, String encounterType, String form) {
		return rules.lists(SensitiveRules.ENCOUNTER_TYPES, encounterType) || rules.lists(SensitiveRules.FORMS, form);
	}

	private static String text(Object value) { return value == null ? null : value.toString(); }

	private static List<Object[]> rows(String sql, Collection<String> keys) { return rows(sql, keys, null); }

	/** Reads without flushing the caller's edits, as {@code EncounterViewPrivilege} does. */
	@SuppressWarnings("unchecked")
	private static List<Object[]> rows(String sql, Collection<String> keys, String patient) {
		SessionFactory factory = Context.getRegisteredComponents(SessionFactory.class).get(0);
		List<Object[]> rows = new ArrayList<>();
		List<String> all = new ArrayList<>(keys);
		for (int from = 0; from < all.size(); from += BATCH) {
			org.hibernate.query.NativeQuery<Object[]> query = factory.getCurrentSession().createNativeQuery(sql);
			query.setParameterList("keys", all.subList(from, Math.min(all.size(), from + BATCH)));
			if (patient != null) { query.setParameter("patient", patient); }
			query.setHibernateFlushMode(FlushMode.MANUAL);
			rows.addAll(query.getResultList());
		}
		return rows;
	}
}
