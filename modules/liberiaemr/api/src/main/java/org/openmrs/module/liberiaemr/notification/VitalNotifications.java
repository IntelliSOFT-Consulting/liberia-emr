/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.notification;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.hibernate.Session;
import org.openmrs.Concept;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.PersonName;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterListAccess;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Entry;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The births and deaths of a patient that can be notified on paper, their numbers, and who printed them, when and why
 * (LE-709, docs/metadata-specs/vital-records.md).
 *
 * <p>A birth is one <i>Baby Delivered Details</i> group with the outcome <i>Live birth</i>, on the mother's chart. A
 * stillbirth is never listed. A death is one Death Notification encounter.
 *
 * <p>Each print is an observation group in the encounter that holds the record. So it is synchronised and backed up
 * with that encounter, and the same users read it. It is written here and not through ObsService: a user who may only
 * read the record may print it, and this adds who printed it, not a clinical answer. {@code PrintHistoryWrites} refuses
 * every other way to write it.
 */
@Component("liberiaemr.VitalNotifications")
public class VitalNotifications {
	
	public static final int LONGEST_REASON = 255;
	
	/** Encounter type, and the forms on it that hold a record. */
	private static final String[] DELIVERY = { "labor-delivery", "third-stage-of-labor-and-delivery",
	        "3-third-stage-of-labor-and-delivery.v1-3" };
	
	private static final String[] LATE_BIRTH = { "birth-record", "birth-record" };
	
	private static final String[] DEATH = { "death-notification", "death-notification" };
	
	/** As in the delivery reports: two births within so many days are normally one delivery. */
	private static final int SAME_DELIVERY_DAYS = 42;
	
	/** There is no such birth or death, or this user may not open it. */
	public static class UnknownRecordException extends RuntimeException {
		
		public UnknownRecordException() {
			super("There is no such birth or death to notify");
		}
	}
	
	/** It was printed before, so a reason is needed. */
	public static class ReasonRequiredException extends RuntimeException {
		
		public ReasonRequiredException() {
			super("This notification was printed before. Give the reason for printing it again");
		}
	}
	
	@Autowired
	private DbSessionFactory sessionFactory;
	
	/**
	 * @return {@code results}, oldest first; {@code deathWithoutForm}, when a death is recorded and no Death Notification
	 *         is; {@code severalDeaths}, when there are two; {@code birthsCloseTogether}, when two records hold births of
	 *         what can be one delivery; {@code hidden}, when a record is left out because its values are hidden from
	 *         everybody. A record that was printed and is no longer a live birth or a death stays, with {@code valid} false
	 * @throws APIAuthenticationException when this user may open no record of this kind
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> list(String patientUuid) {
		Patient patient = Context.getPatientService().getPatientByUuid(patientUuid);
		if (patient == null) {
			throw new UnknownRecordException();
		}
		Set<String> deathForms = readable(DEATH);
		if (deathForms.isEmpty() && readable(DELIVERY).isEmpty() && readable(LATE_BIRTH).isEmpty()) {
			throw new APIAuthenticationException("You may not open the records of births and deaths");
		}
		List<Event> events = new ArrayList<Event>();
		for (Encounter encounter : encounters(patient)) {
			events.addAll(events(encounter));
		}
		events.addAll(noLongerValid(patient, events));
		boolean hidden = removeHidden(events);
		List<Map<String, Object>> results = new ArrayList<Map<String, Object>>();
		int deaths = 0;
		for (Event event : events) {
			deaths += event.valid && event.kind == NotificationKind.DEATH ? 1 : 0;
			results.add(row(event, prints(event)));
		}
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("results", results);
		body.put("hidden", hidden);
		body.put("severalDeaths", deaths > 1);
		body.put("birthsCloseTogether", birthsCloseTogether(events));
		body.put("deathWithoutForm", deaths == 0 && !hidden && !deathForms.isEmpty() && diedInChart(patient));
		return body;
	}
	
	/**
	 * Records one print, before the paper leaves the printer, and returns the record with its number and every print.
	 * 
	 * @param recordUuid the uuid that {@link #list} gave, or that of an earlier version of it
	 * @param reason needed from the second print on
	 */
	public Map<String, Object> print(String encounterUuid, String recordUuid, String reason) {
		TransactionTemplate transaction = new TransactionTemplate(
		        Context.getRegisteredComponent("transactionManager", PlatformTransactionManager.class));
		// In a transaction of its own: one that has read already would not see what it waited for.
		List<?> client = transaction.execute(status -> session()
		        .createNativeQuery("select patient_id from encounter where uuid = :uuid").setParameter("uuid", encounterUuid).getResultList());
		return transaction.execute(status -> print(client, encounterUuid, recordUuid, reason));
	}

