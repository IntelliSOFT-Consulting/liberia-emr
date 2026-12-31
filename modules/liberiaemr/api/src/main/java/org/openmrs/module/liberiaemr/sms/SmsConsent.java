/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sms;

/**
 * The caller's decision whether this person may be sent this message. The gateway does not know the
 * consent rules and never guesses: it sends only on {@link #given()}. No decision (null) means no.
 */
public final class SmsConsent {

	private static final SmsConsent GIVEN = new SmsConsent(true);

	private static final SmsConsent NOT_GIVEN = new SmsConsent(false);

	private final boolean given;

	private SmsConsent(boolean given) {
		this.given = given;
	}

	/** The caller has checked, for this message, that the person agreed to it. */
	public static SmsConsent given() {
		return GIVEN;
	}

	/** Refused, withdrawn, never asked, or not known. */
	public static SmsConsent notGiven() {
		return NOT_GIVEN;
	}

	static boolean isGiven(SmsConsent consent) {
		return consent != null && consent.given;
	}
}
