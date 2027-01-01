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

import java.io.IOException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;

/** A provider's answer. Its body can repeat the number and the text, so it is never logged. */
final class SmsHttpResponse {

	static final ObjectMapper JSON = new ObjectMapper();

	private final int status;

	private final String body;

	private final long retryAfterSeconds;

	SmsHttpResponse(int status, String body, long retryAfterSeconds) {
		this.status = status;
		this.body = body;
		this.retryAfterSeconds = retryAfterSeconds;
	}

	int getStatus() {
		return status;
	}

	long getRetryAfterSeconds() {
		return retryAfterSeconds;
	}

	boolean isSuccess() {
		return status >= 200 && status < 300;
	}

	/** @return the body as JSON; a missing node when it is not JSON */
	JsonNode json() {
		try {
			JsonNode node = JSON.readTree(body);
			return node == null ? MissingNode.getInstance() : node;
		}
		catch (IOException e) {
			return MissingNode.getInstance();
		}
	}

	@Override
	public String toString() {
		return "SmsHttpResponse[" + status + "]";
	}
}