	private Map<String, Object> print(List<?> client, String encounterUuid, String recordUuid, String reason) {
		Session session = session();
		// The client first, as a merge, a dose and an imaging result do. In another order two of them could wait for each other.
		for (Object id : client) {
			session.createNativeQuery("select person_id from person where person_id = :id for update").setParameter("id", id).getResultList();
		}
		// A second user who prints the same record waits here, and then sees the first print.
		session.createNativeQuery("select encounter_id from encounter where uuid = :uuid for update")
		        .setParameter("uuid", encounterUuid).getResultList();
		Encounter encounter = (Encounter) session.createQuery("from Encounter where uuid = :uuid")
		        .setParameter("uuid", encounterUuid).uniqueResult();
		if (encounter == null || encounter.getVoided()
		        || Context.getPatientService().getPatientByUuid(encounter.getPatient().getUuid()) == null) {
			throw new UnknownRecordException();
		}
		List<Event> events = events(encounter);
		removeHidden(events);
		for (Event event : events) {
			if (event.uuid.equals(recordUuid) || event.first.equals(recordUuid)) {
				List<Map<String, Object>> before = prints(event);
				String given = StringUtils.trimToNull(reason);
				if (!before.isEmpty() && given == null) {
					throw new ReasonRequiredException();
				}
				save(event, before.isEmpty() ? null : StringUtils.left(given, LONGEST_REASON));
				return row(event, prints(event));
			}
		}
		throw new UnknownRecordException();
	}
	
	// --- which records ----------------------------------------------------------------------------
	
	private static final class Event {
		
		private final NotificationKind kind;
		
		private final Encounter encounter;
		
		/** As it is now, and as it was first saved. */
		private final String uuid;
		
		private final String first;
		
		/** Each can be a hidden value. None for a death. */
		private final List<Obs> outcomes;
		
		/** False for one that was printed and then corrected to another outcome, or deleted. */
		private boolean valid = true;
		
		/** One of how many babies of this record. */
		private int order = 1;
		
		private int of = 1;
		
		private Event(NotificationKind kind, Encounter encounter, String uuid, String first, List<Obs> outcomes) {
			this.kind = kind;
			this.encounter = encounter;
			this.uuid = uuid;
			this.first = first;
			this.outcomes = outcomes;
		}
		
		private String number() {
			return NotificationNumber.of(kind, first);
		}
	}
	
	/** The same decision as for opening the encounter itself. */
	private static Set<String> readable(String[] source) {
		List<String> forms = new ArrayList<String>();
		for (int i = 1; i < source.length; i++) {
			forms.add(uuid("form." + source[i]));
		}
		return EncounterListAccess.readableForms(uuid("encountertype." + source[0]), forms);
	}
	
	@SuppressWarnings("unchecked")
	private List<Encounter> encounters(Patient patient) {
		return session().createQuery("from Encounter e where e.patient = :patient and e.voided = false"
		        + " and e.encounterType.uuid in (:types) order by e.encounterDatetime, e.encounterId")
		        .setParameter("patient", patient).setParameterList("types", Arrays.asList(uuid("encountertype." + DELIVERY[0]),
		            uuid("encountertype." + LATE_BIRTH[0]), uuid("encountertype." + DEATH[0]))).list();
	}
	
	private static List<Event> events(Encounter encounter) {
		List<Event> events = new ArrayList<Event>();
		if (holds(encounter, DEATH)) {
			events.add(new Event(NotificationKind.DEATH, encounter, encounter.getUuid(), encounter.getUuid(),
			        Collections.<Obs> emptyList()));
		}
		if (!holds(encounter, DELIVERY) && !holds(encounter, LATE_BIRTH)) {
			return events;
		}
		List<Obs> babies = new ArrayList<Obs>();
		for (Obs obs : encounter.getObsAtTopLevel(false)) {
			if (asks(obs, "concept.mch.baby-delivered")) {
				babies.add(obs);
			}
		}
		// A corrected group has a new id, so the order is that of the first versions.
		babies.sort(Comparator.comparing(baby -> first(baby).getObsId()));
		for (int i = 0; i < babies.size(); i++) {
			Obs baby = babies.get(i);
			Obs outcome = liveBirth(baby);
			if (outcome != null) {
				Event event = new Event(NotificationKind.BIRTH, encounter, baby.getUuid(), first(baby).getUuid(),
				        Collections.singletonList(outcome));
				event.order = i + 1;
				event.of = babies.size();
				events.add(event);
			}
		}
		return events;
	}
	
