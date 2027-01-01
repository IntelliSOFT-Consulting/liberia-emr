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
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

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
 * Whether a record says that the visit has lost its purpose, although the client is not marked as deceased and the
 * appointment is still Scheduled: docs/metadata-specs/appointments.md, section 5.2. A family must not get a reminder
 * after a death or the loss of a pregnancy, so it is enough that one record says so, whoever wrote it. A record that
 * was made by mistake is voided, and then no longer counts.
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

	private ReminderOutcomes() {
	}

	static boolean careEnded(Patient patient, Appointment appointment) {
		final Integer client = patient.getPatientId();
		if (client == null) {
			// Not saved, so there is no record.
			return false;
		}
		final boolean antenatal = ContentUuids.get(ANTENATAL_CARE).equals(appointment.getService().getUuid());
		final Date booked = appointment.getDateCreated();
		if (antenatal && booked == null) {
			throw new IllegalStateException("The appointment does not say when it was booked");
		}
		return Context.getRegisteredComponent("dbSessionFactory", DbSessionFactory.class).getCurrentSession()
		        .doReturningWork(connection -> died(connection, client)
		                || (antenatal && pregnancyOver(connection, client, booked)));
	}

	/** At any time: a date can be wrong, and nobody comes back from this. */
	private static boolean died(Connection connection, int client) throws SQLException {
		List<Integer> death = concepts(connection, DEATH);
		return exists(connection, new Sql().add("SELECT 1 FROM obs o WHERE o.voided = 0 AND o.person_id = ? AND (", client)
		        .addIn("o.value_coded", death).addIn(" OR o.concept_id", concepts(connection, CAUSE_OF_DEATH)).add(")"))
		        || exists(connection, new Sql().add("SELECT 1 FROM patient_program p WHERE p.voided = 0 AND p.patient_id = ?",
		            client).addIn(" AND p.outcome_concept_id", death))
		        || exists(connection, new Sql().add("SELECT 1 FROM patient_program p JOIN patient_state s"
		                + " ON s.patient_program_id = p.patient_program_id AND s.voided = 0 JOIN program_workflow_state w"
		                + " ON w.program_workflow_state_id = s.state WHERE p.voided = 0 AND p.patient_id = ?", client)
		                .addIn(" AND w.concept_id", death));
	}

	/**
	 * Since the last antenatal visit or since the booking, whichever is earlier. By the day, as in the list of overdue
	 * contacts: many forms save a date without a time. What ended an earlier pregnancy is before both.
	 */
	private static boolean pregnancyOver(Connection connection, int client, Date booked) throws SQLException {
		List<String> forms = FacilityList.formUuids(connection);
		Timestamp bookedDay = startOfDay(new Timestamp(booked.getTime()).toLocalDateTime());
		Timestamp since = bookedDay;
		Sql visits = new Sql().add("SELECT MAX(e.encounter_datetime) FROM encounter e WHERE e.voided = 0 AND e.patient_id = ?"
		        + " AND ", client).add(OverdueAntenatalStore.recordedAs(connection, "e", OverdueAntenatalStore.CONTACT_TYPES,
		            OverdueAntenatalStore.consultationForms(forms, ModuleAccess.ANC)));
		try (PreparedStatement select = visits.prepare(connection); ResultSet found = select.executeQuery()) {
			if (found.next() && found.getTimestamp(1) != null) {
				Timestamp visit = startOfDay(found.getTimestamp(1).toLocalDateTime());
				since = visit.before(bookedDay) ? visit : bookedDay;
			}
		}
		int antenatal = program(connection, "var.program.anc.uuid");
		List<Integer> later = Arrays.asList(program(connection, "var.program.labour-delivery.uuid"),
		    program(connection, "var.program.pnc.uuid"));
		return exists(connection, new Sql().add("SELECT 1 FROM encounter e WHERE e.voided = 0 AND e.patient_id = ?"
		        + " AND e.encounter_datetime >= ? AND ", client, since).add(OverdueAntenatalStore.recordedAs(connection, "e",
		            OverdueAntenatalStore.AFTER_PREGNANCY_TYPES,
		            OverdueAntenatalStore.consultationForms(forms, ModuleAccess.PNC))))
		        || exists(connection, answered(client, since).addIn(" AND (o.value_coded", concepts(connection,
		            PREGNANCY_OVER)).addIn(" OR o.concept_id", concepts(connection, Arrays.asList(
		                "var.concept.ciel.birth-outcome.uuid"))).add(")"))
		        || exists(connection, answered(client, bookedDay).addIn(" AND o.value_coded", concepts(connection,
		            FOLLOW_UP_OVER)).add(" AND o.concept_id = ?", FacilityList.concept(connection,
		                "var.concept.mch.followup-result.uuid")))
		        || exists(connection, new Sql().add("SELECT 1 FROM patient_program p WHERE p.voided = 0 AND p.patient_id = ?"
		                + " AND ((p.program_id = ? AND p.date_completed >= ?) OR (p.date_enrolled >= ?", client, antenatal, since,
		            since).addIn(" AND p.program_id", later).add("))"));
	}

	private static Sql answered(int client, Timestamp since) {
		return new Sql().add("SELECT 1 FROM obs o WHERE o.voided = 0 AND o.person_id = ? AND o.obs_datetime >= ?", client,
		    since);
	}

	private static Timestamp startOfDay(LocalDateTime time) {
		return Timestamp.valueOf(time.toLocalDate().atStartOfDay());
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

	private static boolean exists(Connection connection, Sql sql) throws SQLException {
		try (PreparedStatement select = sql.add(" LIMIT 1").prepare(connection); ResultSet found = select.executeQuery()) {
			return found.next();
		}
	}
}
