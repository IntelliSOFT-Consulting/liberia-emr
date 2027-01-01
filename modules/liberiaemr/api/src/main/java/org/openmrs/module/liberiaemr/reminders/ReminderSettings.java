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

import java.time.LocalTime;
import java.util.ArrayList;
import java.util.List;

import org.openmrs.api.AdministrationService;

/**
 * An administrator's settings of the reminder job on this server, read at each use so that switching off takes
 * effect at once. They are declared in config.xml and never set by a content package, which would undo an edit
 * at each start. A value that is not valid is a problem, and then nothing is sent: a guess could mean a message
 * at night.
 */
final class ReminderSettings {

	static final String GP_ENABLED = "liberiaemr.reminders.enabled";

	static final String GP_DAYS_BEFORE = "liberiaemr.reminders.daysBefore";

	static final String GP_SEND_FROM = "liberiaemr.reminders.sendFrom";

	static final String GP_SEND_UNTIL = "liberiaemr.reminders.sendUntil";

	static final String GP_MIN_HOURS = "liberiaemr.reminders.minimumHoursBefore";

	/** No message goes out from 22:00 to 06:00, whatever the settings say (Orange's terms for Liberia). */
	static final LocalTime EARLIEST = LocalTime.of(6, 0);

	static final LocalTime LATEST = LocalTime.of(22, 0);

	/** The gateway can wait some minutes for the provider, so the last message starts before the limit. */
	private static final LocalTime LAST_START = LATEST.minusMinutes(5);

	private final AdministrationService admin;

	private final List<String> problems = new ArrayList<String>();

	private final boolean enabled;

	private final int daysBefore;

	private final LocalTime from;

	private final LocalTime until;

	private final int minimumHours;

	ReminderSettings(AdministrationService admin) {
		this.admin = admin;
		// Only the exact word turns it on: a typing mistake leaves it off.
		enabled = "true".equalsIgnoreCase(text(GP_ENABLED, "false"));
		daysBefore = number(GP_DAYS_BEFORE, 1, 1, 7);
		minimumHours = number(GP_MIN_HOURS, 12, 0, 12);
		from = time(GP_SEND_FROM, "09:00");
		until = time(GP_SEND_UNTIL, "17:00");
		if (!from.isBefore(until)) {
			problems.add(GP_SEND_FROM + " must be before " + GP_SEND_UNTIL);
		}
	}

	private String text(String property, String defaultValue) {
		String value = admin.getGlobalProperty(property);
		return value == null || value.trim().isEmpty() ? defaultValue : value.trim();
	}

	private int number(String property, int defaultValue, int min, int max) {
		String value = text(property, String.valueOf(defaultValue));
		if (value.matches("[0-9]{1,2}") && Integer.parseInt(value) >= min && Integer.parseInt(value) <= max) {
			return Integer.parseInt(value);
		}
		problems.add(property + " must be a whole number from " + min + " to " + max);
		return defaultValue;
	}

	private LocalTime time(String property, String defaultValue) {
		String value = text(property, defaultValue);
		if (value.matches("([01][0-9]|2[0-3]):[0-5][0-9]")) {
			LocalTime time = LocalTime.parse(value);
			if (!time.isBefore(EARLIEST) && !time.isAfter(LATEST)) {
				return time;
			}
		}
		problems.add(property + " must be a time from " + EARLIEST + " to " + LATEST + ", such as " + defaultValue);
		return LocalTime.parse(defaultValue);
	}

	/** @return whether a message may start at this time of day, in Liberia */
	boolean isOpen(LocalTime time) {
		return problems.isEmpty() && !time.isBefore(from) && time.isBefore(until) && time.isBefore(LAST_START);
	}

	List<String> getProblems() {
		return problems;
	}

	boolean isEnabled() {
		return enabled;
	}

	int getDaysBefore() {
		return daysBefore;
	}

	LocalTime getFrom() {
		return from;
	}

	LocalTime getUntil() {
		return until;
	}

	/** An appointment that is nearer than this is no longer reminded. */
	int getMinimumHours() {
		return minimumHours;
	}
}
