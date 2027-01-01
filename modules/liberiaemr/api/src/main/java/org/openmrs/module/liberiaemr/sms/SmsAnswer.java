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
 * What a provider adapter says about one attempt. The difference that matters: TRY_LATER promises
 * that nothing was sent, UNKNOWN does not. When in doubt an adapter answers UNKNOWN.
 */
public final class SmsAnswer {

	private final SmsStatus status;

	private final String messageId;

	private final String code;

	private final long retryAfterSeconds;

	private SmsAnswer(SmsStatus status, String messageId, String code, long retryAfterSeconds) {
		this.status = status;
		this.messageId = messageId;
		this.code = code;
		this.retryAfterSeconds = retryAfterSeconds;
	}

	/** @param messageId the provider's id, or null when it gives none */
	public static SmsAnswer accepted(String messageId) {
		return new SmsAnswer(SmsStatus.ACCEPTED, messageId, null, 0);
	}

	/** @param code a short code, never the provider's sentence: that may repeat the number or the text */
	public static SmsAnswer refused(String code) {
		return new SmsAnswer(SmsStatus.REFUSED, null, code, 0);
	}

	/** Only when it is certain that nothing was sent. */
	public static SmsAnswer tryLater(String code, long retryAfterSeconds) {
		return new SmsAnswer(SmsStatus.TRY_LATER, null, code, retryAfterSeconds);
	}

	public static SmsAnswer unknown(String code) {
		return new SmsAnswer(SmsStatus.UNKNOWN, null, code, 0);
	}

	public SmsStatus getStatus() {
		return status;
	}

	public String getMessageId() {
		return messageId;
	}

	public String getCode() {
		return code;
	}

	/** What the provider asked us to wait, or 0. */
	public long getRetryAfterSeconds() {
		return retryAfterSeconds;
	}

	@Override
	public String toString() {
		return "SmsAnswer[" + status + (code == null ? "" : ", " + code) + "]";
	}
}
