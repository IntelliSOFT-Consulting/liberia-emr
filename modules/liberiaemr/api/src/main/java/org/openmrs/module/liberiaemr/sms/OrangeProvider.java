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
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Orange SMS API for Africa and the Middle East, which includes Liberia
 * (developer.orange.com/apis/sms/getting-started). A message goes from the country's sender number,
 * 2310000 for Liberia; a sender name is shown instead once Orange has approved it.
 */
final class OrangeProvider extends AbstractHttpProvider {

	OrangeProvider(SmsProviders.Setup setup) {
		super(setup, "https://api.orange.com");
	}

	@Override
	public List<String> problems() {
		List<String> problems = super.problems();
		needUsername(problems, "the application's client id");
		needSecret(problems, "the application's client secret");
		if (!setup.settings.getOrangeSender().matches("[1-9][0-9]{4,14}")) {
			problems.add(SmsSettings.GP_ORANGE_SENDER + " must be digits only, such as 2310000");
		}
		if (!setup.settings.getSenderName().matches("[A-Za-z0-9 ]{0,11}")) {
			problems.add(SmsSettings.GP_SENDER_NAME + " for Orange has up to 11 letters, digits and spaces");
		}
		return problems;
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		String sender = "tel:+" + setup.settings.getOrangeSender();
		ObjectNode root = SmsHttpResponse.JSON.createObjectNode();
		ObjectNode request = root.putObject("outboundSMSMessageRequest");
		request.put("address", "tel:" + message.getTo());
		request.put("senderAddress", sender);
		if (!message.getSender().isEmpty()) {
			request.put("senderName", message.getSender());
		}
		request.putObject("outboundSMSTextMessage").put("message", message.getText());
		SmsHttpResponse response;
		try {
			response = authorised("POST", "/smsmessaging/v1/outbound/" + SmsHttp.encode(sender) + "/requests",
			    root.toString());
		}
		catch (SmsTokens.TokenException e) {
			return e.getAnswer();
		}
		catch (SmsHttpException e) {
			return SmsAnswers.ofException(e);
		}
		JsonNode body = response.json();
		if (!response.isSuccess()) {
			return SmsAnswers.ofFailure(response, SmsAnswers.code(body, "/requestError/serviceException/messageId",
			    "/requestError/policyException/messageId", "/code"));
		}
		// ".../outbound/tel:+2310000/requests/<id>"
		String resource = body.at("/outboundSMSMessageRequest/resourceURL").asText("");
		if (resource.isEmpty()) {
			return SmsAnswer.unknown("malformed-answer");
		}
		return SmsAnswer.accepted(SmsAnswers.safeId(resource.substring(resource.lastIndexOf('/') + 1), message));
	}

	/** One line for each country with a contract: units left, status and expiry. */
	@Override
	public Map<String, Object> balance() throws SmsHttpException {
		SmsHttpResponse response;
		try {
			response = authorised("GET", "/sms/admin/v1/contracts", null);
		}
		catch (SmsTokens.TokenException e) {
			throw new SmsHttpException(e.getMessage(), false);
		}
		JsonNode contracts = response.json();
		if (!response.isSuccess() || !contracts.isArray()) {
			throw new SmsHttpException(response.isSuccess() ? "malformed-answer" : "http-" + response.getStatus(), false);
		}
		Map<String, Object> balance = new LinkedHashMap<String, Object>();
		for (JsonNode contract : contracts) {
			balance.put(contract.path("country").asText("") + " " + contract.path("offerName").asText(""), contract.path(
			    "availableUnits").asText("?")
			        + " messages, " + contract.path("status").asText("?") + ", until "
			        + contract.path("expirationDate").asText("?"));
		}
		return balance;
	}

	/** Orange answers 401 to a token that ran out, before it reads the message: one new token, one repeat. */
	private SmsHttpResponse authorised(String method, String path, String body) throws SmsHttpException,
	        SmsTokens.TokenException {
		for (int attempt = 1;; attempt++) {
			String token = setup.tokens.get(setup.http, baseUrl + "/oauth/v3/token", setup.credentials, null);
			SmsHttpResponse response = setup.http.request(method, baseUrl + path,
			    Collections.singletonMap("Authorization", "Bearer " + token), SmsHttp.JSON, body);
			if (response.getStatus() != 401) {
				return response;
			}
			setup.tokens.forget();
			if (attempt == 2) {
				return response;
			}
		}
	}
}
