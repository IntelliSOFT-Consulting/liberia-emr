/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.reminders;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.antenatal.OverdueAntenatalStore;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList.Sql;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess;

/**
 * Whether a record says that a visit has lost its purpose, although the appointment is still Scheduled:
 * docs/metadata-specs/appointments.md, sections 3.1 and 5.2. A family must not be reminded or called after a death or the
 * loss of a pregnancy, so it is enough that one record says so, whoever wrote it. A record that was made by mistake is
 * voided, and then no longer counts. The reminders and {@link AppointmentCleanup} both read the records here.
 */
final class ReminderOutcomes {

	static final String ANTENATAL_CARE = "var.appointmentservicedefinitions.antenatal-care.uuid";

	/** Every form that records a death uses the first as its answer. So do the programmes, as a state. */
	private static final List<String> DEATH = Arrays.asList("var.concept.ciel.deceased.uuid",
	    "var.concept.national.maternal-death.uuid");

	/** Any answer to these is a death. */
	private static final List<String> CAUSE_OF_DEATH = Arrays.asList("var.concept.national.cause-of-death.uuid",
	    "var.concept.cause-of-death.uuid");

	private static final List<String> PREGNANCY_OVER = Arrays.asList("var.concept.mch.followup-result-delivered.uuid",
	    "var.concept.mch.followup-result-pregnancy-loss.uuid");

	/** These end the follow-up and not the pregnancy: a later booking means that she came back. */
	private static final List<String> FOLLOW_UP_OVER = Arrays.asList("var.concept.mch.anc-transferred-out.uuid",
	    "var.concept.national.lost-to-follow-up.uuid");

	/** FOLLOW_UP_OVER: no reminder, but nothing is cancelled for it. */
	private enum Kind {
		DEATH, PREGNANCY_OVER, FOLLOW_UP_OVER
	}

	/** One record. */
	private static final class Outcome {

		final Kind kind;

		/** By the day, as in the list of overdue contacts: many forms save a date without a time. Null for a death. */
		final LocalDate day;

		/** When it was entered for this client, which can be long after the day. */
		final Timestamp recorded;

		Outcome(Kind kind, Timestamp day, Timestamp recorded) {
			this.kind = kind;
			this.day = day == null ? null : day.toLocalDateTime().toLocalDate();
			this.recorded = recorded;
		}
	}

	/** What the records say about one client. */
	static final class Client {

		private final List<Outcome> outcomes = new ArrayList<Outcome>();

		private LocalDate lastAntenatalVisit;

		/** At any time: a date can be wrong, and nobody comes back from this. */
		boolean died(Predicate<Timestamp> recorded) {
			return has(Kind.DEATH, LocalDate.MIN, recorded);
		}

		/**
		 * For a reminder, where silence is the safe mistake. Since the last antenatal visit or since the booking,
		 * whichever is earlier. What ended an earlier pregnancy is normally before both.
		 */
		private boolean pregnancyMayBeOver(Date booked) {
			LocalDate since = day(booked);
			if (lastAntenatalVisit != null && lastAntenatalVisit.isBefore(since)) {
				since = lastAntenatalVisit;
			}
			return has(Kind.PREGNANCY_OVER, since, recorded -> true) || has(Kind.FOLLOW_UP_OVER, day(booked), recorded -> true);
		}

		/**
		 * For cancelling, where the safe mistake is to do nothing: a pregnant woman must not drop off the list. It must
		 * have ended on or after the day of the booking, and with no antenatal visit on a later day. What ended before
		 * the booking can be an earlier pregnancy that was entered late.
		 */
		boolean pregnancyEndedAfter(Date booked, Predicate<Timestamp> recorded) {
			LocalDate since = day(booked);
			if (lastAntenatalVisit != null && lastAntenatalVisit.isAfter(since)) {
				since = lastAntenatalVisit;
			}
			return has(Kind.PREGNANCY_OVER, since, recorded);
		}

		private boolean has(Kind kind, LocalDate since, Predicate<Timestamp> recorded) {
			for (Outcome outcome : outcomes) {
				if (outcome.kind == kind && (outcome.day == null || !outcome.day.isBefore(since))
				        && recorded.test(outcome.recorded)) {
					return true;
				}
			}
			return false;
		}
	}

