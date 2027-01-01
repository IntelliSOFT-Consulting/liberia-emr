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

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Date;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.PatientProgram;
import org.openmrs.PatientState;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.Program;
import org.openmrs.ProgramWorkflow;
import org.openmrs.ProgramWorkflowState;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/**
 * LE-16: no reminder after a record of a death or of the end of a pregnancy, although the client is not marked as
 * deceased. Real records; the appointment is not saved. She was seen on 1 March 2026 and booked on 10 March.
 */
public class ReminderOutcomesTest extends BaseModuleContextSensitiveTest {
	private static final int CLIENT = 7;
	private static final String OTHER_SERVICE = "11111111-1111-4111-8111-111111111111";
	private static final String RESULT = "var.concept.mch.followup-result.uuid";
	private static final String DECEASED = "var.concept.ciel.deceased.uuid";

	private final Appointment appointment = new Appointment();

	@Before public void aWomanInAntenatalCare() {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(ReminderDecisions.GP_ALLOWED_SERVICES,
		        ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE) + "," + OTHER_SERVICE));
		concept(ReminderDecisions.NO);
		concept(ReminderDecisions.NOT_ASKED);
		Patient patient = patient();
		patient.setBirthdate(new Date(0));
		patient.setBirthdateEstimated(false);
		attribute(patient, ReminderDecisions.AGREED, concept(ReminderDecisions.YES).getConceptId().toString());
		attribute(patient, ReminderDecisions.PHONE, "0990000001");
		encounter("var.encountertype.anc-followup.uuid", "2026-03-01");
		appointment.setDateCreated(day("2026-03-10"));
		appointment.setStartDateTime(new Date(day("2026-04-01").getTime() + 9 * 3600000L));
		service(ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE));
	}

	@Test public void sheIsRemindedWhenNothingHasHappened() {
		expect(ReminderReason.ALLOWED);
	}

	// ---- a death, for every service and at any date

	@Test public void aRecordedDeathStopsEveryService() {
		// Each form has a question of its own. The answer is the same.
		for (String question : new String[] { RESULT, "a question of another form" }) {
			Obs died = answer(question, DECEASED, "2020-01-01");
			expectForBoth(ReminderReason.CARE_ENDED);
			Context.getObsService().voidObs(died, "entered on the wrong chart");
			expectForBoth(ReminderReason.ALLOWED);
		}
	}

	@Test public void aCauseOfDeathStopsEveryService() {
		for (String question : new String[] { "var.concept.national.cause-of-death.uuid", "var.concept.cause-of-death.uuid" }) {
			Obs cause = answer(question, "any other cause", "2020-01-01");
			expectForBoth(ReminderReason.CARE_ENDED);
			Context.getObsService().voidObs(cause, "test");
		}
		answer("another question", "var.concept.national.maternal-death.uuid", "2026-03-20");
		expectForBoth(ReminderReason.CARE_ENDED);
	}

	@Test public void aDeathNotificationStopsEveryServiceUntilItIsVoided() {
		Encounter notification = encounter("var.encountertype.death-notification.uuid", "2020-01-01");
		expectForBoth(ReminderReason.CARE_ENDED);
		Context.getEncounterService().voidEncounter(notification, "entered on the wrong chart");
		expectForBoth(ReminderReason.ALLOWED);
	}

	@Test public void diedAsTheStateOfAProgrammeStopsEveryService() {
		Program program = program("nutrition or another one");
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
		expectForBoth(ReminderReason.ALLOWED);
		PatientState state = new PatientState();
		state.setState(died);
		state.setStartDate(day("2020-02-01"));
		state.setPatientProgram(enrolment);
		enrolment.getStates().add(state);
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		expectForBoth(ReminderReason.CARE_ENDED);
	}

	@Test public void diedAsTheOutcomeOfAProgrammeStopsEveryService() {
		PatientProgram enrolment = enrol(program("another"), "2020-01-01");
		enrolment.setOutcome(concept(DECEASED));
		enrolment.setDateCompleted(day("2020-02-01"));
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		expectForBoth(ReminderReason.CARE_ENDED);
	}

	// ---- the end of the pregnancy, for Antenatal Care only

	@Test public void theResultOfAFollowUpAttemptStopsAntenatalCare() {
		for (String result : new String[] { "var.concept.mch.followup-result-delivered.uuid",
		        "var.concept.mch.followup-result-pregnancy-loss.uuid" }) {
			// Before the booking, but after the last visit: whoever booked did not know.
			for (String date : new String[] { "2026-03-05", "2026-03-01", "2026-03-20" }) {
				Obs over = answer(RESULT, result, date);
				expect(ReminderReason.CARE_ENDED);
				service(OTHER_SERVICE);
				expect(ReminderReason.ALLOWED);
				service(ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE));
				Context.getObsService().voidObs(over, "test");
			}
			answer(RESULT, result, "2026-02-28");
			expect(ReminderReason.ALLOWED);
		}
	}

	@Test public void transferredOrLostStopsItOnlyUntilSheIsBookedAgain() {
		for (String result : new String[] { "var.concept.mch.anc-transferred-out.uuid", "var.concept.national.lost-to-follow-up.uuid" }) {
			answer(RESULT, result, "2026-03-05");
			expect(ReminderReason.ALLOWED);
			Obs later = answer(RESULT, result, "2026-03-20");
			expect(ReminderReason.CARE_ENDED);
			Context.getObsService().voidObs(later, "test");
		}
		answer(RESULT, "var.concept.mch.followup-result-rebooked.uuid", "2026-03-20");
		expect(ReminderReason.ALLOWED);
	}

	@Test public void aLabourDeliveryOrPostnatalRecordStopsAntenatalCare() {
		for (String type : new String[] { "labor-delivery", "labour-admission", "partograph", "delivery", "mch-pnc", "pnc" }) {
			encounter("var.encountertype." + type + ".uuid", "2026-02-20");
			expect(ReminderReason.ALLOWED);
			Encounter over = encounter("var.encountertype." + type + ".uuid", "2026-03-05");
			expect(ReminderReason.CARE_ENDED);
			service(OTHER_SERVICE);
			expect(ReminderReason.ALLOWED);
			service(ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE));
			Context.getEncounterService().voidEncounter(over, "test");
		}
	}

	@Test public void aBirthOutcomeOnAnyFormStopsAntenatalCare() {
		answer("var.concept.ciel.birth-outcome.uuid", "any outcome", "2026-03-20");
		expect(ReminderReason.CARE_ENDED);
	}

	/** Birth Record: the day is that of the birth, and not of the record. She was last seen on 1 March. */
	@Test public void aBirthThatIsRecordedLateCountsFromTheDayOfTheBirth() {
		Encounter old = birthRecord("2025-03-15", "2026-03-20");
		expect(ReminderReason.ALLOWED);
		Encounter recent = birthRecord("2026-03-13", "2026-03-20");
		expect(ReminderReason.CARE_ENDED);
		Context.getEncounterService().voidEncounter(recent, "test");
		expect(ReminderReason.ALLOWED);
		Context.getEncounterService().voidEncounter(old, "test");
		birthRecord(null, "2026-03-20");
		expect(ReminderReason.CARE_ENDED);
	}

	@Test public void theProgrammesStopAntenatalCare() {
		Program antenatal = program("var.program.anc.uuid");
		PatientProgram enrolment = enrol(antenatal, "2026-01-01");
		expect(ReminderReason.ALLOWED);
		enrolment.setDateCompleted(day("2026-03-15"));
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		expect(ReminderReason.CARE_ENDED);
		enrolment.setDateCompleted(day("2026-02-15"));
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		expect(ReminderReason.ALLOWED);
		enrol(program("var.program.pnc.uuid"), "2026-03-15");
		expect(ReminderReason.CARE_ENDED);
	}

	/** An enrolment that was left open is closed late, before or after the one of this pregnancy is opened. */
	@Test public void anOldAntenatalEnrolmentThatIsClosedLateStopsNothingOnceThereIsANewOne() {
		Program antenatal = program("var.program.anc.uuid");
		PatientProgram old = enrol(antenatal, "2025-01-01");
		old.setDateCompleted(day("2026-03-20"));
		Context.getProgramWorkflowService().savePatientProgram(old);
		expect(ReminderReason.CARE_ENDED);
		PatientProgram current = enrol(antenatal, "2026-03-20");
		expect(ReminderReason.ALLOWED);
		current.setDateCompleted(day("2026-03-21"));
		Context.getProgramWorkflowService().savePatientProgram(current);
		expect(ReminderReason.CARE_ENDED);
		Context.getProgramWorkflowService().voidPatientProgram(current, "test");
		expect(ReminderReason.CARE_ENDED);
	}

	@Test public void withoutAnAntenatalVisitTheBookingCounts() {
		for (Encounter visit : Context.getEncounterService().getEncountersByPatient(patient())) {
			Context.getEncounterService().voidEncounter(visit, "test");
		}
		encounter("var.encountertype.delivery.uuid", "2026-03-05");
		expect(ReminderReason.ALLOWED);
		encounter("var.encountertype.delivery.uuid", "2026-03-10");
		expect(ReminderReason.CARE_ENDED);
	}

	// ---- helpers

	private void expectForBoth(ReminderReason reason) {
		expect(reason);
		service(OTHER_SERVICE);
		expect(reason);
		service(ContentUuids.get(ReminderOutcomes.ANTENATAL_CARE));
	}

	private void expect(ReminderReason reason) {
		Context.flushSession();
		appointment.setPatient(patient());
		assertEquals(reason, new ReminderDecisions().decide(patient(), appointment, day("2026-03-31")).getReason());
	}

	private void service(String uuid) {
		AppointmentServiceDefinition service = new AppointmentServiceDefinition();
		service.setUuid(uuid);
		appointment.setService(service);
	}

	static Patient patient() { return Context.getPatientService().getPatient(CLIENT); }

	static Date day(String date) { return Date.from(LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant()); }

	static Encounter encounter(String type, String date) {
		EncounterType known = Context.getEncounterService().getEncounterTypeByUuid(ContentUuids.get(type));
		if (known == null) {
			known = new EncounterType(type, type);
			known.setUuid(ContentUuids.get(type));
			known = Context.getEncounterService().saveEncounterType(known);
		}
		Encounter encounter = new Encounter();
		encounter.setPatient(patient());
		encounter.setEncounterType(known);
		encounter.setEncounterDatetime(day(date));
		return Context.getEncounterService().saveEncounter(encounter);
	}

	/** @param born of the baby, or null when it was not asked */
	static Encounter birthRecord(String born, String recorded) {
		Encounter record = encounter("var.encountertype.birth-record.uuid", recorded);
		Obs baby = new Obs(patient(), concept("var.concept.mch.baby-delivered.uuid"), day(recorded), null);
		Obs outcome = new Obs(patient(), concept("var.concept.ciel.birth-outcome.uuid"), day(recorded), null);
		outcome.setValueCoded(concept("var.concept.ciel.liveborn.uuid"));
		baby.addGroupMember(outcome);
		if (born != null) {
			concept("var.concept.mch.birth-date-of-baby.uuid").setDatatype(Context.getConceptService().getConceptDatatypeByName("Date"));
			Obs date = new Obs(patient(), concept("var.concept.mch.birth-date-of-baby.uuid"), day(recorded), null);
			date.setValueDatetime(day(born));
			baby.addGroupMember(date);
		}
		baby.getConcept().setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		record.addObs(baby);
		return Context.getEncounterService().saveEncounter(record);
	}

	static Obs answer(String question, String answer, String date) {
		Obs obs = new Obs(patient(), concept(question), day(date), null);
		obs.setValueCoded(concept(answer));
		return Context.getObsService().saveObs(obs, null);
	}

	static Program program(String variable) {
		String uuid = variable.startsWith("var.") ? ContentUuids.get(variable) : uuid(variable);
		Program program = new Program();
		program.setUuid(uuid);
		program.setName("Test " + variable);
		program.setDescription(variable);
		program.setConcept(concept("concept of " + variable));
		return Context.getProgramWorkflowService().saveProgram(program);
	}

	static PatientProgram enrol(Program program, String date) {
		PatientProgram enrolment = new PatientProgram();
		enrolment.setPatient(patient());
		enrolment.setProgram(program);
		enrolment.setDateEnrolled(day(date));
		return Context.getProgramWorkflowService().savePatientProgram(enrolment);
	}

	private static void attribute(Patient patient, String variable, String value) {
		PersonAttributeType type = new PersonAttributeType();
		type.setUuid(ContentUuids.get(variable));
		type.setName("Test " + type.getUuid());
		type.setDescription(variable);
		type.setFormat("java.lang.String");
		Context.getPersonService().savePersonAttributeType(type);
		if (patient.getAttributes() == null) { patient.setAttributes(new TreeSet<>()); }
		PersonAttribute attribute = new PersonAttribute(type, value);
		attribute.setCreator(Context.getAuthenticatedUser());
		attribute.setDateCreated(new Date());
		patient.addAttribute(attribute);
	}

	private static String uuid(String name) { return java.util.UUID.nameUUIDFromBytes(name.getBytes()).toString(); }

	/** A concept of the content by its variable, or any other by a name of this test. */
	static Concept concept(String name) {
		String uuid = name.startsWith("var.") ? ContentUuids.get(name) : uuid(name);
		Concept concept = Context.getConceptService().getConceptByUuid(uuid);
		if (concept != null) { return concept; }
		concept = new Concept();
		concept.setUuid(uuid);
		concept.addName(new ConceptName("Test " + name, Context.getLocale()));
		concept.addDescription(new ConceptDescription(name, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("Coded"));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		return Context.getConceptService().saveConcept(concept);
	}
}
