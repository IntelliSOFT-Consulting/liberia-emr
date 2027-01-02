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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.hibernate.query.Query;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.EncounterService;
import org.openmrs.api.ObsService;
import org.openmrs.api.PatientService;
import org.openmrs.api.ValidationException;
import org.openmrs.api.VisitService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

/**
 * A dose on the medication chart is written by {@code MedicationChart} and by nothing else, for every user (LE-710).
 * It checks the prescription, the time and the earlier doses, and a save by REST, FHIR or another page would pass all
 * of that by. Merging, voiding and restoring a patient still move their doses along. A super user may void and restore a
 * whole visit with its doses, which is also how REST starts to delete a patient. For anyone else such a visit is refused
 * before core voids its first encounter.
 *
 * <p>The same holds for an imaging request and its result, which {@code Imaging} writes (LE-716).
 */
public final class DoseWrites implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(DoseWrites.class);
	static final String REFUSED = "A dose is recorded and corrected on the Medication chart page only, and imaging on the Imaging page only. A critical result is confirmed where it is shown";
	private static final Set<String> WRITES = new HashSet<>(Arrays.asList("saveEncounter", "voidEncounter", "unvoidEncounter",
	    "purgeEncounter", "transferEncounter", "saveObs", "voidObs", "unvoidObs", "purgeObs"));
	private static final Set<String> WHOLE_PATIENT = new HashSet<>(Arrays.asList("mergePatients", "voidPatient", "unvoidPatient"));
	/** Core purges no visit that has an encounter, voided or not. */
	private static final Set<String> WHOLE_VISIT = new HashSet<>(Arrays.asList("voidVisit", "unvoidVisit"));
	static final String VISIT_REFUSED = "This visit cannot be deleted. Ask a system administrator.";
	/** A dose (LE-710), an imaging request with its result (LE-716), and the confirmation of a critical result (LE-720). */
	private static final Set<String> TYPES = new HashSet<>(Arrays.asList(
	    ContentUuids.get("var.encountertype.medication-dose.uuid"), ContentUuids.get("var.encountertype.imaging.uuid"),
	    ContentUuids.get("var.encountertype.critical-result-seen.uuid")));
	private static final ThreadLocal<Boolean> open = new ThreadLocal<>();

	private DoseWrites() { }

	/** Only for {@code MedicationChart}, {@code Imaging} and {@code CriticalResults}, after their checks. */
	public static <T> T allow(Supplier<T> write) {
		Boolean before = open.get();
		open.set(Boolean.TRUE);
		try { return write.get(); }
		finally { restore(before); }
	}

	/** Whether the medication chart, or a call on a whole client, writes on this thread. */
	static boolean allowed() { return open.get() != null; }

	static void install() {
		advise(EncounterService.class, WRITES);
		advise(ObsService.class, WRITES);
		advise(PatientService.class, WHOLE_PATIENT);
		advise(VisitService.class, WHOLE_VISIT);
	}

	private static void advise(Class<?> service, Set<String> methods) {
		Object proxy = Context.getService(service);
		if (!(proxy instanceof Advised)) {
			log.error("Doses could not be protected in " + service.getSimpleName());
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new DoseWrites()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return methods.contains(method.getName()); }
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		String name = invocation.getMethod().getName();
		if (WHOLE_VISIT.contains(name) && !superUser()) {
			requireNoDoses((Visit) invocation.getArguments()[0], "unvoidVisit".equals(name));
			return invocation.proceed();
		}
		if (WRITES.contains(name)) {
			for (Object argument : invocation.getArguments()) { require(argument); }
			return invocation.proceed();
		}
		Boolean before = open.get();
		open.set(Boolean.TRUE);
		try { return invocation.proceed(); }
		finally { restore(before); }
	}

	private static void restore(Boolean before) {
		if (before == null) { open.remove(); }
		else { open.set(before); }
	}

	private static boolean superUser() {
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		return user != null && user.isSuperUser();
	}

	/** The doses that core would void with the visit, or bring back with it: those voided at the same moment for the same reason. */
	private static void requireNoDoses(Visit visit, boolean restored) {
		// Without Delete Visits core refuses the call, and says so.
		if (visit == null || !Context.hasPrivilege(PrivilegeConstants.DELETE_VISITS)) { return; }
		Query<?> doses = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createQuery(
		    "select count(e) from Encounter e where e.visit.uuid = :visit and e.encounterType.uuid in (:types) and e.voided = :voided"
		            + (restored ? " and e.dateVoided = :date and e.voidReason = :reason" : ""));
		doses.setParameter("visit", visit.getUuid()).setParameterList("types", TYPES).setParameter("voided", restored);
		if (restored) { doses.setParameter("date", visit.getDateVoided()).setParameter("reason", visit.getVoidReason()); }
		if (((Number) doses.uniqueResult()).longValue() == 0) { return; }
		Errors errors = new BindException(visit, "visit");
		errors.reject("liberiaemr.visit.holdsRecords", VISIT_REFUSED);
		throw new ValidationException(VISIT_REFUSED, errors);
	}

	/** Refuses an encounter or observation that is a dose, would become one, or takes an answer out of one. */
	static void require(Object record) {
		if (open.get() != null) { return; }
		if (record instanceof Encounter) {
			Encounter encounter = (Encounter) record;
			if (isDose(encounter) || stored("e.encounter_id", Collections.singleton(encounter.getEncounterId()))) { refuse(); }
			Collection<Obs> answers = encounter.getAllObs(true);
			List<Integer> ids = new ArrayList<>();
			if (answers != null) { for (Obs obs : answers) { ids.add(obs.getObsId()); } }
			if (stored("o.obs_id", ids)) { refuse(); }
		}
		else if (record instanceof Obs) {
			List<Integer> ids = new ArrayList<>();
			int depth = 0;
			for (Obs obs = (Obs) record; obs != null && depth < 100; obs = obs.getObsGroup(), depth++) {
				if (isDose(obs.getEncounter())) { refuse(); }
				ids.add(obs.getObsId());
			}
			if (stored("o.obs_id", ids)) { refuse(); }
		}
	}

	/** The same for a FHIR delete, which names the record by its uuid. */
	static void requireDelete(Class<?> type, String uuid) {
		if (open.get() != null) { return; }
		if (Encounter.class.equals(type) && stored("e.uuid", Collections.singleton(uuid))) { refuse(); }
		if (Obs.class.equals(type) && stored("o.uuid", Collections.singleton(uuid))) { refuse(); }
	}

	private static boolean isDose(Encounter encounter) {
		return encounter != null && encounter.getEncounterType() != null && TYPES.contains(encounter.getEncounterType().getUuid());
	}

	/** What the database holds, because the record in memory already has the caller's edit. */
	private static boolean stored(String column, Collection<?> keys) {
		Set<Object> known = new HashSet<>(keys);
		known.remove(null);
		if (known.isEmpty()) { return false; }
		String from = column.startsWith("o.") ? "obs o join encounter e on e.encounter_id = o.encounter_id" : "encounter e";
		return !Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createNativeQuery("select e.encounter_id from " + from
		                + " join encounter_type t on t.encounter_type_id = e.encounter_type where t.uuid in (:types) and " + column + " in (:keys)")
		        .setParameterList("types", TYPES).setParameterList("keys", known).setMaxResults(1)
		        .setHibernateFlushMode(FlushMode.MANUAL).list().isEmpty();
	}

	private static void refuse() { throw new ContextAuthenticationException(REFUSED); }
}
