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

import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.api.EncounterService;
import org.openmrs.api.ObsService;
import org.openmrs.api.PatientService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * The prints of a birth or death notification are written by {@code VitalNotifications} and by nothing else, for every
 * user (LE-709). It writes them without these services. What OpenMRS itself does with them stays possible: it saves them
 * with the rest of their encounter, and moves, voids and restores them with it or with the patient.
 */
public final class PrintHistoryWrites implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(PrintHistoryWrites.class);
	static final String REFUSED = "The prints of a notification are recorded when it is printed, and cannot be changed";
	private static final Set<String> ENCOUNTER = new HashSet<>(Arrays.asList("saveEncounter", "voidEncounter", "unvoidEncounter",
	    "purgeEncounter", "transferEncounter"));
	private static final Set<String> OBS = new HashSet<>(Arrays.asList("saveObs", "voidObs", "unvoidObs", "purgeObs"));
	private static final Set<String> PATIENT = new HashSet<>(Arrays.asList("mergePatients", "voidPatient", "unvoidPatient"));
	/** Set while one of these calls runs, for the calls that OpenMRS makes inside it. */
	private static final ThreadLocal<Boolean> inside = new ThreadLocal<>();

	private PrintHistoryWrites() { }

	static void install() {
		advise(EncounterService.class, ENCOUNTER);
		advise(ObsService.class, OBS);
		advise(PatientService.class, PATIENT);
	}

	private static void advise(Class<?> service, Set<String> methods) {
		Object proxy = Context.getService(service);
		if (!(proxy instanceof Advised)) {
			log.error("The prints of notifications could not be protected in " + service.getSimpleName());
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new PrintHistoryWrites()) {
			@Override
			public boolean matches(java.lang.reflect.Method method, Class<?> targetClass) { return methods.contains(method.getName()); }
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		if (inside.get() != null) { return invocation.proceed(); }
		String name = invocation.getMethod().getName();
		for (Object argument : invocation.getArguments()) {
			if (OBS.contains(name) || "saveEncounter".equals(name)) { require(argument); }
			else if ("purgeEncounter".equals(name) && argument instanceof Encounter
			        && !stored(ids(((Encounter) argument).getAllFlattenedObs(true)), "obs_id").isEmpty()) { refuse(); }
		}
		inside.set(Boolean.TRUE);
		try { return invocation.proceed(); }
		finally { inside.remove(); }
	}

	/** Refuses an observation that is part of a print, or an encounter in which one is new or changed. */
	static void require(Object record) {
		if (record instanceof Encounter) {
			Collection<Obs> answers = ((Encounter) record).getAllFlattenedObs(true);
			if (answers == null || answers.isEmpty()) { return; }
			Map<Object, Boolean> voided = stored(ids(answers), "obs_id");
			for (Obs obs : answers) {
				boolean known = obs.getObsId() != null && voided.containsKey(obs.getObsId());
				if ((known || isPrint(obs)) && (!known || obs.isDirty() || !voided.get(obs.getObsId()).equals(obs.getVoided()))) { refuse(); }
			}
		}
		else if (record instanceof Obs) {
			Set<Obs> all = new HashSet<>();
			collect((Obs) record, all);
			for (Obs obs : all) { if (isPrint(obs)) { refuse(); } }
			if (!stored(ids(all), "obs_id").isEmpty()) { refuse(); }
		}
	}

	/** The same for a FHIR delete, which names the observation by its uuid. */
	static void requireDelete(Class<?> type, String uuid) {
		if (Obs.class.equals(type) && !stored(new HashSet<Object>(Arrays.asList(uuid)), "uuid").isEmpty()) { refuse(); }
	}

	/** The observation, the group it is in, and everything below. */
	private static void collect(Obs obs, Set<Obs> all) {
		if (obs == null || !all.add(obs)) { return; }
		if (obs.getObsGroup() != null) { all.add(obs.getObsGroup()); }
		if (obs.getGroupMembers(true) != null) { for (Obs member : obs.getGroupMembers(true)) { collect(member, all); } }
	}

	private static boolean isPrint(Obs obs) { return obs.getConcept() != null && concepts().contains(obs.getConcept().getUuid()); }

	private static Set<Object> ids(Collection<Obs> all) {
		Set<Object> ids = new HashSet<>();
		for (Obs obs : all) { if (obs.getObsId() != null) { ids.add(obs.getObsId()); } }
		return ids;
	}

	/** Which of these the database holds as part of a print, and whether voided. The record in memory already has the edit. */
	private static Map<Object, Boolean> stored(Set<Object> keys, String column) {
		Map<Object, Boolean> found = new HashMap<>();
		if (keys.isEmpty()) { return found; }
		for (Object row : Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createNativeQuery("select o.obs_id, o.voided from obs o join concept c on c.concept_id = o.concept_id where c.uuid in (:concepts)"
		                + " and o." + column + " in (:keys)")
		        .setParameterList("concepts", concepts()).setParameterList("keys", keys).setHibernateFlushMode(FlushMode.MANUAL).list()) {
			Object voided = ((Object[]) row)[1];
			found.put(((Number) ((Object[]) row)[0]).intValue(), voided instanceof Number ? ((Number) voided).intValue() != 0 : (Boolean) voided);
		}
		return found;
	}

	private static List<String> concepts() {
		return Arrays.asList(uuid("print"), uuid("number"), uuid("source"), uuid("reprint-reason"));
	}

	private static String uuid(String name) { return ContentUuids.get("var.concept.national.notification-" + name + ".uuid"); }

	private static void refuse() { throw new ContextAuthenticationException(REFUSED); }
}
