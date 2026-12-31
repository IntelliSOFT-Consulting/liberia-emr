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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.TimeZone;
import org.junit.After;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Location;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** LE-16: what a reminder says. */
public class ReminderTextTest extends BaseModuleContextSensitiveTest {
	private static final String WORDING = "You have an appointment at {facility} on {date} at {time}.";
	private static final Date START = Date.from(LocalDateTime.of(2027, 1, 11, 9, 5).toInstant(ZoneOffset.UTC));
	private final TimeZone zone = TimeZone.getDefault();

	@After public void zone() { TimeZone.setDefault(zone); }

	@Test public void facilityDateAndTimeOnTheClockOfLiberia() {
		for (String server : new String[] { "Africa/Monrovia", "Asia/Kolkata", "America/Los_Angeles" }) {
			TimeZone.setDefault(TimeZone.getTimeZone(server));
			assertEquals("You have an appointment at Test Clinic on Mon 11 Jan 2027 at 9:05 AM.",
			    ReminderText.build(WORDING, "Test Clinic", START));
		}
	}

	@Test public void itAlwaysFitsOnePlainSms() {
		assertEquals("You have an appointment at L'Hopital Sante - 1 on Mon 11 Jan 2027 at 9:05 AM.",
		    ReminderText.build(WORDING, " L\u2019H\u00f4pital {Sant\u00e9} \u2013 1\n", START));
		StringBuilder name = new StringBuilder();
		for (int i = 0; i < 60; i++) { name.append("Clinic "); }
		String text = ReminderText.build(WORDING, name.toString(), START);
		assertTrue(text, text.length() <= ReminderText.MAX_LENGTH);
		assertTrue(text, text.endsWith("Clinic on Mon 11 Jan 2027 at 9:05 AM.") || text.contains(" on Mon 11 Jan 2027 at 9:05 AM."));
		assertTrue(text, text.matches("[ -Z_a-z]+"));
	}

	@Test public void nothingElseCanBePutIntoTheWording() {
		for (String wording : new String[] { null, "", "Come to {facility} on {date}.", WORDING + " {name}", WORDING + " {service}",
		        WORDING + " {date}", WORDING + " ${patient}", WORDING + " \u00e9", WORDING + "\n",
		        WORDING + " This sentence is far too long to be sent together with the name of a facility." }) {
			refused(wording, "Test Clinic");
		}
		refused(WORDING, null);
		refused(WORDING, "\u4e2d");
	}

	@Test public void theBookedClinicAndServiceAreNotNamed() {
		Location facility = location("Test Health Centre", null);
		Location ward = location("Maternity", facility);
		AppointmentServiceDefinition service = new AppointmentServiceDefinition();
		service.setName("Antenatal Care");
		Appointment appointment = new Appointment();
		appointment.setService(service);
		appointment.setLocation(ward);
		appointment.setStartDateTime(START);
		appointment.setComments("Bring the card");
		property(ReminderText.GP_TEMPLATE, WORDING);
		property("liberiaemr.facility.locationUuid", facility.getUuid());
		String expected = "You have an appointment at Test Health Centre on Mon 11 Jan 2027 at 9:05 AM.";
		assertEquals(expected, new ReminderText().forAppointment(appointment));
		appointment.setLocation(null);
		assertEquals(expected, new ReminderText().forAppointment(appointment));
		appointment.setLocation(location("Another facility", null));
		refused(appointment);
		appointment.setLocation(ward);
		property("liberiaemr.facility.locationUuid", "");
		refused(appointment);
	}

	private static void refused(String wording, String facility) {
		String text;
		try { text = ReminderText.build(wording, facility, START); }
		catch (IllegalStateException expected) { return; }
		fail(text);
	}

	private static void refused(Appointment appointment) {
		String text;
		try { text = new ReminderText().forAppointment(appointment); }
		catch (IllegalStateException expected) { return; }
		fail(text);
	}

	private static void property(String name, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(name, value));
	}

	private static Location location(String name, Location parent) {
		Location location = new Location();
		location.setName(name);
		location.setDescription(name);
		location.setParentLocation(parent);
		return Context.getLocationService().saveLocation(location);
	}
}