	/** What was printed from the records of this patient, and is not among {@code valid}. */
	@SuppressWarnings("unchecked")
	private List<Event> noLongerValid(Patient patient, List<Event> valid) {
		Set<String> known = new HashSet<String>();
		for (Event event : valid) {
			known.add(event.first);
		}
		List<Obs> sources = session().createQuery("select s from Obs s where s.concept.uuid = :source"
		        + " and s.encounter.patient = :patient order by s.obsId").setParameter("source", uuid("concept.national.notification-source"))
		        .setParameter("patient", patient).list();
		List<Event> events = new ArrayList<Event>();
		for (Obs source : sources) {
			Encounter encounter = source.getEncounter();
			boolean death = holds(encounter, DEATH);
			if ((death || holds(encounter, DELIVERY) || holds(encounter, LATE_BIRTH)) && known.add(source.getValueText())) {
				Event event = new Event(death ? NotificationKind.DEATH : NotificationKind.BIRTH, encounter, source.getValueText(),
				        source.getValueText(), death ? Collections.<Obs> emptyList() : outcomes(encounter, source.getValueText()));
				event.valid = false;
				events.add(event);
			}
		}
		return events;
	}
	
	/** Every outcome that this baby ever had. */
	private static List<Obs> outcomes(Encounter encounter, String firstBaby) {
		List<Obs> outcomes = new ArrayList<Obs>();
		for (Obs obs : encounter.getAllFlattenedObs(true)) {
			if (asks(obs, "concept.ciel.birth-outcome") && obs.getObsGroup() != null
			        && first(obs.getObsGroup()).getUuid().equals(firstBaby)) {
				outcomes.add(obs);
			}
		}
		return outcomes;
	}
	
	/** Two records, as when a birth is on the Third Stage form and on Birth Record. Twins are on one record. */
	private static boolean birthsCloseTogether(List<Event> events) {
		for (Event one : events) {
			for (Event other : events) {
				if (one.valid && other.valid && one.kind == NotificationKind.BIRTH && other.kind == NotificationKind.BIRTH
				        && one.encounter.getEncounterId() < other.encounter.getEncounterId()
				        && Math.abs(ChronoUnit.DAYS.between(born(one), born(other))) <= SAME_DELIVERY_DAYS) {
					return true;
				}
			}
		}
		return false;
	}
	
	private static LocalDate born(Event birth) {
		Date day = birth.encounter.getEncounterDatetime();
		for (Obs member : birth.outcomes.get(0).getObsGroup().getGroupMembers()) {
			if (asks(member, "concept.mch.birth-date-of-baby") && member.getValueDatetime() != null) {
				day = member.getValueDatetime();
			}
		}
		return new Timestamp(day.getTime()).toLocalDateTime().toLocalDate();
	}
	
	private static boolean holds(Encounter encounter, String[] source) {
		return encounter.getForm() != null && encounter.getEncounterType().getUuid().equals(uuid("encountertype." + source[0]))
		        && readable(source).contains(encounter.getForm().getUuid());
	}
	
	/** The outcome when it is a live birth and nothing else. */
	private static Obs liveBirth(Obs baby) {
		Obs found = null;
		if (baby.getGroupMembers() != null) {
			for (Obs member : baby.getGroupMembers()) {
				if (asks(member, "concept.ciel.birth-outcome")) {
					if (found != null || member.getValueCoded() == null
					        || !uuid("concept.ciel.liveborn").equals(member.getValueCoded().getUuid())) {
						return null;
					}
					found = member;
				}
			}
		}
		return found;
	}
	
	/** OpenMRS voids a changed observation and saves a new one that names it. */
	private static Obs first(Obs obs) {
		Obs first = obs;
		Set<Obs> seen = new HashSet<Obs>();
		while (first.getPreviousVersion() != null && seen.add(first)) {
			first = first.getPreviousVersion();
		}
		return first;
	}
	
	private static boolean asks(Obs obs, String concept) {
		return obs.getConcept().getUuid().equals(uuid(concept));
	}
	
	/** A birth or death that is a hidden sensitive value is not named, and cannot be printed (ADR 0016). */
	private static boolean removeHidden(List<Event> events) {
		SensitiveSettings settings = SensitiveSettings.read();
		if (!settings.enabled() || events.isEmpty()) {
			return false;
		}
		Set<String> uuids = new HashSet<String>();
		for (Event event : events) {
			uuids.add(event.encounter.getUuid());
			for (Obs outcome : event.outcomes) {
				uuids.add(outcome.getUuid());
			}
		}
		Map<String, Entry> entries = SensitiveRecords.find(uuids, settings.rules());
		return events.removeIf(event -> settings.rules().hidesEverything() || hidden(entries.get(event.encounter.getUuid()))
		        || event.outcomes.stream().anyMatch(outcome -> hidden(entries.get(outcome.getUuid()))));
	}
	
	private static boolean hidden(Entry entry) {
		return entry == null || entry.hidden();
	}
	
