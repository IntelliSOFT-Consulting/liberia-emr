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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * OAuth2 client credentials (RFC 6749 section 4.4) with the client in a basic auth header, as Orange
 * documents it. The token is kept in memory until a minute before it expires. One instance belongs to
 * one configuration: the service makes a new one when the provider, an address or the account changes.
 */
final class SmsTokens {

	/** The token could not be had. No message was sent, so the answer is never UNKNOWN. */
	static final class TokenException extends Exception {

		private final SmsAnswer answer;

		TokenException(SmsAnswer answer) {
			super(answer.getCode());
			this.answer = answer;
		}

		SmsAnswer getAnswer() {
			return answer;
		}
	}

	private String token;

	private long expires;

	synchronized String get(SmsHttp http, String url, SmsCredentials credentials, String scope) throws TokenException {
		if (token != null && System.currentTimeMillis() < expires) {
			return token;
		}
		token = null;
		Map<String, String> form = new LinkedHashMap<String, String>();
		form.put("grant_type", "client_credentials");
		if (scope != null && !scope.isEmpty()) {
			form.put("scope", scope);
		}
		SmsHttpResponse response;
		try {
			response = http.request("POST", url, Collections.singletonMap("Authorization", credentials.basic()),
			    SmsHttp.FORM, SmsHttp.form(form));
		}
		catch (SmsHttpException e) {
			throw new TokenException(SmsAnswer.tryLater("token-" + e.getMessage(), 0));
		}
		int status = response.getStatus();
		if (status == 408 || status == 429 || status >= 500) {
			throw new TokenException(SmsAnswer.tryLater("token-http-" + status, response.getRetryAfterSeconds()));
		}
		JsonNode body = response.json();
		String received = body.path("access_token").asText("");
		if (!response.isSuccess() || received.isEmpty()) {
			throw new TokenException(SmsAnswer.refused(response.isSuccess() ? "token-malformed-answer" : "token-http-"
			        + status));
		}
		// Orange sends expires_in as a string; asLong reads both. Without it the token is used once.
		expires = System.currentTimeMillis() + (body.path("expires_in").asLong(0) - 60) * 1000;
		token = received;
		return received;
	}

	synchronized void forget() {
		token = null;
	}
}
