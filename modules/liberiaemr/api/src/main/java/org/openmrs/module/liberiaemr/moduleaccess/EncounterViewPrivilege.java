/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.FlushMode;
import org.hibernate.Hibernate;
import org.hibernate.SessionFactory;
import org.hibernate.proxy.HibernateProxy;
import org.openmrs.Diagnosis;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Privilege;
import org.openmrs.User;
import org.openmrs.api.context.Context;

/**
 * Applies the encounter type's view privilege consistently: to the encounter, its observations and group
 * members, and its diagnoses. A type that names no view privilege is not affected, and neither is an
 * encounter with no type. Orders keep their own module.
 *
 * <p>Privileges are read with {@code Context.hasPrivilege}, so super users, daemon threads, and a proxy
 * for the named privilege are honoured. Types are read again for each call, so a metadata change applies
 * at once. A list costs at most one extra query for each {@value #BATCH} encounters.
 */
public final class EncounterViewPrivilege {
	private static final int BATCH = 500;

	/** The records a REST or FHIR payload can name, with the encounter type each belongs to. */
	private static final List<String> RECORD_TYPES = Collections.unmodifiableList(Arrays.asList(
	    "select e.uuid, t.view_privilege from encounter e "
	            + "left join encounter_type t on e.encounter_type = t.encounter_type_id where e.uuid in (:keys)",
	    "select o.uuid, t.view_privilege from obs o left join obs g on o.obs_group_id = g.obs_id "
	            + "left join encounter e on e.encounter_id = coalesce(o.encounter_id, g.encounter_id) "
	            + "left join encounter_type t on e.encounter_type = t.encounter_type_id where o.uuid in (:keys)",
	    "select d.uuid, t.view_privilege from encounter_diagnosis d join encounter e on d.encounter_id = e.encounter_id "
	            + "left join encounter_type t on e.encounter_type = t.encounter_type_id where d.uuid in (:keys)"));

	private EncounterViewPrivilege() { }

	/** The members of {@code records} whose encounter type names a view privilege the caller does not hold. */
	static Set<Object> refused(Collection<?> records) {
		if (!applies()) { return Collections.emptySet(); }
		Set<Object> refused = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
		Map<String, Boolean> held = new HashMap<>();
		Map<Integer, List<Object>> unloaded = new HashMap<>();
		for (Object record : records) {
			Encounter encounter = encounterOf(record);
			if (encounter == null) { continue; }
			if (Hibernate.isInitialized(encounter)) {
				EncounterType type = encounter.getEncounterType();
				Privilege view = type == null ? null : type.getViewPrivilege();
				if (view != null && !holds(view.getPrivilege(), held)) { refused.add(record); }
				continue;
			}
			// Loading each encounter here would cost a query for each observation in a list.
			Integer id = (Integer) ((HibernateProxy) encounter).getHibernateLazyInitializer().getIdentifier();
			if (!unloaded.containsKey(id)) { unloaded.put(id, new ArrayList<>()); }
			unloaded.get(id).add(record);
		}
		for (Object[] row : rows("select e.encounter_id, t.view_privilege from encounter e "
		        + "join encounter_type t on e.encounter_type = t.encounter_type_id "
		        + "where t.view_privilege is not null and e.encounter_id in (:keys)", unloaded.keySet())) {
			if (!holds(row[1].toString(), held)) { refused.addAll(unloaded.get(((Number) row[0]).intValue())); }
		}
		return refused;
	}

	static boolean refusesAny() { return !refusedTypes().isEmpty(); }

	/** Uuids of the encounter types whose view privilege the caller does not hold. Usually empty. */
	public static Set<String> refusedTypes() {
		if (!applies()) { return Collections.emptySet(); }
		Map<String, Boolean> held = new HashMap<>();
		Set<String> refused = new HashSet<>();
		for (Object[] row : rows("select uuid, view_privilege from encounter_type where view_privilege is not null", null)) {
			if (!holds(row[1].toString(), held)) { refused.add(row[0].toString()); }
		}
		return refused;
	}

	/**
	 * For each uuid that names an encounter, observation, or encounter diagnosis: whether the caller may view
	 * it under this rule. A uuid that names something else is absent.
	 */
	public static Map<String, Boolean> viewable(Collection<String> uuids) {
		Map<String, Boolean> held = new HashMap<>();
		Map<String, Boolean> viewable = new HashMap<>();
		for (String sql : RECORD_TYPES) {
			for (Object[] row : rows(sql, uuids)) {
				viewable.put(row[0].toString(), row[1] == null || holds(row[1].toString(), held));
			}
		}
		return viewable;
	}

	/** Every privilege check passes for a super user. Without a signed-in user only a proxy for the privilege does. */
	private static boolean applies() {
		if (!Context.isAuthenticated()) { return true; }
		User user = Context.getAuthenticatedUser();
		return user == null || !user.isSuperUser();
	}

	/** A group member stored without its own encounter belongs to its parent's. */
	private static Encounter encounterOf(Object record) {
		if (record instanceof Encounter) { return (Encounter) record; }
		if (record instanceof Diagnosis) { return ((Diagnosis) record).getEncounter(); }
		if (!(record instanceof Obs)) { return null; }
		Obs obs = (Obs) record;
		for (int depth = 0; obs.getEncounter() == null && obs.getObsGroup() != null && depth < 100; depth++) {
			obs = obs.getObsGroup();
		}
		return obs.getEncounter();
	}

	private static boolean holds(String privilege, Map<String, Boolean> held) {
		if (PatientMergeEncounters.running()) { return true; }
		Boolean known = held.get(privilege);
		if (known == null) {
			known = Context.hasPrivilege(privilege);
			held.put(privilege, known);
		}
		return known;
	}

	/** Reads flushed rows without flushing the caller's edits, as {@link PersistedOwnership} does. */
	@SuppressWarnings("unchecked")
	static List<Object[]> rows(String sql, Collection<?> keys) {
		SessionFactory factory = Context.getRegisteredComponents(SessionFactory.class).get(0);
		if (keys == null) {
			return factory.getCurrentSession().createSQLQuery(sql).setFlushMode(FlushMode.MANUAL).list();
		}
		List<Object[]> rows = new ArrayList<>();
		List<Object> all = new ArrayList<Object>(keys);
		for (int from = 0; from < all.size(); from += BATCH) {
			rows.addAll(factory.getCurrentSession().createSQLQuery(sql)
			        .setParameterList("keys", all.subList(from, Math.min(all.size(), from + BATCH)))
			        .setFlushMode(FlushMode.MANUAL).list());
		}
		return rows;
	}
}
