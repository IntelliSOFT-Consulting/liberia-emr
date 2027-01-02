/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.viewlog;

import java.util.Objects;
import java.util.UUID;

/** One line of the log while its sitting lasts. Only the thread of {@link ViewLogWriter} changes it. */
final class ViewLine {

	final String uuid = UUID.randomUUID().toString();

	final int user;

	final int patient;

	/** Null for the client as a whole. */
	final Integer encounter;

	final Integer encounterType;

	final String roles;

	final Integer location;

	final long first;

	final long firstNanos;

	long last;

	long lastNanos;

	int ways;

	int answers;

	boolean written;

	/** Sent to the database before, with an unknown result. */
	boolean tried;

	boolean changed;

	/** What changed cannot wait for the next minute. */
	boolean soon;

	long savedNanos;

	ViewLine(ViewEvent event, int patient, Integer encounter, Integer encounterType) {
		this.user = event.user.getUserId();
		this.patient = patient;
		this.encounter = encounter;
		this.encounterType = encounterType;
		this.roles = event.roles;
		this.location = event.location;
		this.first = event.time;
		this.firstNanos = event.nanos;
		this.last = event.time;
		this.lastNanos = event.nanos;
		this.soon = true;
	}

	static String key(int user, int patient, Integer encounter) {
		return user + "/" + patient + "/" + (encounter == null ? 0 : encounter);
	}

	/**
	 * Whether the event belongs to this sitting. The length is measured with the running clock, not with the time
	 * of day. When that time was changed in between, a new line starts, so that the two times of a line agree.
	 */
	boolean covers(ViewEvent event, long sittingNanos, long clockNanos) {
		long ran = event.nanos - firstNanos;
		long shown = (event.time - first) * 1_000_000L;
		return event.nanos - lastNanos <= sittingNanos && Math.abs(shown - ran) <= clockNanos
		        && roles.equals(event.roles) && Objects.equals(location, event.location);
	}

	void add(ViewEvent event) {
		last = Math.max(last, event.time);
		lastNanos = Math.max(lastNanos, event.nanos);
		answers++;
		if ((ways | event.way) != ways) {
			ways |= event.way;
			soon = true;
		}
		changed = true;
	}
}
