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

import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

/** What the adapters share: how HTTP itself answers, and what may be kept of a provider's words. */
final class SmsAnswers {

	private static final Pattern CODE = Pattern.compile("[A-Za-z0-9_.-]{1,50}");

	private static final Pattern ID = Pattern.compile("[A-Za-z0-9_.:@=+/-]{1,100}");

	private static final Pattern LONG_NUMBER = Pattern.compile("[0-9]{7,}");

	private SmsAnswers() {
	}

	/**
	 * Reads an answer that is not a 2xx.
	 * <ul>
	 * <li>429: refused unread, so it may be tried later.</li>
	 * <li>408 and every 5xx: a gateway in between may answer so after the message went on. Unknown.</li>
	 * <li>3xx: never followed. Any other 4xx: refused.</li>
	 * </ul>
	 *
	 * @param code the provider's own error code, or null
	 */
	static SmsAnswer ofFailure(SmsHttpResponse response, String code) {
		int status = response.getStatus();
		String reason = "http-" + status + (code == null ? "" : ":" + code);
		if (status == 429) {
			return SmsAnswer.tryLater(reason, response.getRetryAfterSeconds());
		}
		if (status == 408 || status >= 500 || status < 300) {
			return SmsAnswer.unknown(reason);
		}
		return SmsAnswer.refused(reason);
	}

	static SmsAnswer ofException(SmsHttpException e) {
		return e.isPossiblySent() ? SmsAnswer.unknown(e.getMessage()) : SmsAnswer.tryLater(e.getMessage(), 0);
	}

	/** @return the first of these places that holds a usable code, or null */
	static String code(JsonNode body, String... pointers) {
		for (String pointer : pointers) {
			String code = safeCode(body.at(pointer).asText(""));
			if (code != null) {
				return code;
			}
		}
		return null;
	}

	/** @return the value if it can only be a code: one short word, with no run of digits as long as a number */
	static String safeCode(String value) {
		return value != null && CODE.matcher(value).matches() && !LONG_NUMBER.matcher(value).find() ? value : null;
	}

	/** @return the provider's id, or null when it is unusable or carries the recipient's number */
	static String safeId(String value, SmsMessage message) {
		return value != null && ID.matcher(value).matches() && !value.contains(message.getToDigits()) ? value : null;
	}
}