	private ReminderOutcomes() {
	}

	static boolean isAntenatal(String serviceUuid) {
		return ContentUuids.get(ANTENATAL_CARE).equals(serviceUuid);
	}

	static boolean careEnded(Patient patient, Appointment appointment) {
		final Integer id = patient.getPatientId();
		if (id == null) {
			// Not saved, so there is no record.
			return false;
		}
		final boolean antenatal = isAntenatal(appointment.getService().getUuid());
		final Date booked = appointment.getDateCreated();
		if (antenatal && booked == null) {
			throw new IllegalStateException("The appointment does not say when it was booked");
		}
		Client client = Context.getRegisteredComponent("dbSessionFactory", DbSessionFactory.class).getCurrentSession()
		        .doReturningWork(connection -> read(connection, Collections.singleton(id)).get(id));
		return client.died(recorded -> true)
		        || (antenatal && client.pregnancyMayBeOver(booked));
	}

	/** @return an entry for each client, by patient id. Each table is read once, by the index on the client. */
	static Map<Integer, Client> read(Connection connection, Collection<Integer> clients) throws SQLException {
		Map<Integer, Client> found = new HashMap<Integer, Client>();
		for (Integer client : clients) {
			found.put(client, new Client());
		}
		if (!found.isEmpty()) {
			readDeceased(connection, found);
			readAnswers(connection, found);
			readEncounters(connection, found);
			readProgrammes(connection, found);
		}
		return found;
	}

