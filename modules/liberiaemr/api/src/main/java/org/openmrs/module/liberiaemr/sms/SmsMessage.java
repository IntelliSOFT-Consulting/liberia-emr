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

/** What a provider adapter is given: checked, and in the one form every adapter can rely on. */
public final class SmsMessage {

	private final String to;

	private final String text;

	private final String sender;

	private final String reference;

	/**
	 * @param to E.164 with the plus sign
	 * @param sender the configured sender name, or empty
	 * @param reference our own id of the message, for a provider that accepts one
	 */
	public SmsMessage(String to, String text, String sender, String reference) {
		this.to = to;
		this.text = text;
		this.sender = sender == null ? "" : sender;
		this.reference = reference;
	}

	/** @return E.164 with the plus sign */
	public String getTo() {
		return to;
	}

	/** @return E.164 without the plus sign */
	public String getToDigits() {
		return to.substring(1);
	}

	public String getText() {
		return text;
	}

	public String getSender() {
		return sender;
	}

	public String getReference() {
		return reference;
	}

	@Override
	public String toString() {
		return "SmsMessage[" + reference + "]";
	}
}
