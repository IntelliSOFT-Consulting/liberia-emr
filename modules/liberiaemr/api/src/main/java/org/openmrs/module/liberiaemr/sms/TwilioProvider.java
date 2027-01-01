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
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Twilio Programmable Messaging, as in its published OpenAPI description
 * (github.com/twilio/twilio-oai, twilio_api_v2010.json): a form, basic auth, 201 with the message.
 */
final class TwilioProvider extends AbstractHttpProvider {

	private static final Pattern ACCOUNT = Pattern.compile("AC[0-9a-fA-F]{32}");

	private static final Pattern MESSAGING_SERVICE = Pattern.compile("MG[0-9a-fA-F]{32}");

	TwilioProvider(SmsProviders.Setup setup) {
		super(setup, "https://api.twilio.com");
	}

	@Override
	public List<String> problems() {
		List<String> problems = super.problems();
		if (!ACCOUNT.matcher(setup.credentials.getUsername()).matches()) {
			problems.add(SmsCredentials.ENV_USERNAME + " must be the Twilio Account SID (AC...)");
		}
		needSecret(problems, "the account's auth token");
		if (setup.settings.getSenderName().isEmpty()) {
			problems.add(SmsSettings.GP_SENDER_NAME + " is not set: Twilio needs a sender or a messaging service (MG...)");
		}
		return problems;
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		Map<String, String> form = new LinkedHashMap<String, String>();
		form.put("To", message.getTo());
		form.put(MESSAGING_SERVICE.matcher(message.getSender()).matches() ? "MessagingServiceSid" : "From",
		    message.getSender());
		form.put("Body", message.getText());
		SmsHttpResponse response;
		try {
			response = setup.http.request("POST", account() + "/Messages.json", authorization(), SmsHttp.FORM,
			    SmsHttp.form(form));
		}
		catch (SmsHttpException e) {
			return SmsAnswers.ofException(e);
		}
		JsonNode body = response.json();
		if (!response.isSuccess()) {
			return SmsAnswers.ofFailure(response, SmsAnswers.code(body, "/code"));
		}
		String sid = body.path("sid").asText("");
		if (sid.isEmpty()) {
			return SmsAnswer.unknown("malformed-answer");
		}
		String status = body.path("status").asText("");
		if ("failed".equals(status) || "undelivered".equals(status) || "canceled".equals(status)) {
			return SmsAnswer.refused("status-" + status);
		}
		return SmsAnswer.accepted(SmsAnswers.safeId(sid, message));
	}

	@Override
	public Map<String, Object> balance() throws SmsHttpException {
		SmsHttpResponse response = setup.http.request("GET", account() + "/Balance.json", authorization(), null, null);
		JsonNode body = response.json();
		if (!response.isSuccess() || !body.has("balance")) {
			throw new SmsHttpException(response.isSuccess() ? "malformed-answer" : "http-" + response.getStatus(), false);
		}
		Map<String, Object> balance = new LinkedHashMap<String, Object>();
		balance.put("balance", body.path("balance").asText());
		balance.put("currency", body.path("currency").asText());
		return balance;
	}

	private String account() {
		return baseUrl + "/2010-04-01/Accounts/" + SmsHttp.encode(setup.credentials.getUsername());
	}

	private Map<String, String> authorization() {
		return Collections.singletonMap("Authorization", setup.credentials.basic());
	}
}
