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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;
import org.openmrs.api.AdministrationService;

/** LE-16: when a reminder may go out, and how a day is counted. */
public class ReminderSettingsTest {
	private final Map<String, String> properties = new HashMap<String, String>();

	private ReminderSettings settings() {
		AdministrationService admin = mock(AdministrationService.class);
		when(admin.getGlobalProperty(anyString())).thenAnswer(call -> properties.get(call.getArgument(0)));
		return new ReminderSettings(admin);
	}

	private boolean open(String time) { return settings().isOpen(LocalTime.parse(time)); }

	private void refused(String property, String... values) {
		for (String value : values) {
			properties.put(property, value);
			assertEquals(value, 1, settings().getProblems().size());
			assertTrue(settings().getProblems().get(0).startsWith(property));
			assertFalse(value, open("12:00"));
		}
		properties.remove(property);
	}

	@Test public void offAndOneDayBeforeInTheDaytimeAsShipped() {
		ReminderSettings settings = settings();
		assertFalse(settings.isEnabled());
		assertEquals(1, settings.getDaysBefore());
		assertEquals(12, settings.getMinimumHours());
		assertEquals("[]", settings.getProblems().toString());
		assertFalse(open("08:59"));
		assertTrue(open("09:00"));
		assertTrue(open("16:59"));
		assertFalse(open("17:00"));
	}

	@Test public void onlyTrueTurnsItOn() {
		for (String value : new String[] { "", "false", "yes", "1", "ture" }) {
			properties.put(ReminderSettings.GP_ENABLED, value);
			assertFalse(value, settings().isEnabled());
		}
		properties.put(ReminderSettings.GP_ENABLED, " TRUE ");
		assertTrue(settings().isEnabled());
	}

	@Test public void neverAtNight() {
		refused(ReminderSettings.GP_SEND_FROM, "05:59", "00:00", "9:00", "24:00", "nine");
		refused(ReminderSettings.GP_SEND_UNTIL, "22:01", "23:59", "17.00", "05:00");
		properties.put(ReminderSettings.GP_SEND_FROM, "06:00");
		properties.put(ReminderSettings.GP_SEND_UNTIL, "22:00");
		assertTrue(open("06:00"));
		assertTrue(open("21:54"));
		// A message that waits for the provider must not go out after 22:00.
		assertFalse(open("21:55"));
		assertFalse(open("05:59"));
	}

	@Test public void theWindowMustNotBeEmptyOrTurnedRound() {
		properties.put(ReminderSettings.GP_SEND_FROM, "17:00");
		assertEquals(1, settings().getProblems().size());
		properties.put(ReminderSettings.GP_SEND_FROM, "18:00");
		assertEquals(1, settings().getProblems().size());
	}

	@Test public void theNumbersAreBounded() {
		refused(ReminderSettings.GP_DAYS_BEFORE, "0", "8", "-1", "one", "1.5");
		refused(ReminderSettings.GP_MIN_HOURS, "13", "-1", "x");
	}

	@Test public void whatStillWaitsWhenTheWindowEndsIsNotSent() {
		Instant noon = Instant.parse("2027-01-10T12:00:00Z");
		ReminderCount count = new ReminderCount(LocalDate.of(2027, 1, 11), ZonedDateTime.of(2027, 1, 10, 17, 0, 0, 0,
		    ReminderDecisions.ZONE), noon);
		count.due();
		count.due();
		count.waiting("TRY_LATER");
		count.notSent("TRY_LATER");
		assertFalse(count.finish(noon));
		assertEquals("{TRY_LATER=1}", count.toMap().get("waiting").toString());
		assertTrue(count.finish(Instant.parse("2027-01-10T17:00:00Z")));
		assertFalse("once", count.finish(Instant.parse("2027-01-10T18:00:00Z")));
		assertEquals("{}", count.toMap().get("waiting").toString());
		assertEquals("{TRY_LATER=2}", count.toMap().get("notSent").toString());
		assertEquals("2 clients due, 0 accepted by the provider, 0 not known, 2 not sent", count.toString());
	}
}
