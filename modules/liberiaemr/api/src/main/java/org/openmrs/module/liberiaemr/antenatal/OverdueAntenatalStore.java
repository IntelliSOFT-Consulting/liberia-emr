/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.antenatal;

import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList.Sql;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterListAccess;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The facility's women with an open pregnancy whose next antenatal contact is overdue
 * (docs/metadata-specs/antenatal-followup.md, section 2). One row for each woman, from her latest antenatal
 * contact. It is due on the return date written at that contact, or on the date agreed at a later follow-up
 * attempt. Nothing is estimated and there is no grace period. It is read from the live tables on every call.
 *
 * <p>The caller must be able to open the contact and the attempts in the chart: see {@link EncounterListAccess}.
 * What takes a woman off the list is read whether or not the caller may open that record, because a delivery
 * the caller cannot see must not show as a missed contact. No clinical answer is read for display.
 */
@Component("liberiaemr.OverdueAntenatalStore")
public class OverdueAntenatalStore {

	public static final int DEFAULT_LIMIT = 20;

	public static final int MAX_LIMIT = 100;

	private static final int BATCH = 1000;

	private static final String CONSULTATION = "var.encountertype.consultation.uuid";

	private static final String ATTEMPT = "var.encountertype.anc-followup-attempt.uuid";

	private static final List<String> CONTACT_TYPES = Arrays.asList("var.encountertype.anc-initial.uuid",
	    "var.encountertype.anc-followup.uuid", "var.encountertype.anc.uuid");

	/** Labour, delivery and postnatal records of the woman: her pregnancy is no longer in antenatal care. */
	private static final List<String> AFTER_PREGNANCY_TYPES = Arrays.asList("var.encountertype.labor-delivery.uuid",
	    "var.encountertype.labour-admission.uuid", "var.encountertype.partograph.uuid", "var.encountertype.delivery.uuid",
	    "var.encountertype.mch-pnc.uuid", "var.encountertype.pnc.uuid");

	/** The results that end the follow-up. */
	private static final Set<String> CLOSING = uuids("concept.mch.anc-transferred-out", "concept.national.lost-to-follow-up",
	    "concept.mch.followup-result-delivered", "concept.mch.followup-result-pregnancy-loss", "concept.ciel.deceased");

	private static final Map<String, String> LABELS = labels();

	@Autowired
	private DbSessionFactory sessionFactory;

	/** The latest antenatal contact of one open pregnancy. */
	private static final class Contact {

		int encounterId;

		int patientId;

		String patientUuid;

		Timestamp time;

		LocalDate date;

		LocalDate due;

		/** At this facility, and the caller may read it. */
		boolean listed;

		Attempt last;

		int attempts;
	}

	private static final class Attempt {

		LocalDate date;

		String method;

		String reached;

		String result;

		LocalDate newDate;
	}

