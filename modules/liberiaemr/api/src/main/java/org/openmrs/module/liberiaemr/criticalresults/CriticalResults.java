/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.criticalresults;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import org.apache.commons.beanutils.PropertyUtils;
import org.apache.commons.lang3.StringUtils;
import org.hibernate.SessionFactory;
import org.openmrs.Concept;
import org.openmrs.ConceptNumeric;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Obs.Interpretation;
import org.openmrs.Order;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.DoseWrites;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterListAccess;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/**
 * Laboratory results outside their critical limits, and who has seen them (LE-720, docs/metadata-specs/critical-results.md).
 *
 * <p>OpenMRS marks a number as critically low or high when it is saved, from the limits of the concept. An alert is such a
 * result that nobody has confirmed. It is worked out on every read and is not stored, so it follows a correction, a deletion
 * and a merge, and sync cannot raise it again. Only the confirmation is stored: one encounter that names the result.
 */
@Component("liberiaemr.CriticalResults")
public class CriticalResults {
	/** The one switch: the first day whose results raise an alert. Empty is off. */
	public static final String GP_FROM = "liberiaemr.criticalResults.from";
	/** Minutes until the second group sees an alert that is not confirmed. */
	public static final String GP_MINUTES = "liberiaemr.criticalResults.minutes";
	/** The roles of the second group, with a semicolon between them. */
	public static final String GP_SECOND_GROUP = "liberiaemr.criticalResults.secondGroup";
	static final int DEFAULT_MINUTES = 120;

	private static final Logger log = LoggerFactory.getLogger(CriticalResults.class);
	private static final List<Interpretation> CRITICAL = Arrays.asList(Interpretation.CRITICALLY_LOW, Interpretation.CRITICALLY_HIGH);
	private static final String SEEN = "lab.critical-result-seen";
	/** Off only in tests, which run inside a transaction of their own. */
	private static boolean ownTransaction = true;
	/** The search of all results is shared between users for this long. Who sees what, and what is confirmed, is read each time. */
	private static long shareMillis = 30000;

	@Autowired
	private SessionFactory sessionFactory;

	private volatile Found found;

	/** Why a confirmation was not saved. */
	public static class Refused extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final int status;

		Refused(int status, String message) {
			super(message);
			this.status = status;
		}

