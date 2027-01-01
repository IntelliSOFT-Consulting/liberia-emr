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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;
import java.util.HashSet;
import java.util.TimeZone;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.GlobalProperty;
import org.openmrs.Patient;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** LE-16: who may be reminded of an appointment. The client and the appointment are not saved. */
public class ReminderDecisionsTest extends BaseModuleContextSensitiveTest {
	private static final String SERVICE = "11111111-1111-4111-8111-111111111111";
	private static final Date NOW = at("2027-01-10T08:00");
	private final TimeZone zone = TimeZone.getDefault();
	private final ReminderDecisions decisions = new ReminderDecisions();
	private Patient patient;
	private Appointment appointment;

	@Before public void aClientWhoMayBeReminded() {
		for (String answer : new String[] { ReminderDecisions.YES, ReminderDecisions.NO, ReminderDecisions.NOT_ASKED }) { concept(answer); }
		allow("22222222-2222-4222-8222-222222222222, " + SERVICE);
		patient = new Patient();
		patient.setAttributes(new HashSet<PersonAttribute>());
		born("1990-05-05", false);
		answer(ReminderDecisions.YES);
		attribute(ReminderDecisions.PHONE, "0770000001");
		AppointmentServiceDefinition service = new AppointmentServiceDefinition();
		service.setUuid(SERVICE);
		appointment = new Appointment();
		appointment.setPatient(patient);
		appointment.setService(service);
		appointment.setStartDateTime(at("2027-01-11T09:00"));
	}

	@After public void zone() { TimeZone.setDefault(zone); }

	@Test public void yesWithTheNumberThatWasChecked() {
		ReminderDecision decision = decisions.decide(patient, appointment, NOW);
		assertTrue(decision.isAllowed());
		assertEquals("0770000001", decision.getPhoneNumber());
		assertEquals("ReminderDecision", decision.toString());
	}

	@Test public void theAppointmentMustBeScheduledAheadAndTheClientsOwn() {
		for (AppointmentStatus status : AppointmentStatus.values()) {
			appointment.setStatus(status);
			expect(status == AppointmentStatus.Scheduled ? ReminderReason.ALLOWED : ReminderReason.APPOINTMENT_NOT_SCHEDULED);
		}
		appointment.setStatus(null);
		expect(ReminderReason.APPOINTMENT_NOT_SCHEDULED);
		appointment.setStatus(AppointmentStatus.Scheduled);
		appointment.setVoided(true);
		expect(ReminderReason.APPOINTMENT_NOT_SCHEDULED);
		appointment.setVoided(false);
		appointment.setStartDateTime(NOW);
		expect(ReminderReason.APPOINTMENT_NOT_AHEAD);
		appointment.setStartDateTime(null);
		expect(ReminderReason.CHECK_FAILED);
		appointment.setStartDateTime(at("2027-01-11T09:00"));
		appointment.setPatient(new Patient());
		expect(ReminderReason.DIFFERENT_PATIENT);
		appointment.setPatient(null);
		expect(ReminderReason.DIFFERENT_PATIENT);
	}

	@Test public void noOneIsRemindedWhoIsDeadOrVoided() {
		patient.setDead(true);
		expect(ReminderReason.PATIENT_DEAD);
		patient.setDead(false);
		patient.setDeathDate(NOW);
		expect(ReminderReason.PATIENT_DEAD);
		patient.setDeathDate(null);
		patient.setVoided(true);
		expect(ReminderReason.PATIENT_VOIDED);
		patient.setVoided(false);
		patient.setPersonVoided(true);
		expect(ReminderReason.PATIENT_VOIDED);
	}

	@Test public void onlyAServiceOnTheListIsReminded() {
		allow("22222222-2222-4222-8222-222222222222");
		expect(ReminderReason.SERVICE_NOT_ALLOWED);
		allow("");
		expect(ReminderReason.SERVICE_NOT_ALLOWED);
		allow(SERVICE);
		expect(ReminderReason.ALLOWED);
		appointment.getService().setVoided(true);
		expect(ReminderReason.SERVICE_NOT_ALLOWED);
		appointment.setService(null);
		expect(ReminderReason.SERVICE_NOT_ALLOWED);
	}

	@Test public void anExactBirthDateCountsOnTheDayOfTheAppointment() {
		born("2009-01-11", false);
		expect(ReminderReason.ALLOWED);
		born("2009-01-12", false);
		expect(ReminderReason.UNDER_18);
		born("2027-02-01", false);
		expect(ReminderReason.BIRTH_DATE_UNKNOWN);
		patient.setBirthdate(null);
		expect(ReminderReason.BIRTH_DATE_UNKNOWN);
	}

	@Test public void aClientBornOn29FebruaryIs18On1March() {
		born("2008-02-29", false);
		appointment.setStartDateTime(at("2026-02-28T09:00"));
		assertEquals(ReminderReason.UNDER_18, decisions.decide(patient, appointment, at("2026-02-27T09:00")).getReason());
		appointment.setStartDateTime(at("2026-03-01T09:00"));
		assertEquals(ReminderReason.ALLOWED, decisions.decide(patient, appointment, at("2026-02-27T09:00")).getReason());
	}

	@Test public void anEstimatedBirthDateCountsOnlyWhenTheClientIsSurely18() {
		born("2009-01-12", true);
		expect(ReminderReason.UNDER_18);
		born("2009-01-11", true);
		expect(ReminderReason.AGE_UNCERTAIN);
		born("2004-01-12", true);
		expect(ReminderReason.AGE_UNCERTAIN);
		born("2004-01-11", true);
		expect(ReminderReason.ALLOWED);
		born("2004-01-12", false);
		patient.setBirthdateEstimated(null);
		expect(ReminderReason.AGE_UNCERTAIN);
	}

