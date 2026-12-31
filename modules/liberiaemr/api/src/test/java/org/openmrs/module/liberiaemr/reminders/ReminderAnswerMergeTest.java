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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.GlobalProperty;
import org.openmrs.Patient;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.api.PatientService;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** LE-16: records with different answers are merged through the service, as core's own page does. */
public class ReminderAnswerMergeTest extends BaseModuleContextSensitiveTest {
	private static final String AGREED = ReminderDecisions.AGREED;
	private static final String SHARED = ReminderAnswerHistory.SHARED;
	private static final String PHONE = ReminderDecisions.PHONE;
	private static final String YES = ReminderDecisions.YES;
	private static final String NO = ReminderDecisions.NO;
	private static final String NOT_ASKED = ReminderDecisions.NOT_ASKED;
	private static final String SERVICE = "11111111-1111-4111-8111-111111111111";
	private static final int KEPT = 8;
	private static final int AWAY = 7;
	private static final int AWAY_TOO = 6;

	@Before public void content() {
		ModuleAccessInstaller.install();
		for (String concept : new String[] { YES, NO, NOT_ASKED }) { concept(concept); }
		type(AGREED, "org.openmrs.Concept");
		type(SHARED, "org.openmrs.Concept");
		type(PHONE, "java.lang.String");
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(ReminderDecisions.GP_ALLOWED_SERVICES, SERVICE));
	}

	@Test public void aNoIsKeptAgainstAYes() throws Exception {
		assertMerged(AGREED, NO, YES, NO, ReminderReason.REFUSED);
	}

	@Test public void aYesIsNotKeptAgainstANo() throws Exception {
		assertMerged(AGREED, YES, NO, NO, ReminderReason.REFUSED);
	}

	@Test public void aNoWinsOverNotAsked() throws Exception {
		assertMerged(AGREED, NO, NOT_ASKED, NO, ReminderReason.REFUSED);
	}

	@Test public void aNoOfTheOtherRecordWinsOverNoAnswer() throws Exception {
		assertMerged(AGREED, null, NO, NO, ReminderReason.REFUSED);
	}

	@Test public void aYesAndNotAskedIsNotAsked() throws Exception {
		assertMerged(AGREED, YES, NOT_ASKED, NOT_ASKED, ReminderReason.NOT_ASKED);
	}

	@Test public void notAskedAndAYesIsNotAsked() throws Exception {
		assertMerged(AGREED, NOT_ASKED, YES, NOT_ASKED, ReminderReason.NOT_ASKED);
	}

	@Test public void aYesOfOnlyTheKeptRecordIsNotAsked() throws Exception {
		assertMerged(AGREED, YES, null, NOT_ASKED, ReminderReason.NOT_ASKED);
	}

	@Test public void aYesOfOnlyTheOtherRecordIsNotAsked() throws Exception {
		assertMerged(AGREED, null, YES, NOT_ASKED, ReminderReason.NOT_ASKED);
	}

	@Test public void theSameYesStaysAndAddsNothing() throws Exception {
		assertMerged(AGREED, YES, YES, YES, ReminderReason.ALLOWED);
		assertEquals(1, rows(AGREED).size());
	}

	@Test public void noAnswerAtAllStaysSo() throws Exception {
		merge(KEPT, AWAY);
		assertTrue(rows(AGREED).isEmpty());
		assertTrue(rows(SHARED).isEmpty());
		assertEquals(ReminderReason.NOT_ASKED, reason());
	}

	@Test public void aSharedPhoneStaysShared() throws Exception {
		assertMerged(SHARED, YES, NO, YES, ReminderReason.NOT_ASKED);
	}

	@Test public void theOtherRecordsSharedPhoneWins() throws Exception {
		assertMerged(SHARED, NO, YES, YES, ReminderReason.NOT_ASKED);
	}

	@Test public void aSharedPhoneWinsOverNoAnswer() throws Exception {
		assertMerged(SHARED, null, YES, YES, ReminderReason.NOT_ASKED);
	}

	@Test public void aPhoneNotSharedInOnlyOneRecordIsNotAsked() throws Exception {
		assertMerged(SHARED, NO, null, NOT_ASKED, ReminderReason.NOT_ASKED);
	}

	/** Core merges a list one by one, without a new call to the service. */
	@Test public void aNoInTheMiddleOfSeveralRecordsIsKept() throws Exception {
		answer(KEPT, AGREED, YES);
		answer(AWAY, AGREED, NO);
		answer(AWAY_TOO, AGREED, YES);
		fresh();
		PatientService patients = Context.getPatientService();
		patients.mergePatients(patients.getPatient(KEPT), Arrays.asList(patients.getPatient(AWAY), patients.getPatient(AWAY_TOO)));
		fresh();
		assertEquals(Collections.singletonList(id(NO)), active(AGREED));
		assertEquals(ReminderReason.REFUSED, reason());
	}

	private void assertMerged(String question, String kept, String away, String expected, ReminderReason reason) throws Exception {
		if (kept != null) { answer(KEPT, question, kept); }
		if (away != null) { answer(AWAY, question, away); }
		attribute(KEPT, PHONE, "0770000001");
		attribute(AWAY, PHONE, "0770000001");
		merge(KEPT, AWAY);
		assertEquals(Collections.singletonList(id(expected)), active(question));
		assertEquals(reason, reason());
		// What each record said is still there, and a replaced answer says who and when.
		List<String> kepts = rows(question).stream().map(PersonAttribute::getValue).collect(Collectors.toList());
		for (String answer : new String[] { kept, away }) {
			if (answer != null) { assertTrue(answer, kepts.contains(id(answer))); }
		}
		for (PersonAttribute row : rows(question)) {
			assertNotNull(row.getCreator());
			assertNotNull(row.getDateCreated());
			if (row.getVoided()) {
				assertEquals(Context.getAuthenticatedUser(), row.getVoidedBy());
				assertNotNull(row.getDateVoided());
			}
		}
	}

	private static void merge(int kept, int away) throws Exception {
		fresh();
		PatientService patients = Context.getPatientService();
		patients.mergePatients(patients.getPatient(kept), patients.getPatient(away));
		fresh();
		assertTrue(patients.getPatient(away).getVoided());
	}

	private static ReminderReason reason() {
		Patient patient = Context.getPatientService().getPatient(KEPT);
		patient.setBirthdate(new Date(0));
		patient.setBirthdateEstimated(false);
		AppointmentServiceDefinition service = new AppointmentServiceDefinition();
		service.setUuid(SERVICE);
		Appointment appointment = new Appointment();
		appointment.setPatient(patient);
		appointment.setService(service);
		appointment.setStartDateTime(new Date(System.currentTimeMillis() + 86400000L));
		return new ReminderDecisions().decide(patient, appointment).getReason();
	}

	private static List<PersonAttribute> rows(String question) {
		return Context.getPatientService().getPatient(KEPT).getAttributes().stream()
		        .filter(a -> ContentUuids.get(question).equals(a.getAttributeType().getUuid())).collect(Collectors.toList());
	}

	private static List<String> active(String question) {
		return rows(question).stream().filter(a -> !a.getVoided()).map(PersonAttribute::getValue).collect(Collectors.toList());
	}

	private static void answer(int patient, String question, String answer) { attribute(patient, question, id(answer)); }

	private static void attribute(int id, String type, String value) {
		Patient patient = Context.getPatientService().getPatient(id);
		if (patient.getAttributes() == null) { patient.setAttributes(new TreeSet<>()); }
		PersonAttribute attribute = new PersonAttribute(
		        Context.getPersonService().getPersonAttributeTypeByUuid(ContentUuids.get(type)), value);
		attribute.setCreator(Context.getAuthenticatedUser());
		attribute.setDateCreated(new Date());
		patient.addAttribute(attribute);
		Context.flushSession();
	}

	private static void fresh() {
		Context.flushSession();
		Context.clearSession();
	}

	private static String id(String variable) {
		return Context.getConceptService().getConceptByUuid(ContentUuids.get(variable)).getConceptId().toString();
	}

	private static void type(String variable, String format) {
		PersonAttributeType type = new PersonAttributeType();
		type.setUuid(ContentUuids.get(variable));
		type.setName("Test " + variable);
		type.setDescription(type.getName());
		type.setFormat(format);
		Context.getPersonService().savePersonAttributeType(type);
	}

	private static void concept(String variable) {
		Concept concept = new Concept();
		concept.setUuid(ContentUuids.get(variable));
		concept.addName(new ConceptName(variable, Context.getLocale()));
		concept.addDescription(new ConceptDescription(variable, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		Context.getConceptService().saveConcept(concept);
	}
}
