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
 * One message a caller asks the gateway to send. {@link #toString()} leaves out the number, the
 * text and the key, so a request that ends up in a log says nothing about a person.
 */
public final class SmsRequest {

	private final SmsPurpose purpose;

	private final String key;

	private final String phoneNumber;

	private final String text;

	private final SmsConsent consent;

	/**
	 * @param purpose why it is sent; required
	 * @param key names this one message for ever, for example "reminder:" + appointment uuid + ":" +
	 *            date; required. The gateway sends at most one message for a key, whoever asks and
	 *            however often. Only a hash of it is stored
	 * @param phoneNumber as it was recorded; the gateway brings it into international form
	 * @param text the finished text
	 * @param consent the caller's decision; null means no
	 */
	public SmsRequest(SmsPurpose purpose, String key, String phoneNumber, String text, SmsConsent consent) {
		if (purpose == null) {
			throw new IllegalArgumentException("An SMS needs a purpose");
		}
		if (key == null || key.trim().isEmpty()) {
			throw new IllegalArgumentException("An SMS needs a key, so that it is never sent twice");
		}
		this.purpose = purpose;
		this.key = key.trim();
		this.phoneNumber = phoneNumber;
		this.text = text;
		this.consent = consent;
	}

	public SmsPurpose getPurpose() {
		return purpose;
	}

	public String getKey() {
		return key;
	}

	public String getPhoneNumber() {
		return phoneNumber;
	}

	public String getText() {
		return text;
	}

	public SmsConsent getConsent() {
		return consent;
	}

	@Override
	public String toString() {
		return "SmsRequest[" + purpose + "]";
	}
}
