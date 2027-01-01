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

import java.util.Date;

/** The answer to a request to send. It holds no phone number and no text. */
public class SmsResult {

	/** Reasons of {@link SmsStatus#NOT_SENT}; the other statuses carry the provider's code. */
	public static final String REASON_OFF = "SWITCHED_OFF";

	public static final String REASON_NO_CONSENT = "NO_CONSENT";

	public static final String REASON_NOT_CONFIGURED = "NOT_CONFIGURED";

	public static final String REASON_INVALID_NUMBER = "INVALID_NUMBER";

	public static final String REASON_COUNTRY = "COUNTRY_NOT_ALLOWED";

	public static final String REASON_INVALID_TEXT = "INVALID_TEXT";

	/** The limit for a minute or a day is reached; the key may be offered again later. */
	public static final String REASON_LIMIT = "LIMIT_REACHED";

	/** An earlier attempt said "later", and it is not yet later. */
	public static final String REASON_WAITING = "WAITING";

	private final SmsStatus status;

	private final String reason;

	private final String provider;

	private final String providerMessageId;

	private final String uuid;

	private final String maskedNumber;

	private final Date nextAttempt;

	private final boolean alreadyHandled;

	SmsResult(SmsStatus status, String reason, String provider, String providerMessageId, String uuid,
	    String maskedNumber, Date nextAttempt, boolean alreadyHandled) {
		this.status = status;
		this.reason = reason;
		this.provider = provider;
		this.providerMessageId = providerMessageId;
		this.uuid = uuid;
		this.maskedNumber = maskedNumber;
		this.nextAttempt = nextAttempt;
		this.alreadyHandled = alreadyHandled;
	}

	static SmsResult notSent(String reason, Date nextAttempt) {
		return new SmsResult(SmsStatus.NOT_SENT, reason, null, null, null, null, nextAttempt, false);
	}

	public SmsStatus getStatus() {
		return status;
	}

	public String getReason() {
		return reason;
	}

	public String getProvider() {
		return provider;
	}

	/** The provider's own id for the message, or null. */
	public String getProviderMessageId() {
		return providerMessageId;
	}

	/** The send record's uuid; null when nothing was recorded. */
	public String getUuid() {
		return uuid;
	}

	public String getMaskedNumber() {
		return maskedNumber;
	}

	/** From when the same key may be offered again; null when that makes no sense. */
	public Date getNextAttempt() {
		return nextAttempt;
	}

	/** True when this is the outcome of an earlier call with the same key: this call sent nothing. */
	public boolean isAlreadyHandled() {
		return alreadyHandled;
	}

	@Override
	public String toString() {
		return "SmsResult[" + status + (reason == null ? "" : ", " + reason) + "]";
	}
}
