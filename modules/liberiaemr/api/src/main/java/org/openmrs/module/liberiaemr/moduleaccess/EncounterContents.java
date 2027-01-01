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

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.Diagnosis;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.OpenmrsObject;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.api.context.Daemon;

/**
 * A save keeps every record with the encounter in which it is stored (LE-708): the answers, with their groups and earlier
 * versions, and the diagnoses, conditions, allergies, orders, and providers. A new encounter has new records only. A stored
 * encounter keeps its client; a merge of two clients moves it. This holds for every user except a super user.
 */
final class EncounterContents {
	private static final String REFUSED = "Module access denied";

	private EncounterContents() { }

	/** Before anything is written. The rows are compared, because the record in memory already has the caller's edit. */
	static void require(String method, Object[] arguments) {
		if (arguments == null || arguments.length == 0 || !applies()) { return; }
		if ("saveEncounter".equals(method) && arguments[0] instanceof Encounter) { require((Encounter) arguments[0]); }
		else if ("saveObs".equals(method) && arguments[0] instanceof Obs) { require((Obs) arguments[0]); }
		else if ("save".equals(method) && arguments[0] instanceof Diagnosis) {
			Encounter encounter = ((Diagnosis) arguments[0]).getEncounter();
			stay("encounter_diagnosis", "diagnosis_id", Collections.singleton((Diagnosis) arguments[0]), encounter == null ? null : encounter.getEncounterId());
		}
	}

	private static boolean applies() {
		// The medication chart links a corrected dose to the one it replaces, which is an encounter of its own.
		if (PatientMergeEncounters.running() || DoseWrites.allowed() || Daemon.isDaemonThread() || !Context.isAuthenticated()) { return false; }
		User user = Context.getAuthenticatedUser();
		return user != null && !user.isSuperUser();
	}

	private static void require(Encounter encounter) {
		Integer id = encounter.getEncounterId();
		if (id != null && encounter.getPatient() != null && !rows("select e.encounter_id from encounter e where e.encounter_id in (:keys) "
		        + "and e.patient_id <> " + encounter.getPatient().getPatientId(), Collections.singleton(id)).isEmpty()) {
			refuse();
		}
		Set<Obs> answers = new HashSet<>();
		if (encounter.getAllObs(true) != null) { for (Obs answer : encounter.getAllObs(true)) { collect(answer, answers); } }
		stay("obs", "obs_id", answers, id);
		stay("encounter_diagnosis", "diagnosis_id", encounter.getDiagnoses(), id);
		stay("conditions", "condition_id", encounter.getConditions(true), id);
		stay("allergy", "allergy_id", encounter.getAllergies(true), id);
		stay("orders", "order_id", encounter.getOrders(), id);
		stay("encounter_provider", "encounter_provider_id", encounter.getEncounterProviders(), id);
	}

	/** An answer that is saved on its own. One without an encounter can still be given one. */
	private static void require(Obs answer) {
		Set<Obs> answers = new HashSet<>();
		collect(answer, answers);
		stay("obs", "obs_id", answers, answer.getEncounter() == null ? null : answer.getEncounter().getEncounterId());
	}

	/** The answer, the groups around it, everything below, and the version that each of them replaces. */
	static void collect(Obs answer, Set<Obs> all) {
		if (answer == null || !all.add(answer)) { return; }
		collect(answer.getObsGroup(), all);
		collect(answer.getPreviousVersion(), all);
		if (answer.getGroupMembers(true) != null) { for (Obs member : answer.getGroupMembers(true)) { collect(member, all); } }
	}

	private static void stay(String table, String key, Collection<? extends OpenmrsObject> records, Integer encounter) {
		if (records == null || records.isEmpty()) { return; }
		Set<Object> ids = new HashSet<>();
		Set<Object> fresh = new HashSet<>();
		for (OpenmrsObject record : records) {
			if (record.getId() != null) { ids.add(record.getId()); }
			else if (record.getUuid() != null) { fresh.add(record.getUuid()); }
		}
		// A row without an encounter belongs to no other record. What REST could not show to the user comes as a new record with its uuid.
		if (!rows("select r." + key + " from " + table + " r where r." + key + " in (:keys) and r.encounter_id is not null"
		        + (encounter == null ? "" : " and r.encounter_id <> " + encounter), ids).isEmpty()
		        || !rows("select r." + key + " from " + table + " r where r.uuid in (:keys)", fresh).isEmpty()) {
			refuse();
		}
	}

	/** Whether one of these answers, or a group around it, is a result: an answer to an order, or in a laboratory encounter. */
	static boolean hasResult(Encounter encounter) {
		ModuleRecordClassifier classifier = new ModuleRecordClassifier();
		ModuleRecordClassifier.Ownership stored = PersistedOwnership.encounter(classifier, encounter.getEncounterId());
		if (stored != null && stored.module == ModuleAccess.LABORATORY) { return true; }
		Set<Obs> answers = new HashSet<>();
		if (encounter.getAllObs(true) != null) { for (Obs answer : encounter.getAllObs(true)) { collect(answer, answers); } }
		Set<Object> ids = new HashSet<>();
		for (Obs answer : answers) {
			if (answer.getOrder() != null) { return true; }
			if (answer.getObsId() != null) { ids.add(answer.getObsId()); }
		}
		for (int depth = 0; !ids.isEmpty(); depth++) {
			if (depth > 100 || !rows("select o.obs_id from obs o where o.obs_id in (:keys) and o.order_id is not null", ids).isEmpty()) { return true; }
			ids = new HashSet<>(rows("select o.obs_group_id from obs o where o.obs_id in (:keys) and o.obs_group_id is not null", ids));
		}
		return false;
	}

	private static List<?> rows(String sql, Set<?> keys) {
		if (keys.isEmpty()) { return Collections.emptyList(); }
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createNativeQuery(sql)
		        .setParameterList("keys", keys).setHibernateFlushMode(FlushMode.MANUAL).list();
	}

	private static void refuse() { throw new ContextAuthenticationException(REFUSED); }
}
