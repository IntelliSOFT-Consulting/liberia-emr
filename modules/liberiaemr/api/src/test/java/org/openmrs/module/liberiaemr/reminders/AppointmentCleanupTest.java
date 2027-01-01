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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.answer;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.concept;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.birthRecord;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.encounter;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.enrol;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.patient;
import static org.openmrs.module.liberiaemr.reminders.ReminderOutcomesTest.program;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.util.Date;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.PatientProgram;
import org.openmrs.PatientState;
import org.openmrs.Program;
import org.openmrs.ProgramWorkflow;
import org.openmrs.ProgramWorkflowState;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * LE-701: future appointments are cancelled after a death or the end of a pregnancy. Real records, in a fixed past: it is
 * 25 March 2026. She was seen on 1 March and booked on 10 March for 1 April. The appointments are rows, because the
 * appointments module's own mapping is not in the test database.
 */
public class AppointmentCleanupTest extends BaseModuleContextSensitiveTest {
	private static final int CLIENT = 7;
	private static final int STAFF = 1;
	private static final int DAEMON = 0;
	private static final String ANTENATAL = ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE);
	private static final String POSTNATAL = "11111111-1111-4111-8111-111111111111";
	private static final String RESULT = "var.concept.mch.followup-result.uuid";
	private static final String DECEASED = "var.concept.ciel.deceased.uuid";
	private static final String DELIVERED = "var.concept.mch.followup-result-delivered.uuid";

	@Autowired private DbSessionFactory sessionFactory;

	private RowCleanup cleanup;
	private Date now = time("2026-03-25 12:00:00");

	/** Changes the row and its history as the appointments module does. Public for Spring. */
	public static class RowCleanup extends AppointmentCleanup {
		@Autowired private DbSessionFactory sessions;
		Date now;
		RuntimeException failure;
		/** Happens between the list and the next change. */
		Runnable meanwhile;

		@Override public AppointmentStatus apply(String uuid, Date at) {
			if (meanwhile != null) {
				meanwhile.run();
				meanwhile = null;
			}
			return super.apply(uuid, at);
		}

		@Override protected void change(String uuid, AppointmentStatus status) {
			if (failure != null) {
				RuntimeException once = failure;
				failure = null;
				throw once;
			}
			sessions.getCurrentSession().doWork(connection -> {
				update(connection, "UPDATE patient_appointment SET status = '" + status + "' WHERE uuid = '" + uuid + "'");
				history(connection, uuid, status.name(), "a time", DAEMON, now);
				history(connection, uuid, status.name(), NOTE, DAEMON, now);
			});
		}
	}

	@Before public void setUp() {
		// Before any data of the test is made, because this commits.
		sql("CREATE TABLE IF NOT EXISTS patient_appointment (patient_appointment_id INT PRIMARY KEY, patient_id INT, "
		        + "uuid VARCHAR(38), status VARCHAR(45), start_date_time TIMESTAMP, voided BOOLEAN, test_service VARCHAR(38))");
		sql("ALTER TABLE patient_appointment ADD COLUMN IF NOT EXISTS appointment_service_id INT");
		sql("ALTER TABLE patient_appointment ADD COLUMN IF NOT EXISTS date_created TIMESTAMP");
		sql("ALTER TABLE patient_appointment ADD COLUMN IF NOT EXISTS creator INT");
		sql("CREATE TABLE IF NOT EXISTS appointment_service (appointment_service_id INT PRIMARY KEY, uuid VARCHAR(38))");
		sql("CREATE TABLE IF NOT EXISTS patient_appointment_audit (patient_appointment_audit_id INT PRIMARY KEY, "
		        + "appointment_id INT, status VARCHAR(45), notes VARCHAR(1000), creator INT, date_created TIMESTAMP)");
		sql("INSERT INTO appointment_service VALUES (1, '" + ANTENATAL + "')");
		sql("INSERT INTO appointment_service VALUES (2, '" + POSTNATAL + "')");
		cleanup = new RowCleanup();
		applicationContext.getAutowireCapableBeanFactory().autowireBean(cleanup);
		Patient patient = patient();
		patient.setDead(false);
		patient.setDeathDate(null);
		Context.getPatientService().savePatient(patient);
		encounter("var.encountertype.anc-followup.uuid", "2026-03-01");
		book("antenatal", 1, STAFF, "2026-03-10 09:00:00", "2026-04-01 09:00:00");
		book("postnatal", 2, STAFF, "2026-03-10 09:00:00", "2026-04-02 09:00:00");
	}

	@Test public void nothingIsCancelledWhenNothingHasHappened() {
		expect("Scheduled", "Scheduled");
	}

	// ---- a death, for every service

	@Test public void aDeathCancelsEveryFutureAppointmentAndNothingElse() {
		for (String status : new String[] { "CheckedIn", "Completed", "Missed", "Cancelled", "Requested" }) {
			book(status, 2, STAFF, "2026-03-10 09:00:00", "2026-04-03 09:00:00");
			change(status, "status = '" + status + "'");
		}
		book("past", 2, STAFF, "2026-03-10 09:00:00", "2026-03-25 11:59:00");
		book("voided", 2, STAFF, "2026-03-10 09:00:00", "2026-04-03 09:00:00");
		change("voided", "voided = TRUE");
		book("other client", 2, STAFF, "2026-03-10 09:00:00", "2026-04-03 09:00:00");
		change("other client", "patient_id = 8");
		recorded(answer(RESULT, DECEASED, "2020-01-01"), "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		for (String status : new String[] { "CheckedIn", "Completed", "Missed", "Cancelled", "Requested" }) {
			assertEquals(status, status(status));
			assertEquals(status, 0, entries(status));
		}
		for (String name : new String[] { "past", "voided", "other client" }) { assertEquals(name, "Scheduled", status(name)); }
		// Again and again: it was done once.
		expect("Cancelled", "Cancelled");
		assertEquals(2, entries("antenatal"));
	}

	@Test public void markedAsDeceasedInRegistrationCancelsEveryFutureAppointment() {
		dead(true, "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
	}

	@Test public void diedInAProgrammeCancelsEveryFutureAppointment() {
		PatientProgram outcome = enrol(program("another"), "2020-01-01");
		outcome.setOutcome(concept(DECEASED));
		outcome.setDateCompleted(time("2026-03-20 00:00:00"));
		Context.getProgramWorkflowService().savePatientProgram(outcome);
		flush();
		sql("UPDATE patient_program SET date_created = '2020-01-01 00:00:00', date_changed = '2026-03-20 10:00:00' "
		        + "WHERE patient_program_id = " + outcome.getId());
		expect("Cancelled", "Cancelled");
	}

	@Test public void aStateOfAProgrammeCountsFromWhenItWasEntered() {
		Program program = program("nutrition");
		ProgramWorkflow workflow = new ProgramWorkflow();
		workflow.setConcept(concept("workflow"));
		ProgramWorkflowState died = new ProgramWorkflowState();
		died.setConcept(concept(DECEASED));
		died.setInitial(true);
		died.setTerminal(true);
		workflow.addState(died);
		program.addWorkflow(workflow);
		Context.getProgramWorkflowService().saveProgram(program);
		PatientProgram enrolment = enrol(program, "2020-01-01");
		PatientState state = new PatientState();
		state.setState(died);
		state.setStartDate(time("2020-02-01 00:00:00"));
		state.setPatientProgram(enrolment);
		enrolment.getStates().add(state);
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		flush();
		sql("UPDATE patient_state SET date_created = '2026-03-09 10:00:00' WHERE uuid = '" + state.getUuid() + "'");
		expect("Scheduled", "Scheduled");
		sql("UPDATE patient_state SET date_created = '2026-03-20 10:00:00' WHERE uuid = '" + state.getUuid() + "'");
		expect("Cancelled", "Cancelled");
	}

	// ---- the end of the pregnancy, for Antenatal Care only

	@Test public void theEndOfAPregnancyCancelsAntenatalCareOnly() {
		recorded(answer(RESULT, DELIVERED, "2026-03-20"), "2026-03-20 10:00:00");
		expect("Cancelled", "Scheduled");
	}

	@Test public void aDeliveryOrPostnatalRecordCancelsAntenatalCareOnly() {
		Encounter delivery = encounter("var.encountertype.delivery.uuid", "2026-03-20");
		flush();
		sql("UPDATE encounter SET date_created = '2026-03-09 10:00:00' WHERE encounter_id = " + delivery.getId());
		// Booked after it was recorded: whoever booked could know it.
		expect("Scheduled", "Scheduled");
		sql("UPDATE encounter SET date_created = '2026-03-21 10:00:00' WHERE encounter_id = " + delivery.getId());
		expect("Cancelled", "Scheduled");
	}

	@Test public void theEndOfAnEarlierPregnancyDoesNotCountHoweverLateItIsEntered() {
		recorded(answer(RESULT, DELIVERED, "2026-02-20"), "2026-03-20 10:00:00");
		expect("Scheduled", "Scheduled");
	}

	/** An old delivery is entered late, for a woman who was booked by hand and has not been seen yet in this pregnancy. */
	@Test public void whatEndedBeforeTheBookingCancelsNothing() {
		sql("UPDATE encounter SET encounter_datetime = '2025-06-01 00:00:00' WHERE patient_id = " + CLIENT);
		recorded(answer(RESULT, DELIVERED, "2025-10-05"), "2026-03-20 10:00:00");
		encounter("var.encountertype.pnc.uuid", "2025-10-06");
		encounter("var.encountertype.delivery.uuid", "2026-03-09");
		enrol(program("var.program.pnc.uuid"), "2025-10-06");
		enrol(program("var.program.labour-delivery.uuid"), "2025-10-05");
		expect("Scheduled", "Scheduled");
		encounter("var.encountertype.delivery.uuid", "2026-03-10");
		expect("Cancelled", "Scheduled");
	}

	/** She is pregnant now, and last year's birth is recorded for its notification. */
	@Test public void aBirthThatIsRecordedLateCountsFromTheDayOfTheBirth() {
		recordedToday(birthRecord("2025-03-15", "2026-03-25"));
		expect("Scheduled", "Scheduled");
		recordedToday(birthRecord("2026-03-18", "2026-03-25"));
		expect("Cancelled", "Scheduled");
	}

	private void recordedToday(Encounter record) {
		flush();
		sql("UPDATE obs SET date_created = '2026-03-25 10:00:00' WHERE encounter_id = " + record.getId());
	}

	@Test public void anAntenatalVisitOnALaterDayMeansThatSheIsPregnant() {
		recorded(answer(RESULT, DELIVERED, "2026-03-15"), "2026-03-20 10:00:00");
		Encounter visit = encounter("var.encountertype.anc-followup.uuid", "2026-03-16");
		expect("Scheduled", "Scheduled");
		Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounter(visit.getId()), "test");
		expect("Cancelled", "Scheduled");
	}

	@Test public void aLabourOrPostnatalEnrolmentAfterTheBookingCancelsAntenatalCareOnly() {
		enrol(program("var.program.labour-delivery.uuid"), "2026-03-15");
		expect("Cancelled", "Scheduled");
	}

	/** Staff close an enrolment that was left open, and open the new one a little later, or never. */
	@Test public void completingAnAntenatalEnrolmentCancelsNothing() {
		Program antenatal = program("var.program.anc.uuid");
		PatientProgram old = enrol(antenatal, "2025-01-01");
		old.setDateCompleted(time("2026-03-20 00:00:00"));
		Context.getProgramWorkflowService().savePatientProgram(old);
		expect("Scheduled", "Scheduled");
		enrol(antenatal, "2026-03-20");
		expect("Scheduled", "Scheduled");
	}

	@Test public void transferredOutOrLostToFollowUpCancelsNothing() {
		for (String result : new String[] { "var.concept.mch.anc-transferred-out.uuid", "var.concept.national.lost-to-follow-up.uuid" }) {
			recorded(answer(RESULT, result, "2026-03-20"), "2026-03-20 10:00:00");
			expect("Scheduled", "Scheduled");
		}
	}

	// ---- booked on purpose

	@Test public void anAppointmentBookedAfterTheRecordStays() {
		recorded(answer(RESULT, DECEASED, "2026-03-20"), "2026-03-20 10:00:00");
		dead(true, "2026-03-20 10:00:00");
		recorded(answer(RESULT, DELIVERED, "2026-03-20"), "2026-03-20 10:00:00");
		book("on purpose", 1, STAFF, "2026-03-20 10:00:01", "2026-04-03 09:00:00");
		expect("Cancelled", "Cancelled");
		assertEquals("Scheduled", status("on purpose"));
	}

	/** The form that records it can also hold a next-visit date. The booking then follows a little later. */
	@Test public void aBookingByTheSameFormIsCancelled() {
		recorded(answer(RESULT, DECEASED, "2026-03-20"), "2026-03-20 10:00:00");
		book("with the form", 2, DAEMON, "2026-03-20 10:00:20", "2026-04-03 09:00:00");
		book("later form", 2, DAEMON, "2026-03-20 10:30:00", "2026-04-03 09:00:00");
		run();
		assertEquals("Cancelled", status("with the form"));
		assertEquals("Scheduled", status("later form"));
	}

	@Test public void anAppointmentThatStaffPutBackStaysUntilSomethingNewIsRecorded() {
		recorded(answer(RESULT, DELIVERED, "2026-03-20"), "2026-03-20 10:00:00");
		expect("Cancelled", "Scheduled");
		change("antenatal", "status = 'Scheduled'");
		history("antenatal", "Scheduled", "{}", STAFF, "2026-03-25 13:00:00");
		expect("Scheduled", "Scheduled");
		recorded(answer(RESULT, DECEASED, "2026-03-25"), "2026-03-25 14:00:00");
		now = time("2026-03-25 14:10:00");
		expect("Cancelled", "Cancelled");
	}

	@Test public void correctingTheRecordIsNotANewOutcome() {
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		book("on purpose", 1, STAFF, "2026-03-21 10:00:00", "2026-04-03 09:00:00");
		died = Context.getObsService().getObs(died.getId());
		died.setObsDatetime(time("2026-03-19 00:00:00"));
		Obs corrected = Context.getObsService().saveObs(died, "wrong day");
		assertFalse(corrected.getId().equals(died.getId()));
		recorded(corrected, "2026-03-22 10:00:00");
		expect("Cancelled", "Cancelled");
		assertEquals("Scheduled", status("on purpose"));
		// The first answer said something else: the death was recorded with the correction.
		sql("UPDATE obs SET value_coded = " + concept("var.concept.mch.followup-result-rebooked.uuid").getId()
		        + " WHERE obs_id = " + died.getId());
		run();
		assertEquals("Cancelled", status("on purpose"));
	}

	// ---- recorded by mistake

	@Test public void voidingTheRecordRestoresWhatWasCancelledHere() {
		book("by staff", 2, STAFF, "2026-03-10 09:00:00", "2026-04-03 09:00:00");
		change("by staff", "status = 'Cancelled'");
		history("by staff", "Cancelled", "a time", STAFF, "2026-03-11 09:00:00");
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		Context.getObsService().voidObs(Context.getObsService().getObs(died.getId()), "wrong chart");
		expect("Scheduled", "Scheduled");
		assertEquals("Cancelled", status("by staff"));
		// It counts again like any other.
		recorded(answer(RESULT, DECEASED, "2026-03-20"), "2026-03-25 11:00:00");
		expect("Cancelled", "Cancelled");
	}

	@Test public void removingTheMarkInRegistrationRestoresToo() {
		dead(true, "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		dead(false, "2026-03-25 12:00:00");
		expect("Scheduled", "Scheduled");
	}

	@Test public void oneRecordThatIsLeftIsEnough() {
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		recorded(answer(RESULT, DELIVERED, "2026-03-20"), "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		Context.getObsService().voidObs(Context.getObsService().getObs(died.getId()), "wrong chart");
		expect("Cancelled", "Scheduled");
	}

	@Test public void whatStaffChangedOrBookedAgainIsNotRestored() {
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		history("postnatal", "Cancelled", "{}", STAFF, "2026-03-25 13:00:00");
		book("again", 1, STAFF, "2026-03-25 13:00:00", "2026-04-05 09:00:00");
		Context.getObsService().voidObs(Context.getObsService().getObs(died.getId()), "wrong chart");
		expect("Cancelled", "Cancelled");
		assertEquals("Scheduled", status("again"));
	}

	@Test public void whatIsOverIsNotRestored() {
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		expect("Cancelled", "Cancelled");
		Context.getObsService().voidObs(Context.getObsService().getObs(died.getId()), "wrong chart");
		now = time("2026-04-01 09:00:00");
		expect("Cancelled", "Scheduled");
	}

	// ---- merged records, and changes at the same time

	@Test public void theAppointmentsOfAMergedAwayRecordAreLeftAlone() {
		dead(true, "2026-03-20 10:00:00");
		sql("UPDATE patient SET voided = TRUE WHERE patient_id = " + CLIENT);
		expect("Scheduled", "Scheduled");
	}

	/** Merging saves the answer anew for the record that is kept: there it is new, whenever it was first entered. */
	@Test public void anOutcomeThatComesWithAMergeIsNew() {
		Obs elsewhere = new Obs(Context.getPatientService().getPatient(8), concept(RESULT), time("2026-03-05 00:00:00"), null);
		elsewhere.setValueCoded(concept(DECEASED));
		elsewhere = Context.getObsService().saveObs(elsewhere, null);
		recorded(elsewhere, "2026-03-05 10:00:00");
		Obs merged = answer(RESULT, DECEASED, "2026-03-05");
		recorded(merged, "2026-03-20 10:00:00");
		sql("UPDATE obs SET previous_version = " + elsewhere.getId() + " WHERE obs_id = " + merged.getId());
		expect("Cancelled", "Cancelled");
	}

	@Test public void whatChangedSinceTheListWasMadeIsRespected() {
		Obs died = answer(RESULT, DECEASED, "2026-03-20");
		recorded(died, "2026-03-20 10:00:00");
		cleanup.meanwhile = () -> change("antenatal", "status = 'CheckedIn'");
		expect("CheckedIn", "Cancelled");
		change("postnatal", "status = 'Scheduled'");
		sql("DELETE FROM patient_appointment_audit");
		cleanup.meanwhile = () -> { Context.getObsService().voidObs(Context.getObsService().getObs(died.getId()), "test"); flush(); };
		expect("CheckedIn", "Scheduled");
	}

	@Test public void oneFailureDoesNotStopTheOthers() {
		dead(true, "2026-03-20 10:00:00");
		cleanup.failure = new IllegalStateException("test");
		expect("Scheduled", "Cancelled");
		expect("Cancelled", "Cancelled");
	}

	@Test public void theNoteGivesNoReason() {
		dead(true, "2026-03-20 10:00:00");
		run();
		assertEquals("a time|Changed automatically by the system", notes("antenatal"));
		assertTrue(AppointmentCleanupTask.NAME, AppointmentCleanupTask.NAME.matches("LiberiaEMR Appointment Clean-up"));
	}

	// ---- helpers

	private void expect(String antenatal, String postnatal) {
		run();
		assertEquals("antenatal", antenatal, status("antenatal"));
		assertEquals("postnatal", postnatal, status("postnatal"));
	}

	private void run() {
		flush();
		cleanup.now = now;
		AppointmentCleanupTask.run(cleanup, now);
	}

	private static void flush() { Context.flushSession(); }

	private static Date time(String time) { return Timestamp.valueOf(time); }

	private void recorded(Obs obs, String time) {
		flush();
		sql("UPDATE obs SET date_created = '" + time + "' WHERE obs_id = " + obs.getId());
	}

	private void dead(boolean dead, String time) {
		flush();
		sql("UPDATE person SET dead = " + dead + ", date_changed = '" + time + "' WHERE person_id = " + CLIENT);
	}

	private void book(String name, int service, int creator, String created, String start) {
		sql("INSERT INTO patient_appointment (patient_appointment_id, patient_id, uuid, status, start_date_time, voided, "
		        + "appointment_service_id, date_created, creator) VALUES ((SELECT COUNT(*) + 1 FROM patient_appointment), "
		        + CLIENT + ", '" + name + "', 'Scheduled', '" + start + "', FALSE, " + service + ", '" + created + "', " + creator + ")");
	}

	private void change(String name, String set) { sql("UPDATE patient_appointment SET " + set + " WHERE uuid = '" + name + "'"); }

	private void history(String name, String status, String notes, int creator, String time) {
		sessionFactory.getCurrentSession().doWork(connection -> history(connection, name, status, notes, creator, time(time)));
	}

	private static void history(Connection connection, String name, String status, String notes, int creator, Date time)
	        throws SQLException {
		update(connection, "INSERT INTO patient_appointment_audit VALUES ((SELECT COALESCE(MAX(patient_appointment_audit_id), 0) + 1 "
		        + "FROM patient_appointment_audit), (SELECT patient_appointment_id FROM patient_appointment WHERE uuid = '" + name
		        + "'), '" + status + "', '" + notes + "', " + creator + ", '" + new Timestamp(time.getTime()) + "')");
	}

	private String status(String name) { return value("SELECT status FROM patient_appointment WHERE uuid = '" + name + "'"); }

	private int entries(String name) { return Integer.parseInt(value("SELECT COUNT(*) " + historyOf(name))); }

	private String notes(String name) {
		return value("SELECT GROUP_CONCAT(notes ORDER BY patient_appointment_audit_id SEPARATOR '|') " + historyOf(name));
	}

	private static String historyOf(String name) {
		return "FROM patient_appointment_audit WHERE appointment_id = (SELECT patient_appointment_id FROM patient_appointment "
		        + "WHERE uuid = '" + name + "')";
	}

	private String value(String sql) {
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			try (PreparedStatement select = connection.prepareStatement(sql); ResultSet row = select.executeQuery()) {
				assertTrue(row.next());
				return row.getString(1);
			}
		});
	}

	private void sql(String sql) { sessionFactory.getCurrentSession().doWork(connection -> update(connection, sql)); }

	private static void update(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) { statement.executeUpdate(sql); }
	}
}
