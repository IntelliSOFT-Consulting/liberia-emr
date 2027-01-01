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

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/** How many clients were due a reminder for one day, and what became of it. Numbers only, never who. */
final class ReminderCount {

	private final LocalDate appointmentDay;

	private final ZonedDateTime windowEnd;

	private final Instant checked;

	private int due;

	private int sent;

	private int unknown;

	/** Not sent so far, by reason, and offered again while the window is open. */
	private final Map<String, Integer> waiting = new TreeMap<String, Integer>();

	private final Map<String, Integer> notSent = new TreeMap<String, Integer>();

	private boolean finished;

	ReminderCount(LocalDate appointmentDay, ZonedDateTime windowEnd, Instant checked) {
		this.appointmentDay = appointmentDay;
		this.windowEnd = windowEnd;
		this.checked = checked;
	}

	void due() {
		due++;
	}

	void sent() {
		sent++;
	}

	/** It may have been sent, and is never sent again. */
	void unknown() {
		unknown++;
	}

	void waiting(String reason) {
		waiting.merge(reason, 1, Integer::sum);
	}

	void notSent(String reason) {
		notSent.merge(reason, 1, Integer::sum);
	}

	LocalDate getAppointmentDay() {
		return appointmentDay;
	}

	/** @return true once, when the window is over: what still waited is then not sent */
	boolean finish(Instant now) {
		if (finished || now.isBefore(windowEnd.toInstant())) {
			return false;
		}
		for (Map.Entry<String, Integer> reason : waiting.entrySet()) {
			notSent.merge(reason.getKey(), reason.getValue(), Integer::sum);
		}
		waiting.clear();
		finished = true;
		return true;
	}

	Map<String, Object> toMap() {
		Map<String, Object> map = new LinkedHashMap<String, Object>();
		map.put("appointmentDay", appointmentDay.toString());
		map.put("sendingDay", windowEnd.toLocalDate().toString());
		map.put("finished", finished);
		map.put("lastChecked", checked.toEpochMilli());
		map.put("due", due);
		map.put("sent", sent);
		map.put("unknown", unknown);
		map.put("waiting", new TreeMap<String, Integer>(waiting));
		map.put("notSent", new TreeMap<String, Integer>(notSent));
		return map;
	}

	/** For the log, without the reasons: in a small facility a reason could point to a client. */
	@Override
	public String toString() {
		int others = 0;
		for (int count : notSent.values()) {
			others += count;
		}
		return due + " clients due, " + sent + " accepted by the provider, " + unknown + " not known, " + others
		        + " not sent";
	}
}
