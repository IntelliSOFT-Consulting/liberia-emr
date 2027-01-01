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
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Infobip SMS API version 3, as in its quickstart and its official Java client: JSON to
 * /sms/3/messages with "Authorization: App key". Each account has its own address. Our reference goes
 * along as messageId, so Infobip can refuse a repeat too.
 */
final class InfobipProvider extends AbstractHttpProvider {

	InfobipProvider(SmsProviders.Setup setup) {
		super(setup, "");
	}

	@Override
	public List<String> problems() {
		List<String> problems = super.problems();
		needSecret(problems, "the API key");
		if (setup.settings.getSenderName().isEmpty()) {
			problems.add(SmsSettings.GP_SENDER_NAME + " is not set: Infobip needs a sender");
		}
		return problems;
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		ObjectNode root = SmsHttpResponse.JSON.createObjectNode();
		ObjectNode sms = root.putArray("messages").addObject();
		sms.put("sender", message.getSender());
		sms.putArray("destinations").addObject().put("to", message.getToDigits())
		        .put("messageId", message.getReference());
		sms.putObject("content").put("text", message.getText());
		SmsHttpResponse response;
		try {
			response = setup.http.request("POST", baseUrl + "/sms/3/messages",
			    Collections.singletonMap("Authorization", "App " + setup.credentials.getSecret()), SmsHttp.JSON,
			    root.toString());
		}
		catch (SmsHttpException e) {
			return SmsAnswers.ofException(e);
		}
		JsonNode body = response.json();
		if (!response.isSuccess()) {
			return SmsAnswers.ofFailure(response, SmsAnswers.code(body, "/errorCode",
			    "/requestError/serviceException/messageId"));
		}
		JsonNode status = body.at("/messages/0/status");
		switch (status.path("groupId").asInt(-1)) {
			case 0: // OK
			case 1: // PENDING
			case 3: // DELIVERED
				return SmsAnswer.accepted(SmsAnswers.safeId(body.at("/messages/0/messageId").asText(null), message));
			case 2: // UNDELIVERABLE
			case 4: // EXPIRED
			case 5: // REJECTED
				return SmsAnswer.refused("status-" + status.path("id").asInt(0));
			default:
				return SmsAnswer.unknown("malformed-answer");
		}
	}
}