		public int getStatus() { return status; }
	}

	private static final class Found {
		private final Date from;
		private final long at = System.currentTimeMillis();
		private final List<Integer> ids;

		Found(Date from, List<Integer> ids) {
			this.from = from;
			this.ids = ids;
		}
	}

	/** What one request reads once. */
	private final class Reader {
		private final Date from = from();
		private final Date now = new Date();
		private final User user = Context.getAuthenticatedUser();
		private final int minutes = minutes();
		private final boolean second = inSecondGroup(user);
		private final SensitiveRules rules;
		private final Map<Integer, Boolean> reachable = new HashMap<>();

		Reader() {
			SensitiveSettings settings = SensitiveSettings.read();
			rules = settings.enabled() ? settings.rules() : null;
		}
	}

	// --- reading ----------------------------------------------------------------------------------

	/** Whether alerts are on. A setting that cannot be read is on, and the pages say so: see {@link #problem}. */
	public boolean enabled() { return setting(GP_FROM) != null; }

	/** Whether this user may read laboratory results at all. Each one is still asked about by itself. */
	public boolean mayRead() { return EncounterListAccess.mayReadResults(); }

	/** Words for the administrator when a setting cannot be used, or null. */
	public String problem() {
		return enabled() && from().getTime() == 0 ? "The setting " + GP_FROM + " is not a date such as 2027-02-01, so every critical result is listed" : null;
	}

	/**
	 * The alerts that wait for this user: for whoever ordered the test, and for the second group those that nobody confirmed in
	 * time or whose requester cannot be reached. The longest open first. All of them: there are no pages.
	 *
	 * @param shown whether this user has chosen to show the sensitive values of the client with this uuid (ADR 0016)
	 */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> open(Predicate<String> shown) {
		List<Map<String, Object>> rows = new ArrayList<>();
		if (!enabled() || !EncounterListAccess.mayReadResults()) { return rows; }
		Reader reader = new Reader();
		List<Obs> results = critical(reader, load(ids(reader.from)));
		Map<String, Encounter> seen = confirmations(results);
		for (Obs result : results) {
			if (seenOf(result, seen) != null || !mayConfirm(result, reader) || !readable(result)) { continue; }
			Patient patient = patient(result);
			Map<String, Object> row = row(result, null, reader, shown.test(patient.getUuid()));
			row.put("patientUuid", patient.getUuid());
			row.put("name", patient.getPersonName() == null ? null : patient.getPersonName().getFullName());
			row.put("identifier", patient.getPatientIdentifier() == null ? null : patient.getPatientIdentifier().getIdentifier());
			row.put("deceased", Boolean.TRUE.equals(patient.getDead()));
			rows.add(row);
		}
		rows.sort(Comparator.comparing(row -> (String) row.get("since")));
		return rows;
	}

	/** Every critical result of one client that this user may read, confirmed or not, the newest first. */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> ofClient(String patientUuid, boolean shown, boolean writes) {
		List<Map<String, Object>> rows = new ArrayList<>();
		if (!enabled() || !EncounterListAccess.mayReadResults()) { return rows; }
		Reader reader = new Reader();
		Patient patient = patient(patientUuid);
		List<Obs> results = critical(reader, load(search(reader.from, patient)));
		Map<String, Encounter> seen = confirmations(results);
		for (Obs result : results) {
			if (!readable(result)) { continue; }
			Encounter confirmation = seenOf(result, seen);
			Map<String, Object> row = row(result, confirmation, reader, shown);
			row.put("mayConfirm", writes && confirmation == null && mayConfirm(result, reader));
			rows.add(row);
		}
		rows.sort(Comparator.comparing((Map<String, Object> row) -> (String) row.get("since")).reversed());
		return rows;
	}

	private Map<String, Object> row(Obs result, Encounter confirmation, Reader reader, boolean shown) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("uuid", result.getUuid());
		row.put("since", iso(first(result).getDateCreated()));
		row.put("orderedBy", name(orderer(result)));
		row.put("overdue", overdue(result, reader));
		if (confirmation != null) {
			row.put("seenBy", confirmation.getCreator() == null ? null : name(confirmation.getCreator().getPerson()));
			row.put("seenAt", iso(confirmation.getEncounterDatetime()));
		}
		if (reader.rules != null && !shown && hides(result, reader.rules)) {
			row.put("hidden", true);
			return row;
		}
		row.put("test", result.getConcept().getName() == null ? null : result.getConcept().getName().getName());
		row.put("value", result.getValueNumeric() != null ? result.getValueNumeric()
		        : result.getValueCoded() != null && result.getValueCoded().getName() != null ? result.getValueCoded().getName().getName() : null);
		ConceptNumeric numeric = sessionFactory.getCurrentSession().get(ConceptNumeric.class, result.getConcept().getConceptId());
		row.put("units", numeric == null ? null : numeric.getUnits());
		row.put("level", result.getInterpretation() == Interpretation.CRITICALLY_LOW ? "LOW" : "HIGH");
		row.put("limit", limit(result, result.getInterpretation()));
		row.put("time", iso(result.getObsDatetime()));
		return row;
	}

	// --- confirming -------------------------------------------------------------------------------

	/**
	 * Keeps that this user has seen the result. When somebody else confirmed it a moment earlier, that one stays and is given back.
	 * Nothing may be read on this connection before {@link #lock}: see there.
	 */
	@Transactional
	public Map<String, Object> confirm(String patientUuid, String resultUuid, boolean shown) {
		lock(patientUuid);
		if (!enabled()) { throw new Refused(409, "Alerts for critical results are switched off"); }
		if (!EncounterListAccess.mayReadResults()) { throw new Refused(403, "You may not read laboratory results"); }
		Reader reader = new Reader();
		Patient patient = patient(patientUuid);
		Obs result = null;
		for (Obs one : critical(reader, load(search(reader.from, patient)))) { if (one.getUuid().equals(resultUuid)) { result = one; } }
		if (result == null) { throw new Refused(409, "This result was corrected or deleted. Look at the results again"); }
		if (!readable(result)) { throw new Refused(403, "You may not read this result"); }
		Encounter confirmation = seenOf(result, confirmations(Collections.singletonList(result)));
		if (confirmation == null) {
			if (!mayConfirm(result, reader)) { throw new Refused(403, "This result waits for the person who ordered the test"); }
			if (reader.rules != null && !shown && hides(result, reader.rules)) {
				throw new Refused(403, "This result is hidden from you. Show the hidden values first");
			}
			confirmation = save(patient, result, reader.now);
		}
		return row(result, confirmation, reader, shown);
	}

	private Encounter save(Patient patient, Obs result, Date now) {
		Encounter confirmation = new Encounter();
		confirmation.setEncounterType(one(EncounterType.class, type()));
		confirmation.setPatient(patient);
		confirmation.setEncounterDatetime(new Date(now.getTime() / 1000 * 1000));
		confirmation.setLocation(result.getLocation() != null || result.getEncounter() == null ? result.getLocation() : result.getEncounter().getLocation());
		Obs named = new Obs();
		named.setConcept(one(Concept.class, uuid(SEEN)));
		named.setValueText(first(result).getUuid());
		confirmation.addObs(named);
		DoseWrites.allow(() -> {
			// A role that only reads results holds neither. Who may confirm was decided above.
			Context.addProxyPrivilege(PrivilegeConstants.ADD_ENCOUNTERS);
			Context.addProxyPrivilege(PrivilegeConstants.ADD_OBS);
			try {
				Context.getEncounterService().saveEncounter(confirmation);
				Context.flushSession();
			}
			finally {
				Context.removeProxyPrivilege(PrivilegeConstants.ADD_OBS);
				Context.removeProxyPrivilege(PrivilegeConstants.ADD_ENCOUNTERS);
			}
			return null;
		});
		return confirmation;
	}

	/**
	 * Comes before every other read of the transaction, as in {@code Imaging}: in MariaDB the first plain read decides what the whole
	 * transaction sees. A merge holds the client in the same way.
	 */
	private void lock(String patientUuid) {
		if (ownTransaction && !TransactionAspectSupport.currentTransactionStatus().isNewTransaction()) {
			throw new IllegalStateException("A confirmation is saved in a transaction of its own");
		}
		sessionFactory.getCurrentSession().createNativeQuery("select person_id from person where uuid = :uuid for update")
		        .setParameter("uuid", String.valueOf(patientUuid)).list();
	}

	// --- which results ----------------------------------------------------------------------------

	private List<Integer> ids(Date from) {
		Found before = found;
		if (before == null || !before.from.equals(from) || System.currentTimeMillis() - before.at >= shareMillis) {
			before = new Found(from, search(from, null));
			found = before;
		}
		return before.ids;
	}

	/**
	 * Results of an ordered test, alone or in a panel, and those of a laboratory results encounter. A value that a clinician enters on a
	 * form, such as the haemoglobin of an antenatal visit, is not among them: whoever entered it has seen it.
	 */
	private List<Integer> search(Date from, Patient patient) {
		org.hibernate.query.Query<Integer> query = sessionFactory.getCurrentSession().createQuery("select o.obsId from Obs o left join o.obsGroup g"
		        + " left join o.encounter e left join e.encounterType t where o.voided = false and o.interpretation in (:critical)"
		        + " and o.dateCreated >= :from and (o.order is not null or g.order is not null or t.uuid = :lab)"
		        + (patient == null ? "" : " and o.person.personId = :patient"), Integer.class).setParameterList("critical", CRITICAL)
		        .setParameter("from", from).setParameter("lab", ContentUuids.get("var.encountertypes.lab-results.uuid"));
		if (patient != null) { query.setParameter("patient", patient.getPatientId()); }
		return query.list();
	}

	private List<Obs> load(List<Integer> ids) {
		List<Obs> all = new ArrayList<>();
		for (int from = 0; from < ids.size(); from += 500) {
			all.addAll(sessionFactory.getCurrentSession().createQuery("from Obs o where o.obsId in (:ids)", Obs.class)
			        .setParameterList("ids", ids.subList(from, Math.min(ids.size(), from + 500))).list());
		}
		return all;
	}

	private List<Obs> critical(Reader reader, List<Obs> all) {
		List<Obs> critical = new ArrayList<>();
		for (Obs result : all) {
			Encounter encounter = result.getEncounter();
			Patient patient = patient(result);
			if (result.getVoided() || (encounter != null && encounter.getVoided()) || patient == null || patient.getVoided()
			        || !isCritical(result) || first(result).getDateCreated().before(reader.from)) { continue; }
			critical.add(result);
		}
		return critical;
	}

	/**
	 * What OpenMRS set when it was saved. A corrected result starts with the mark of the one before it, and core leaves that mark when
	 * the new value is in a range without limits. So a number is compared with the limits that were stored with it as well.
	 */
	private static boolean isCritical(Obs result) {
		if (!CRITICAL.contains(result.getInterpretation())) { return false; }
		Double limit = limit(result, result.getInterpretation());
		if (result.getValueNumeric() == null) { return true; }
		if (limit == null) { return range(result) == null; }
		return result.getInterpretation() == Interpretation.CRITICALLY_LOW ? result.getValueNumeric() <= limit : result.getValueNumeric() >= limit;
	}

	private static Double limit(Obs result, Interpretation level) {
		Object range = range(result);
		return range == null ? null : (Double) property(range, level == Interpretation.CRITICALLY_LOW ? "lowCritical" : "hiCritical");
	}

	/** The limits stored with the result. OpenMRS before 2.7 has none, and this module is also built for it. */
	private static Object range(Obs result) { return PropertyUtils.isReadable(result, "referenceRange") ? property(result, "referenceRange") : null; }

	private static Object property(Object bean, String name) {
		try { return PropertyUtils.getProperty(bean, name); }
		catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
	}

	/** The first record of this value. A merge, or an edit of something else, saves the same value again as a new record. */
	private static Obs first(Obs result) {
		Obs first = result;
		for (int i = 0; i < 100; i++) {
			Obs before = first.getPreviousVersion();
			if (before == null || !before.getConcept().equals(first.getConcept()) || !Objects.equals(before.getValueNumeric(), first.getValueNumeric())
			        || !Objects.equals(before.getValueCoded(), first.getValueCoded())) { break; }
			first = before;
		}
		return first;
	}

	// --- who --------------------------------------------------------------------------------------

	private static Person orderer(Obs result) {
		for (Obs one = result; one != null; one = one.getObsGroup()) {
			Order order = one.getOrder();
			if (order != null) { return order.getOrderer() == null ? null : order.getOrderer().getPerson(); }
		}
		return null;
	}

	private boolean mayConfirm(Obs result, Reader reader) {
		Person orderer = orderer(result);
		return (orderer != null && reader.user != null && orderer.equals(reader.user.getPerson()))
		        || (reader.second && (overdue(result, reader) || !isReachable(orderer, result, reader)));
	}

	private static boolean overdue(Obs result, Reader reader) {
		return reader.now.getTime() - first(result).getDateCreated().getTime() >= reader.minutes * 60000L;
	}

	/** Whether the person who ordered has an account that still opens the result. */
	private boolean isReachable(Person orderer, Obs result, Reader reader) {
		if (orderer == null) { return false; }
		String view = result.getEncounter() == null || result.getEncounter().getEncounterType().getViewPrivilege() == null ? null
		        : result.getEncounter().getEncounterType().getViewPrivilege().getPrivilege();
		if (view != null) { return accounts(orderer, view); }
		return reader.reachable.computeIfAbsent(orderer.getPersonId(), id -> accounts(orderer, null));
	}

	private boolean accounts(Person person, String view) {
		for (User user : sessionFactory.getCurrentSession().createQuery("from User u where u.person = :person and u.retired = false", User.class)
		        .setParameter("person", person).list()) {
			if (EncounterListAccess.readsResults(user) && (view == null || user.hasPrivilege(view))) { return true; }
		}
		return false;
	}

	/** When the setting names no role that an account holds, everybody who may read the result is in the group. */
	private boolean inSecondGroup(User user) {
		if (user == null) { return false; }
		Set<String> names = new HashSet<>();
		for (String name : StringUtils.defaultString(setting(GP_SECOND_GROUP)).split(";")) { if (!name.trim().isEmpty()) { names.add(name.trim()); } }
		Set<Role> roles = user.getAllRoles();
		if (roles != null) { for (Role role : roles) { if (names.contains(role.getRole())) { return true; } } }
		return names.isEmpty() || sessionFactory.getCurrentSession().createQuery("select count(u) from User u join u.roles r where u.retired = false"
		        + " and r.role in (:names)", Long.class).setParameterList("names", names).uniqueResult() == 0;
	}

	/** Through the services, so that every rule of access is asked about this one result. */
	private static boolean readable(Obs result) {
		try { return Context.getObsService().getObsByUuid(result.getUuid()) != null; }
		catch (APIException refused) { return false; }
	}

	private static boolean hides(Obs result, SensitiveRules rules) {
		if (rules.hidesEverything()) { return true; }
		if (result.getEncounter() != null && rules.lists(SensitiveRules.ENCOUNTER_TYPES, result.getEncounter().getEncounterType().getUuid())) { return true; }
		for (Obs one = result; one != null; one = one.getObsGroup()) {
			if (rules.lists(SensitiveRules.QUESTIONS, one.getConcept().getUuid())
			        || (one.getValueCoded() != null && rules.lists(SensitiveRules.ANSWERS, one.getValueCoded().getUuid()))) { return true; }
		}
		return false;
	}

	// --- confirmations ----------------------------------------------------------------------------

	/** By the uuid of the result that they name. The earliest counts. */
	private Map<String, Encounter> confirmations(Collection<Obs> results) {
		Map<String, Encounter> seen = new HashMap<>();
		List<String> uuids = new ArrayList<>();
		Set<Person> persons = new HashSet<>();
		for (Obs result : results) {
			uuids.add(first(result).getUuid());
			persons.add(result.getPerson());
		}
		List<Person> all = new ArrayList<>(persons);
		for (int from = 0; from < all.size(); from += 500) {
			for (Obs named : sessionFactory.getCurrentSession().createQuery("from Obs o join fetch o.encounter e where o.voided = false and e.voided = false"
			        + " and o.concept.uuid = :seen and o.person in (:persons) order by e.encounterDatetime desc, e.encounterId desc", Obs.class)
			        .setParameter("seen", uuid(SEEN)).setParameterList("persons", all.subList(from, Math.min(all.size(), from + 500))).list()) {
				if (uuids.contains(named.getValueText())) { seen.put(named.getValueText(), named.getEncounter()); }
			}
		}
		return seen;
	}

	private static Encounter seenOf(Obs result, Map<String, Encounter> seen) { return seen.get(first(result).getUuid()); }

	// --- settings and helpers ---------------------------------------------------------------------

	private static String setting(String name) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try { return StringUtils.trimToNull(Context.getAdministrationService().getGlobalProperty(name)); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
	}

	/** A value that is no date hides nothing: then every critical result counts. */
	private static Date from() {
		try { return Date.from(LocalDate.parse(setting(GP_FROM)).atStartOfDay(ZoneId.systemDefault()).toInstant()); }
		catch (RuntimeException e) {
			log.warn("The setting {} is not a date", GP_FROM);
			return new Date(0);
		}
	}

	private static int minutes() {
		try {
			int minutes = Integer.parseInt(setting(GP_MINUTES));
			return minutes > 0 ? minutes : DEFAULT_MINUTES;
		}
		catch (RuntimeException notSet) { return DEFAULT_MINUTES; }
	}

	private Patient patient(Obs result) {
		if (result.getEncounter() != null) { return result.getEncounter().getPatient(); }
		return sessionFactory.getCurrentSession().get(Patient.class, result.getPersonId());
	}

	private Patient patient(String uuid) {
		Patient patient = one(Patient.class, uuid);
		if (patient == null || Boolean.TRUE.equals(patient.getVoided())) { throw new Refused(404, "No such client"); }
		return patient;
	}

	private <T> T one(Class<T> type, String uuid) {
		T one = sessionFactory.getCurrentSession().createQuery("from " + type.getName() + " where uuid = :uuid", type).setParameter("uuid", uuid).uniqueResult();
		if (one == null && type != Patient.class) { throw new IllegalStateException(type.getSimpleName() + " " + uuid + " is not on this server"); }
		return one;
	}

	private static String uuid(String name) { return ContentUuids.get("var.concept." + name + ".uuid"); }

	private static String type() { return ContentUuids.get("var.encountertype.critical-result-seen.uuid"); }

	private static String name(Person person) { return person == null || person.getPersonName() == null ? null : person.getPersonName().getFullName(); }

	private static String iso(Date date) { return date == null ? null : date.toInstant().toString(); }
}
