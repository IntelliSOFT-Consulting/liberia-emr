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

/** A request that brought no answer. The message is a short code and is safe to log. */
public class SmsHttpException extends Exception {

	private final boolean sent;

	/** @param sent whether the provider may have received the request */
	SmsHttpException(String code, boolean sent) {
		super(code);
		this.sent = sent;
	}

	/** @return false only when it is certain that the provider received nothing */
	public boolean isPossiblySent() {
		return sent;
	}
}