	/** Liberia keeps UTC. The day is Liberia's, and the birth date stays the date that was written. */
	@Test public void theZoneOfTheServerDoesNotMoveTheBirthday() {
		for (String server : new String[] { "Africa/Monrovia", "Pacific/Auckland", "America/Los_Angeles" }) {
			TimeZone.setDefault(TimeZone.getTimeZone(server));
			born("2009-01-12", false);
			appointment.setStartDateTime(at("2027-01-11T23:59"));
			assertEquals(server, ReminderReason.UNDER_18, decisions.decide(patient, appointment, NOW).getReason());
			appointment.setStartDateTime(at("2027-01-12T00:00"));
			assertEquals(server, ReminderReason.ALLOWED, decisions.decide(patient, appointment, NOW).getReason());
		}
	}

	@Test public void onlyAYesIsAYes() {
		answer(ReminderDecisions.NO);
		expect(ReminderReason.REFUSED);
		answer(ReminderDecisions.NOT_ASKED);
		expect(ReminderReason.NOT_ASKED);
		patient.getAttributes().removeIf(a -> a.getAttributeType().getUuid().equals(ContentUuids.get(ReminderDecisions.AGREED)));
		expect(ReminderReason.NOT_ASKED);
		attribute(ReminderDecisions.AGREED, "Yes");
		expect(ReminderReason.CHECK_FAILED);
	}

	@Test public void aWithdrawnYesDoesNotCount() {
		patient.getActiveAttributes().stream()
		        .filter(a -> a.getAttributeType().getUuid().equals(ContentUuids.get(ReminderDecisions.AGREED)))
		        .forEach(a -> a.setVoided(true));
		expect(ReminderReason.NOT_ASKED);
	}

	@Test public void twoAnswersMustBothBeAYes() {
		add(ReminderDecisions.AGREED, id(ReminderDecisions.NO));
		expect(ReminderReason.REFUSED);
		answer(ReminderDecisions.YES);
		add(ReminderDecisions.AGREED, id(ReminderDecisions.NOT_ASKED));
		expect(ReminderReason.NOT_ASKED);
	}

	@Test public void oneUsableNumberIsNeeded() {
		attribute(ReminderDecisions.PHONE, "none");
		expect(ReminderReason.NO_PHONE);
		attribute(ReminderDecisions.PHONE, " ");
		expect(ReminderReason.NO_PHONE);
		attribute(ReminderDecisions.PHONE, "0770000001");
		add(ReminderDecisions.PHONE, "0770000002");
		expect(ReminderReason.NO_PHONE);
	}

	@Test public void whatCannotBeCheckedIsANo() {
		assertEquals(ReminderReason.CHECK_FAILED, decisions.decide(null, appointment).getReason());
		assertEquals(ReminderReason.CHECK_FAILED, decisions.decide(patient, null).getReason());
		appointment.setStartDateTime(new Date(System.currentTimeMillis() + 86400000L));
		assertTrue(decisions.decide(patient, appointment).isAllowed());
		concept(ReminderDecisions.NOT_ASKED).setUuid("33333333-3333-4333-8333-333333333333");
		Context.flushSession();
		assertEquals(ReminderReason.CHECK_FAILED, decisions.decide(patient, appointment).getReason());
	}

	private void expect(ReminderReason reason) {
		ReminderDecision decision = decisions.decide(patient, appointment, NOW);
		assertEquals(reason, decision.getReason());
		assertEquals(reason == ReminderReason.ALLOWED, decision.isAllowed());
		if (reason != ReminderReason.ALLOWED) {
			assertFalse(decision.isAllowed());
			assertNull(decision.getPhoneNumber());
		}
	}

	/** A moment on the clock of Liberia. */
	private static Date at(String local) { return Date.from(LocalDateTime.parse(local).atZone(ReminderDecisions.ZONE).toInstant()); }

	private void born(String date, boolean estimated) {
		patient.setBirthdate(Date.from(LocalDate.parse(date).atStartOfDay(ZoneId.systemDefault()).toInstant()));
		patient.setBirthdateEstimated(estimated);
	}

	private static void allow(String services) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(ReminderDecisions.GP_ALLOWED_SERVICES, services));
	}

	private void answer(String variable) { attribute(ReminderDecisions.AGREED, id(variable)); }

	private void attribute(String type, String value) {
		patient.getAttributes().removeIf(a -> a.getAttributeType().getUuid().equals(ContentUuids.get(type)));
		add(type, value);
	}

	private void add(String type, String value) {
		PersonAttributeType attributeType = new PersonAttributeType();
		attributeType.setUuid(ContentUuids.get(type));
		attributeType.setName(type);
		patient.getAttributes().add(new PersonAttribute(attributeType, value));
	}

	private static String id(String variable) { return concept(variable).getConceptId().toString(); }

	private static Concept concept(String variable) {
		String uuid = ContentUuids.get(variable);
		Concept concept = Context.getConceptService().getConceptByUuid(uuid);
		if (concept != null) { return concept; }
		concept = new Concept();
		concept.setUuid(uuid);
		concept.addName(new ConceptName(variable, Context.getLocale()));
		concept.addDescription(new ConceptDescription(variable, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		return Context.getConceptService().saveConcept(concept);
	}
}
