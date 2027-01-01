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
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;

/**
 * The records that a REST resource renders inside another one, decided as the same record read on its own. A list can
 * hold hundreds of them, so they are loaded together and not one by one.
 */
public final class NestedRecords {
	private static final int AT_ONCE = 500;
	private final ModuleAccessGuard guard;
	private final Set<String> privileges = ModulePrivileges.current();
	private final Map<String, String> dates = new HashMap<>();

	public NestedRecords(ModuleAccessGuard guard) { this.guard = guard; }

	/** Which of these encounters the caller may read. The same for the other kinds. A uuid that names nothing is absent. */
	public Set<String> encounters(Collection<String> uuids) {
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS);
		Set<String> kept = new HashSet<>();
		for (Object found : load("from org.openmrs.Encounter r left join fetch r.form where r.uuid in (:uuids)", uuids)) {
			Encounter encounter = (Encounter) found;
			if (guard.keepEncounter(encounter, privileges, had)) { kept.add(encounter.getUuid()); }
			else if (encounter.getEncounterDatetime() != null) {
				dates.put(encounter.getUuid(), Context.getDateFormat().format(encounter.getEncounterDatetime()));
			}
		}
		return kept;
	}

	/** The date of an encounter that was asked for and may not be read, or null. */
	public String date(String uuid) { return uuid == null ? null : dates.get(uuid); }

	public Set<String> observations(Collection<String> uuids) {
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_OBS);
		Set<String> kept = new HashSet<>();
		// Only what the decision needs. The whole observation would bring its reference range with a query of its own.
		for (Object found : load("select r.uuid, e, o, g from org.openmrs.Obs r left join r.encounter e left join r.order o "
		        + "left join r.obsGroup g where r.uuid in (:uuids)", uuids)) {
			Object[] row = (Object[]) found;
			Obs obs = new Obs();
			obs.setEncounter((Encounter) row[1]);
			obs.setOrder((Order) row[2]);
			obs.setObsGroup((Obs) row[3]);
			if (guard.keepObservation(obs, privileges, had)) { kept.add((String) row[0]); }
		}
		return kept;
	}

	public Set<String> orders(Collection<String> uuids) {
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_ORDERS);
		Set<String> kept = new HashSet<>();
		for (Object found : load("from org.openmrs.Order r where r.uuid in (:uuids)", uuids)) {
			if (guard.keepOrder((Order) found, privileges, had)) { kept.add(((Order) found).getUuid()); }
		}
		return kept;
	}

	public Set<String> diagnoses(Collection<String> uuids) {
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES);
		Set<String> kept = new HashSet<>();
		// As in keepDiagnosis: read with its encounter, and left out without one.
		for (Object found : load("select r.uuid, e from org.openmrs.Diagnosis r join r.encounter e where r.uuid in (:uuids)", uuids)) {
			Object[] row = (Object[]) found;
			if (guard.keepEncounter((Encounter) row[1], privileges, had)) { kept.add((String) row[0]); }
		}
		return kept;
	}

	/** An observation and a condition both name what they replaced. A condition is not a record of a module. */
	public Set<String> previousVersions(Collection<String> uuids) {
		Set<String> kept = observations(uuids);
		kept.addAll((List<String>) load("select r.uuid from org.openmrs.Condition r where r.uuid in (:uuids)", uuids));
		return kept;
	}

	@SuppressWarnings({ "unchecked", "rawtypes" })
	private static List load(String query, Collection<String> uuids) {
		if (uuids.isEmpty()) { return Collections.emptyList(); }
		Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
		List<String> wanted = new ArrayList<>(uuids);
		List found = new ArrayList<>();
		for (int start = 0; start < wanted.size(); start += AT_ONCE) {
			found.addAll(session.createQuery(query)
			        .setParameterList("uuids", wanted.subList(start, Math.min(start + AT_ONCE, wanted.size())))
			        .setFlushMode(FlushMode.MANUAL).list());
		}
		return found;
	}
}
