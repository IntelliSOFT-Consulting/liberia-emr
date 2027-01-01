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

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Africa's Talking. The request is that of its official Node.js SDK 0.8.4 (lib/sms.js, lib/common.js):
 * a form to /version1/messaging with the key in the apiKey header, answered with 201. The answer's
 * shape and code 101 are in its help centre. The other codes are NOT verified with an official page:
 * see docs/runbooks/sms-gateway.md. Only 100 to 102 count as accepted.
 */
final class AfricasTalkingProvider extends AbstractHttpProvider {

	AfricasTalkingProvider(SmsProviders.Setup setup) {
		super(setup, "https://api.africastalking.com");
	}

	@Override
	public List<String> problems() {
		List<String> problems = super.problems();
		needUsername(problems, "the app's username");
		needSecret(problems, "the app's API key");
		return problems;
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		Map<String, String> form = new LinkedHashMap<String, String>();
		form.put("username", setup.credentials.getUsername());
		form.put("to", message.getTo());
		form.put("message", message.getText());
		if (!message.getSender().isEmpty()) {
			form.put("from", message.getSender());
		}
		form.put("bulkSMSMode", "1");
		SmsHttpResponse response;
		try {
			response = setup.http.request("POST", baseUrl + "/version1/messaging",
			    Collections.singletonMap("apiKey", setup.credentials.getSecret()), SmsHttp.FORM, SmsHttp.form(form));
		}
		catch (SmsHttpException e) {
			return SmsAnswers.ofException(e);
		}
		if (!response.isSuccess()) {
			return SmsAnswers.ofFailure(response, null);
		}
		JsonNode recipients = response.json().at("/SMSMessageData/Recipients");
		if (!recipients.isArray()) {
			return SmsAnswer.unknown("malformed-answer");
		}
		if (recipients.size() == 0) {
			return SmsAnswer.refused("no-recipient-accepted");
		}
		int code = recipients.get(0).path("statusCode").asInt(0);
		if (code >= 100 && code <= 102) {
			return SmsAnswer.accepted(SmsAnswers.safeId(recipients.get(0).path("messageId").asText(null), message));
		}
		// 500 and 501 are reported as its own or the operator's failure, which says nothing about the message.
		return code >= 400 && code != 500 && code != 501 ? SmsAnswer.refused("status-" + code) : SmsAnswer
		        .unknown("status-" + code);
	}
}