	/**
	 * One page of overdue women, how many there are, and how many open pregnancies have no date to go by.
	 *
	 * @param descending longest overdue first
	 * @throws APIAuthenticationException when the caller may not read antenatal contacts or follow-up attempts
	 * @throws FacilityList.UnknownFacilityException when the facility is not configured
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> list(final boolean descending, final int startIndex, final int limit) {
		if (!Context.isAuthenticated() || !Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS)) {
			throw new APIAuthenticationException("You may not read antenatal records");
		}
		final List<String> forms = sessionFactory.getCurrentSession().doReturningWork(FacilityList::formUuids);
		final Map<String, Set<String>> readable = new HashMap<String, Set<String>>();
		for (String type : contactTypeUuids()) {
			readable.put(type, EncounterListAccess.readableForms(type, forms));
		}
		// General Consultation shares its type with the old antenatal form. Only that form counts here.
		readable.get(ContentUuids.get(CONSULTATION)).retainAll(consultationForms(forms, ModuleAccess.ANC));
		boolean contacts = false;
		for (Set<String> some : readable.values()) {
			contacts |= !some.isEmpty();
		}
		if (!contacts || EncounterListAccess.readableForms(ContentUuids.get(ATTEMPT), forms).isEmpty()) {
			throw new APIAuthenticationException("You may not read antenatal records");
		}
		final boolean phone = Context.hasPrivilege(PrivilegeConstants.GET_PERSONS);
		final String facility = FacilityList.facilityLocationUuid();
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			LocalDate today = LocalDate.now();
			Map<Integer, Contact> open = openPregnancies(connection, forms, readable, facility);
			applyAttempts(connection, open);
			List<Contact> overdue = new ArrayList<Contact>();
			int withoutDate = 0;
			for (Contact contact : open.values()) {
				if (contact.due == null) {
					withoutDate++;
				} else if (contact.due.isBefore(today)) {
					overdue.add(contact);
				}
			}
			Comparator<Contact> byDue = Comparator.comparing(contact -> contact.due);
			overdue.sort((descending ? byDue : byDue.reversed()).thenComparing(contact -> contact.encounterId));
			int from = Math.min(startIndex, overdue.size());
			List<Contact> page = overdue.subList(from, Math.min(overdue.size(), from + limit));
			Map<String, Object> result = new LinkedHashMap<String, Object>();
			result.put("totalCount", (long) overdue.size());
			result.put("withoutDate", (long) withoutDate);
			result.put("attemptForm", attemptForm(connection));
			result.put("startIndex", startIndex);
			result.put("limit", limit);
			result.put("results", rows(connection, page, phone, today));
			return result;
		});
	}

	// --- the open pregnancies ---------------------------------------------------------------------

	private static List<String> contactTypeUuids() {
		List<String> types = new ArrayList<String>();
		for (String variable : CONTACT_TYPES) {
			types.add(ContentUuids.get(variable));
		}
		types.add(ContentUuids.get(CONSULTATION));
		return types;
	}

	/** The forms that this module owns on the shared Consultation type, from the access model. */
	private static Set<String> consultationForms(List<String> forms, ModuleAccess module) {
		String type = ContentUuids.get(CONSULTATION);
		ModuleRecordClassifier classifier = new ModuleRecordClassifier();
		Set<String> owned = new LinkedHashSet<String>();
		for (String form : forms) {
			if (form != null && classifier.assessEncounterIdentity(form, type, type).module == module) {
				owned.add(form);
			}
		}
		return owned;
	}

	/** Encounters of these types, or with one of these forms on the shared Consultation type. */
	private static Sql recordedAs(Connection connection, String alias, List<String> types, Set<String> forms)
	        throws SQLException {
		List<Integer> ids = new ArrayList<Integer>();
		for (String variable : types) {
			Integer id = FacilityList.id(connection, "SELECT encounter_type_id FROM encounter_type WHERE uuid = ?", variable);
			ids.add(id == null ? Integer.valueOf(-1) : id);
		}
		Sql sql = new Sql().add("(").addIn(alias + ".encounter_type", ids);
		List<Integer> formIds = new ArrayList<Integer>();
		if (!forms.isEmpty()) {
			try (PreparedStatement s = new Sql().addIn("SELECT form_id FROM form WHERE uuid", forms).prepare(connection);
			        ResultSet rs = s.executeQuery()) {
				while (rs.next()) {
					formIds.add(rs.getInt(1));
				}
			}
		}
		if (!formIds.isEmpty()) {
			sql.addIn(" OR " + alias + ".form_id", formIds);
		}
		return sql.add(")");
	}

	/**
	 * By patient: the latest contact of each woman whose pregnancy is still open, if the caller may read it. The
	 * contacts, the later records and the enrolments are each read once and compared here. One statement with a
	 * subquery for each contact took seconds on a large database.
	 */
	private static Map<Integer, Contact> openPregnancies(Connection connection, List<String> forms,
	        Map<String, Set<String>> readable, String facility) throws SQLException {
		Set<Integer> locations = FacilityList.locations(connection, facility);
		Map<Integer, Contact> open = latestContacts(connection, consultationForms(forms, ModuleAccess.ANC), readable, locations);
		removeEndedPregnancies(connection, consultationForms(forms, ModuleAccess.PNC), open);
		removeCompletedEnrolments(connection, open);
		readClientAndReturnDate(connection, open);
		return open;
	}

