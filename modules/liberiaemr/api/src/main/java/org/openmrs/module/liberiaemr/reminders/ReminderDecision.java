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

/**
 * May this client be reminded of this appointment? The number comes with a yes only, so that the number that
 * was checked is the number that is used. {@link #toString()} leaves both the number and the reason out,
 * because a reason such as REFUSED is an answer the client gave.
 */
public final class ReminderDecision {

	private final ReminderReason reason;

	private final String phoneNumber;

	private ReminderDecision(ReminderReason reason, String phoneNumber) {
		this.reason = reason;
		this.phoneNumber = phoneNumber;
	}

	static ReminderDecision yes(String phoneNumber) {
		return new ReminderDecision(ReminderReason.ALLOWED, phoneNumber);
	}

	static ReminderDecision no(ReminderReason reason) {
		if (reason == null || reason == ReminderReason.ALLOWED) {
			throw new IllegalArgumentException("A refusal needs its reason");
		}
		return new ReminderDecision(reason, null);
	}

	public boolean isAllowed() {
		return reason == ReminderReason.ALLOWED;
	}

	/** For counting. Never log it next to a client or an appointment. */
	public ReminderReason getReason() {
		return reason;
	}

	/** @return the number as it was registered, or null when no reminder may be sent */
	public String getPhoneNumber() {
		return phoneNumber;
	}

	@Override
	public String toString() {
		return "ReminderDecision";
	}
}