	/** Marked as deceased in registration. The last change of the person is the best there is for when that was. */
	private static void readDeceased(Connection connection, Map<Integer, Client> clients) throws SQLException {
		Sql sql = new Sql().add("SELECT p.person_id, COALESCE(p.date_changed, p.date_created) FROM person p WHERE p.dead = 1")
		        .addIn(" AND p.person_id", clients.keySet());
		try (PreparedStatement select = sql.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				add(clients, row.getInt(1), Kind.DEATH, null, row.getTimestamp(2));
			}
		}
	}

	private static void readAnswers(Connection connection, Map<Integer, Client> clients) throws SQLException {
		Answers answers = new Answers(connection);
		List<Integer> values = new ArrayList<Integer>(answers.death);
		values.addAll(answers.pregnancyOver);
		values.addAll(answers.followUpOver);
		List<Integer> questions = new ArrayList<Integer>(answers.causeOfDeath);
		questions.add(answers.birthOutcome);
		Sql sql = new Sql().add("SELECT o.person_id, o.concept_id, o.value_coded, o.obs_datetime, o.date_created,"
		        + " o.previous_version, (SELECT MAX(d.value_datetime) FROM obs d WHERE d.obs_group_id = o.obs_group_id"
		        + " AND d.voided = 0 AND d.concept_id = ?) FROM obs o WHERE o.voided = 0", answers.birthDate).addIn(" AND o.person_id", clients.keySet())
		        .addIn(" AND (o.value_coded", values).addIn(" OR o.concept_id", questions).add(")");
		try (PreparedStatement select = sql.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				int client = row.getInt(1);
				// A birth can be recorded long after it happened (Birth Record), for a woman who is pregnant again.
				Timestamp born = answers.birthOutcome.equals(row.getInt(2)) ? row.getTimestamp(7) : null;
				Timestamp day = born == null ? row.getTimestamp(4) : born;
				for (Kind kind : answers.kinds(row.getInt(2), row.getInt(3))) {
					add(clients, client, kind, kind == Kind.DEATH ? null : day,
					    firstRecorded(connection, answers, kind, client, row.getTimestamp(5), row.getInt(6)));
				}
			}
		}
	}

	/** The concepts that the forms answer with. */
	private static final class Answers {

		final List<Integer> death;

		final List<Integer> causeOfDeath;

		final List<Integer> pregnancyOver;

		final List<Integer> followUpOver;

		final Integer birthOutcome;

		/** In the group of the same baby. */
		final Integer birthDate;

		final Integer followUpResult;

		Answers(Connection connection) throws SQLException {
			death = concepts(connection, DEATH);
			causeOfDeath = concepts(connection, CAUSE_OF_DEATH);
			pregnancyOver = concepts(connection, PREGNANCY_OVER);
			followUpOver = concepts(connection, FOLLOW_UP_OVER);
			birthOutcome = FacilityList.concept(connection, "var.concept.ciel.birth-outcome.uuid");
			birthDate = FacilityList.concept(connection, "var.concept.mch.birth-date-of-baby.uuid");
			followUpResult = FacilityList.concept(connection, "var.concept.mch.followup-result.uuid");
		}

		List<Kind> kinds(Integer question, Integer value) {
			List<Kind> kinds = new ArrayList<Kind>();
			if (death.contains(value) || causeOfDeath.contains(question)) {
				kinds.add(Kind.DEATH);
			}
			if (pregnancyOver.contains(value) || birthOutcome.equals(question)) {
				kinds.add(Kind.PREGNANCY_OVER);
			}
			if (followUpOver.contains(value) && followUpResult.equals(question)) {
				kinds.add(Kind.FOLLOW_UP_OVER);
			}
			return kinds;
		}
	}

	/**
	 * Editing an answer, for example its date, saves it anew. The first version that says the same counts, so that a small
	 * correction is not a new outcome. Merging two records also saves it anew, for the other person: that is new there.
	 */
	private static Timestamp firstRecorded(Connection connection, Answers answers, Kind kind, int client, Timestamp recorded,
	        int previous) throws SQLException {
		while (previous != 0) {
			try (PreparedStatement select = new Sql().add("SELECT o.concept_id, o.value_coded, o.date_created,"
			        + " o.previous_version FROM obs o WHERE o.obs_id = ? AND o.person_id = ?", previous, client)
			        .prepare(connection); ResultSet row = select.executeQuery()) {
				if (!row.next() || !answers.kinds(row.getInt(1), row.getInt(2)).contains(kind)) {
					return recorded;
				}
				recorded = row.getTimestamp(3);
				previous = row.getInt(4);
			}
		}
		return recorded;
	}

	private static void readEncounters(Connection connection, Map<Integer, Client> clients) throws SQLException {
		List<String> forms = FacilityList.formUuids(connection);
		Sql visits = new Sql().add("SELECT e.patient_id, MAX(e.encounter_datetime) FROM encounter e WHERE e.voided = 0")
		        .addIn(" AND e.patient_id", clients.keySet()).add(" AND ").add(OverdueAntenatalStore.recordedAs(connection, "e",
		            OverdueAntenatalStore.CONTACT_TYPES, OverdueAntenatalStore.consultationForms(forms, ModuleAccess.ANC)))
		        .add(" GROUP BY e.patient_id");
		try (PreparedStatement select = visits.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				clients.get(row.getInt(1)).lastAntenatalVisit = row.getTimestamp(2).toLocalDateTime().toLocalDate();
			}
		}
		// The Death Notification form (LE-709) is itself the record of a death.
		Sql deaths = new Sql().add("SELECT e.patient_id, e.date_created FROM encounter e JOIN encounter_type t"
		        + " ON t.encounter_type_id = e.encounter_type WHERE e.voided = 0 AND t.uuid = ?",
		    ContentUuids.get("var.encountertype.death-notification.uuid")).addIn(" AND e.patient_id", clients.keySet());
		try (PreparedStatement select = deaths.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				add(clients, row.getInt(1), Kind.DEATH, null, row.getTimestamp(2));
			}
		}
		Sql later = new Sql().add("SELECT e.patient_id, e.encounter_datetime, e.date_created FROM encounter e"
		        + " WHERE e.voided = 0").addIn(" AND e.patient_id", clients.keySet()).add(" AND ")
		        .add(OverdueAntenatalStore.recordedAs(connection, "e", OverdueAntenatalStore.AFTER_PREGNANCY_TYPES,
		            OverdueAntenatalStore.consultationForms(forms, ModuleAccess.PNC)));
		try (PreparedStatement select = later.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				add(clients, row.getInt(1), Kind.PREGNANCY_OVER, row.getTimestamp(2), row.getTimestamp(3));
			}
		}
	}

	/**
	 * Completing an antenatal enrolment ends the follow-up. It does not say that the pregnancy is over: staff also
	 * complete one that was left open from an earlier pregnancy, before or after they open the new one.
	 */
	private static void readProgrammes(Connection connection, Map<Integer, Client> clients) throws SQLException {
		List<Integer> death = concepts(connection, DEATH);
		int antenatal = program(connection, "var.program.anc.uuid");
		List<Integer> later = Arrays.asList(program(connection, "var.program.labour-delivery.uuid"),
		    program(connection, "var.program.pnc.uuid"));
		Sql enrolments = new Sql().add("SELECT p.patient_id, p.program_id, p.outcome_concept_id, p.date_enrolled,"
		        + " p.date_completed, p.date_created, COALESCE(p.date_changed, p.date_created) FROM patient_program p"
		        + " WHERE p.voided = 0").addIn(" AND p.patient_id", clients.keySet());
		Map<Integer, List<Timestamp[]>> followedUp = new HashMap<Integer, List<Timestamp[]>>();
		try (PreparedStatement select = enrolments.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				int client = row.getInt(1);
				int program = row.getInt(2);
				if (death.contains(row.getInt(3))) {
					add(clients, client, Kind.DEATH, null, row.getTimestamp(7));
				}
				if (program == antenatal) {
					followedUp.computeIfAbsent(client, key -> new ArrayList<Timestamp[]>())
					        .add(new Timestamp[] { row.getTimestamp(4), row.getTimestamp(5), row.getTimestamp(7) });
				}
				if (later.contains(program) && row.getTimestamp(4) != null) {
					add(clients, client, Kind.PREGNANCY_OVER, row.getTimestamp(4), row.getTimestamp(6));
				}
			}
		}
		for (Map.Entry<Integer, List<Timestamp[]>> client : followedUp.entrySet()) {
			for (Timestamp[] enrolment : client.getValue()) {
				if (enrolment[1] != null && !isFollowedByAnother(enrolment, client.getValue())) {
					add(clients, client.getKey(), Kind.FOLLOW_UP_OVER, enrolment[1], enrolment[2]);
				}
			}
		}
		Sql states = new Sql().add("SELECT p.patient_id, s.date_created FROM patient_program p JOIN patient_state s"
		        + " ON s.patient_program_id = p.patient_program_id AND s.voided = 0 JOIN program_workflow_state w"
		        + " ON w.program_workflow_state_id = s.state WHERE p.voided = 0").addIn(" AND p.patient_id", clients.keySet())
		        .addIn(" AND w.concept_id", death);
		try (PreparedStatement select = states.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				add(clients, row.getInt(1), Kind.DEATH, null, row.getTimestamp(2));
			}
		}
	}

	/** @param enrolment when she was enrolled, and when it was completed or null */
	private static boolean isFollowedByAnother(Timestamp[] enrolment, List<Timestamp[]> all) {
		for (Timestamp[] other : all) {
			if (other[1] == null || (other[0] != null && enrolment[0] != null && other[0].after(enrolment[0]))) {
				return true;
			}
		}
		return false;
	}

	private static void add(Map<Integer, Client> clients, int client, Kind kind, Timestamp day, Timestamp recorded) {
		clients.get(client).outcomes.add(new Outcome(kind, day, recorded));
	}

	private static LocalDate day(Date time) {
		return new Timestamp(time.getTime()).toLocalDateTime().toLocalDate();
	}

	private static int program(Connection connection, String variable) throws SQLException {
		Integer id = FacilityList.id(connection, "SELECT program_id FROM program WHERE uuid = ?", variable);
		return id == null ? -1 : id;
	}

	/** A concept that this server does not hold is in no record. */
	private static List<Integer> concepts(Connection connection, List<String> variables) throws SQLException {
		List<Integer> ids = new ArrayList<Integer>();
		for (String variable : variables) {
			ids.add(FacilityList.concept(connection, variable));
		}
		return ids;
	}
}