	/** Marked as deceased, or an answer <i>Died</i> on a form that this user may open. */
	private boolean diedInChart(Patient patient) {
		if (Boolean.TRUE.equals(patient.getDead())) {
			return true;
		}
		List<Concept> died = new ArrayList<Concept>();
		for (String answer : new String[] { "concept.ciel.deceased", "concept.national.maternal-death" }) {
			Concept concept = concept(answer);
			if (concept != null) {
				died.add(concept);
			}
		}
		// The module guard leaves out what this user may not read.
		return !died.isEmpty() && !Context.getObsService().getObservations(
		    Collections.<org.openmrs.Person> singletonList(patient), null, null, died, null, null, null, 1, null, null, null,
		    false).isEmpty();
	}
	
	// --- prints -----------------------------------------------------------------------------------
	
	private static Map<String, Object> row(Event event, List<Map<String, Object>> prints) {
		Map<String, Object> row = new LinkedHashMap<String, Object>();
		row.put("kind", event.kind.name());
		row.put("valid", event.valid);
		row.put("encounter", event.encounter.getUuid());
		row.put("record", event.uuid);
		row.put("date", event.encounter.getEncounterDatetime());
		row.put("order", event.order);
		row.put("of", event.of);
		// A number belongs to a printed form. Before the first print there is none to quote.
		row.put("number", prints.isEmpty() ? null : event.number());
		row.put("prints", prints);
		return row;
	}
	
	/** Oldest first. A print that somebody voided or corrected still counts, as it was first saved. */
	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> prints(Event event) {
		List<Obs> groups = session().createQuery("select distinct s.obsGroup from Obs s where s.concept.uuid = :source"
		        + " and s.valueText = :first and s.encounter = :encounter").setParameter("source", uuid("concept.national.notification-source"))
		        .setParameter("first", event.first).setParameter("encounter", event.encounter).list();
		Map<Integer, Obs> firsts = new java.util.TreeMap<Integer, Obs>();
		for (Obs group : groups) {
			Obs first = first(group);
			firsts.put(first.getObsId(), first);
		}
		List<Map<String, Object>> prints = new ArrayList<Map<String, Object>>();
		for (Obs group : firsts.values()) {
			Map<String, Object> print = new LinkedHashMap<String, Object>();
			print.put("date", group.getDateCreated());
			print.put("by", name(group.getCreator()));
			print.put("reason", reason(group));
			prints.add(print);
		}
		return prints;
	}
	
	private static String reason(Obs group) {
		for (Obs member : group.getGroupMembers(true)) {
			if (asks(member, "concept.national.notification-reprint-reason")) {
				return first(member).getValueText();
			}
		}
		return null;
	}
	
	private static String name(User user) {
		PersonName name = user.getPersonName();
		return name == null ? user.getUsername() : name.getFullName();
	}
	
	private void save(Event event, String reason) {
		// One in a thousand million, so nobody will meet it. It is refused and not printed twice.
		Long others = (Long) session().createQuery("select count(*) from Obs n, Obs s where n.concept.uuid = :number"
		        + " and n.valueText = :value and s.obsGroup = n.obsGroup and s.concept.uuid = :source and s.valueText <> :first")
		        .setParameter("number", uuid("concept.national.notification-number")).setParameter("value", event.number())
		        .setParameter("source", uuid("concept.national.notification-source")).setParameter("first", event.first)
		        .uniqueResult();
		if (others > 0) {
			throw new IllegalStateException("Another record has this notification number");
		}
		Date now = new Date();
		Obs group = obs(event.encounter, "concept.national.notification-print", null, now);
		session().save(group);
		member(group, "concept.national.notification-number", event.number());
		member(group, "concept.national.notification-source", event.first);
		if (reason != null) {
			member(group, "concept.national.notification-reprint-reason", reason);
		}
		session().flush();
	}
	
	private void member(Obs group, String question, String text) {
		Obs member = obs(group.getEncounter(), question, text, group.getObsDatetime());
		group.addGroupMember(member);
		session().save(member);
	}
	
	private Obs obs(Encounter encounter, String question, String text, Date now) {
		Concept concept = concept(question);
		if (concept == null) {
			throw new IllegalStateException("The concepts for printed notifications are not on this server");
		}
		Obs obs = new Obs(encounter.getPatient(), concept, now, encounter.getLocation());
		obs.setEncounter(encounter);
		obs.setValueText(text);
		obs.setCreator(Context.getAuthenticatedUser());
		obs.setDateCreated(now);
		return obs;
	}
	
	private Concept concept(String name) {
		return (Concept) session().createQuery("from Concept where uuid = :uuid").setParameter("uuid", uuid(name)).uniqueResult();
	}
	
	private Session session() {
		return sessionFactory.getHibernateSessionFactory().getCurrentSession();
	}
	
	private static String uuid(String name) {
		return ContentUuids.get("var." + name + ".uuid");
	}
}