	/**
	 * A later contact counts wherever it was recorded: the woman then belongs to that facility's list. One with no
	 * location was still recorded on this server, so it is listed here.
	 */
	private static Map<Integer, Contact> latestContacts(Connection connection, Set<String> contactForms,
	        Map<String, Set<String>> readable, Set<Integer> locations) throws SQLException {
		Map<Integer, String> types = uuidsById(connection, "SELECT encounter_type_id, uuid FROM encounter_type");
		Map<Integer, String> forms = uuidsById(connection, "SELECT form_id, uuid FROM form");
		Map<Integer, Contact> latest = new HashMap<Integer, Contact>();
		Sql sql = new Sql().add("SELECT e.encounter_id, e.patient_id, e.encounter_datetime, e.encounter_type, e.form_id,"
		        + " e.location_id FROM encounter e WHERE e.voided = 0 AND ")
		        .add(recordedAs(connection, "e", CONTACT_TYPES, contactForms));
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Contact contact = new Contact();
				contact.encounterId = rs.getInt(1);
				contact.patientId = rs.getInt(2);
				contact.time = rs.getTimestamp(3);
				Contact known = latest.get(contact.patientId);
				int later = known == null ? 1 : contact.time.compareTo(known.time);
				if (later < 0 || (later == 0 && contact.encounterId < known.encounterId)) {
					continue;
				}
				contact.date = contact.time.toLocalDateTime().toLocalDate();
				Set<String> readableForms = readable.get(types.get(rs.getInt(4)));
				int form = rs.getInt(5);
				String formUuid = rs.wasNull() ? null : forms.get(form);
				int location = rs.getInt(6);
				contact.listed = (rs.wasNull() || locations.contains(location)) && readableForms != null
				        && readableForms.contains(formUuid);
				latest.put(contact.patientId, contact);
			}
		}
		latest.values().removeIf(contact -> !contact.listed);
		return latest;
	}

	/** By the day: labour can start on the day of a contact, and many forms save a date without a time. */
	private static void removeEndedPregnancies(Connection connection, Set<String> postnatalForms, Map<Integer, Contact> open)
	        throws SQLException {
		Sql sql = new Sql().add("SELECT e.patient_id, e.encounter_datetime FROM encounter e WHERE e.voided = 0 AND ")
		        .add(recordedAs(connection, "e", AFTER_PREGNANCY_TYPES, postnatalForms));
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Contact contact = open.get(rs.getInt(1));
				if (contact != null && !date(rs, 2).isBefore(contact.date)) {
					open.remove(contact.patientId);
				}
			}
		}
	}

	/** Another enrolment that is still open keeps her on the list: completing a duplicate is not an outcome. */
	private static void removeCompletedEnrolments(Connection connection, Map<Integer, Contact> open) throws SQLException {
		Integer program = FacilityList.id(connection, "SELECT program_id FROM program WHERE uuid = ?", "var.program.anc.uuid");
		if (program == null) {
			return;
		}
		Set<Integer> completed = new HashSet<Integer>();
		Set<Integer> enrolled = new HashSet<Integer>();
		try (PreparedStatement s = new Sql().add("SELECT patient_id, date_completed FROM patient_program"
		        + " WHERE voided = 0 AND program_id = ?", program).prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Contact contact = open.get(rs.getInt(1));
				LocalDate end = date(rs, 2);
				if (contact == null) {
					continue;
				}
				if (end == null) {
					enrolled.add(contact.patientId);
				} else if (!end.isBefore(contact.date)) {
					completed.add(contact.patientId);
				}
			}
		}
		completed.removeAll(enrolled);
		open.keySet().removeAll(completed);
	}

	/** A voided or merged record is left out. Merging moves its contacts to the record that is kept. */
	private static void readClientAndReturnDate(Connection connection, Map<Integer, Contact> open) throws SQLException {
		List<Integer> dates = Arrays.asList(FacilityList.concept(connection, "var.concept.ciel.return-visit-date.uuid"),
		    FacilityList.concept(connection, "var.concept.national.scheduled-date-for-next-anc-visit.uuid"));
		List<Integer> encounters = new ArrayList<Integer>();
		for (Contact contact : open.values()) {
			encounters.add(contact.encounterId);
		}
		for (int from = 0; from < encounters.size(); from += BATCH) {
			Sql sql = new Sql().add("SELECT e.patient_id, per.uuid, o.value_datetime FROM encounter e"
			        + " JOIN patient p ON p.patient_id = e.patient_id AND p.voided = 0"
			        + " JOIN person per ON per.person_id = e.patient_id AND per.voided = 0 AND per.dead = 0"
			        + " LEFT JOIN obs o ON o.encounter_id = e.encounter_id AND o.voided = 0")
			        .addIn(" AND o.concept_id", dates)
			        .addIn(" WHERE e.encounter_id", encounters.subList(from, Math.min(encounters.size(), from + BATCH)))
			        .add(" ORDER BY o.obs_id");
			try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
				while (rs.next()) {
					Contact contact = open.get(rs.getInt(1));
					contact.patientUuid = rs.getString(2);
					LocalDate due = date(rs, 3);
					contact.due = due == null ? contact.due : due;
				}
			}
		}
		open.values().removeIf(contact -> contact.patientUuid == null);
	}

	private static Map<Integer, String> uuidsById(Connection connection, String sql) throws SQLException {
		Map<Integer, String> uuids = new HashMap<Integer, String>();
		try (PreparedStatement s = connection.prepareStatement(sql); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				uuids.put(rs.getInt(1), rs.getString(2));
			}
		}
		return uuids;
	}

	// --- the follow-up attempts -------------------------------------------------------------------

	/**
	 * Only attempts made after the day of the latest contact count, so a woman who comes back starts again. The
	 * latest attempt says whether the follow-up is closed. The latest agreed date replaces the return date.
	 */
	private static void applyAttempts(Connection connection, Map<Integer, Contact> open) throws SQLException {
		Integer type = FacilityList.id(connection, "SELECT encounter_type_id FROM encounter_type WHERE uuid = ?", ATTEMPT);
		if (type == null || open.isEmpty()) {
			return;
		}
		Sql sql = new Sql().add("SELECT a.patient_id, CAST(a.encounter_datetime AS DATE) AS attempt_date, ")
		        .add(answer(connection, "var.concept.mch.followup-method.uuid")).add(" AS method, ")
		        .add(answer(connection, "var.concept.mch.followup-reached.uuid")).add(" AS reached, ")
		        .add(answer(connection, "var.concept.mch.followup-result.uuid")).add(" AS result, "
		                + "(SELECT MAX(o.value_datetime) FROM obs o WHERE o.encounter_id = a.encounter_id AND o.voided = 0"
		                + " AND o.concept_id = ?) AS new_date FROM encounter a WHERE a.voided = 0 AND a.encounter_type = ?"
		                + " ORDER BY attempt_date, a.encounter_id",
		            FacilityList.concept(connection, "var.concept.ciel.return-visit-date.uuid"), type);
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Contact contact = open.get(rs.getInt("patient_id"));
				LocalDate made = date(rs, 2);
				if (contact == null || !made.isAfter(contact.date)) {
					continue;
				}
				Attempt attempt = new Attempt();
				attempt.date = made;
				attempt.method = rs.getString("method");
				attempt.reached = rs.getString("reached");
				attempt.result = rs.getString("result");
				attempt.newDate = date(rs, 6);
				contact.last = attempt;
				contact.attempts++;
				if (attempt.newDate != null) {
					contact.due = attempt.newDate;
				}
			}
		}
		open.values().removeIf(contact -> contact.last != null && CLOSING.contains(contact.last.result));
	}

	private static Sql answer(Connection connection, String question) throws SQLException {
		return new Sql().add("(SELECT MAX(c.uuid) FROM obs o JOIN concept c ON c.concept_id = o.value_coded"
		        + " WHERE o.encounter_id = a.encounter_id AND o.voided = 0 AND o.concept_id = ?)",
		    FacilityList.concept(connection, question));
	}

	// --- the page ---------------------------------------------------------------------------------

	private static List<Map<String, Object>> rows(Connection connection, List<Contact> page, boolean phone, LocalDate today)
	        throws SQLException {
		if (page.isEmpty()) {
			return Collections.emptyList();
		}
		Map<Integer, Map<String, Object>> rows = new LinkedHashMap<Integer, Map<String, Object>>();
		for (Contact contact : page) {
			Map<String, Object> row = new LinkedHashMap<String, Object>();
			row.put("patientUuid", contact.patientUuid);
			row.put("name", "");
			row.put("identifier", null);
			row.put("phone", null);
			row.put("dueDate", contact.due.toString());
			row.put("daysOverdue", ChronoUnit.DAYS.between(contact.due, today));
			row.put("lastContactDate", contact.date.toString());
			row.put("attempts", contact.attempts);
			Map<String, Object> last = null;
			if (contact.last != null) {
				last = new LinkedHashMap<String, Object>();
				last.put("date", contact.last.date.toString());
				last.put("method", LABELS.get(contact.last.method));
				last.put("reached", contact.last.reached == null ? null
				        : contact.last.reached.equals(ContentUuids.get("var.concept.ciel.yes.uuid")));
				last.put("result", LABELS.get(contact.last.result));
			}
			row.put("lastAttempt", last);
			rows.put(contact.patientId, row);
		}
		// The first row of each woman is the one to show.
		Sql names = new Sql().add("SELECT n.person_id, n.given_name, n.middle_name, n.family_name FROM person_name n"
		        + " WHERE n.voided = 0").addIn(" AND n.person_id", rows.keySet())
		        .add(" ORDER BY n.preferred DESC, n.person_name_id");
		Set<Integer> named = new HashSet<Integer>();
		try (PreparedStatement s = names.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				if (named.add(rs.getInt(1))) {
					rows.get(rs.getInt(1)).put("name", StringUtils.normalizeSpace(StringUtils.join(
					    new String[] { rs.getString(2), rs.getString(3), rs.getString(4) }, " ")));
				}
			}
		}
		first(connection, rows, "identifier", new Sql().add("SELECT i.patient_id, i.identifier FROM patient_identifier i"
		        + " WHERE i.voided = 0").addIn(" AND i.patient_id", rows.keySet())
		        .add(" ORDER BY i.preferred DESC, i.patient_identifier_id"));
		if (phone) {
			first(connection, rows, "phone", new Sql().add("SELECT a.person_id, a.value FROM person_attribute a"
			        + " JOIN person_attribute_type t ON t.person_attribute_type_id = a.person_attribute_type_id AND t.uuid = ?"
			        + " WHERE a.voided = 0", ContentUuids.get("var.personattributetypes.telephone-number.uuid"))
			        .addIn(" AND a.person_id", rows.keySet()).add(" ORDER BY a.person_attribute_id DESC"));
		}
		return new ArrayList<Map<String, Object>>(rows.values());
	}

	private static void first(Connection connection, Map<Integer, Map<String, Object>> rows, String key, Sql sql)
	        throws SQLException {
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Map<String, Object> row = rows.get(rs.getInt(1));
				if (row.get(key) == null) {
					row.put(key, StringUtils.trimToNull(rs.getString(2)));
				}
			}
		}
	}

	/** The page opens this form. Null when this server does not offer it. */
	private static Map<String, Object> attemptForm(Connection connection) throws SQLException {
		try (PreparedStatement s = new Sql().add("SELECT uuid, name FROM form WHERE retired = 0 AND published = 1 AND uuid = ?",
		    ContentUuids.get("var.form.anc-followup-attempt.uuid")).prepare(connection); ResultSet rs = s.executeQuery()) {
			if (!rs.next()) {
				return null;
			}
			Map<String, Object> form = new LinkedHashMap<String, Object>();
			form.put("uuid", rs.getString(1));
			form.put("name", rs.getString(2));
			return form;
		}
	}

	private static LocalDate date(ResultSet rs, int column) throws SQLException {
		Date value = rs.getDate(column);
		return value == null ? null : value.toLocalDate();
	}

	private static Set<String> uuids(String... names) {
		Set<String> uuids = new HashSet<String>();
		for (String name : names) {
			uuids.add(ContentUuids.get("var." + name + ".uuid"));
		}
		return uuids;
	}

	/** The words the page translates. A closing result never reaches it. */
	private static Map<String, String> labels() {
		Map<String, String> labels = new HashMap<String, String>();
		labels.put(ContentUuids.get("var.concept.mch.followup-method-phone.uuid"), "PHONE");
		labels.put(ContentUuids.get("var.concept.mch.followup-method-home-visit.uuid"), "HOME_VISIT");
		labels.put(ContentUuids.get("var.concept.mch.followup-method-message.uuid"), "MESSAGE");
		labels.put(ContentUuids.get("var.concept.mch.followup-result-rebooked.uuid"), "REBOOKED");
		labels.put(ContentUuids.get("var.concept.mch.followup-result-handed-over.uuid"), "HANDED_OVER");
		labels.put(ContentUuids.get("var.concept.mch.followup-result-try-again.uuid"), "TRY_AGAIN");
		return labels;
	}
}
