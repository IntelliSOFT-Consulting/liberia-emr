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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.net.URLDecoder;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** What each adapter puts on the wire, as its provider documents it. */
public class SmsProviderRequestTest {

	private static final String TWILIO_ACCOUNT = "AC00000000000000000000000000000001";

	private StubSmsServer server;

	@Before
	public void start() throws Exception {
		server = new StubSmsServer();
	}

	@After
	public void stop() {
		server.close();
	}

	static Map<String, String> form(String body) throws Exception {
		Map<String, String> fields = new LinkedHashMap<String, String>();
		for (String pair : body.split("&")) {
			String[] parts = pair.split("=", 2);
			fields.put(URLDecoder.decode(parts[0], "UTF-8"), URLDecoder.decode(parts[1], "UTF-8"));
		}
		return fields;
	}

	private static String basic(String user) throws Exception {
		return "Basic " + Base64.getEncoder().encodeToString((user + ":" + SmsTestSetup.SECRET).getBytes("UTF-8"));
	}

	@Test
	public void africasTalking() throws Exception {
		SmsTestSetup setup = new SmsTestSetup("africastalking", server.url() + "/");
		setup.provider().send(setup.message());
		assertEquals("/version1/messaging", server.last().uri);
		assertEquals(SmsTestSetup.SECRET, server.last().headers.getFirst("apiKey"));
		assertEquals("application/x-www-form-urlencoded", server.last().headers.getFirst("Content-Type"));
		Map<String, String> form = form(server.last().body);
		assertEquals("account", form.get("username"));
		assertEquals(SmsTestSetup.NUMBER, form.get("to"));
		assertEquals(SmsTestSetup.TEXT, form.get("message"));
		assertEquals("MOH Test", form.get("from"));
		assertEquals("1", form.get("bulkSMSMode"));
	}

	@Test
	public void orange() throws Exception {
		SmsTestSetup setup = new SmsTestSetup("orange", server.url());
		SmsProvider provider = setup.provider();
		provider.send(setup.message());
		provider.send(setup.message());
		assertEquals("one token for both", 1, server.tokenCalls.size());
		assertEquals("/oauth/v3/token", server.tokenCalls.get(0).uri);
		assertEquals(basic("account"), server.tokenCalls.get(0).headers.getFirst("Authorization"));
		assertEquals("grant_type=client_credentials", server.tokenCalls.get(0).body);
		assertEquals("/smsmessaging/v1/outbound/tel%3A%2B2310000/requests", server.last().uri);
		assertEquals("Bearer tok-1", server.last().headers.getFirst("Authorization"));
		JsonNode request = new ObjectMapper().readTree(server.last().body).path("outboundSMSMessageRequest");
		assertEquals("tel:" + SmsTestSetup.NUMBER, request.path("address").asText());
		assertEquals("tel:+2310000", request.path("senderAddress").asText());
		assertEquals("MOH Test", request.path("senderName").asText());
		assertEquals(SmsTestSetup.TEXT, request.at("/outboundSMSTextMessage/message").asText());
	}

	@Test
	public void orange_shouldTakeANewTokenOnceWhenTheOldOneRanOut() {
		SmsTestSetup setup = new SmsTestSetup("orange", server.url());
		server.next.add(new StubSmsServer.Reply(401, "{\"code\":42,\"message\":\"Expired credentials\"}"));
		server.reply = new StubSmsServer.Reply(201,
		        "{\"outboundSMSMessageRequest\":{\"resourceURL\":\"https://x/requests/abc\"}}");
		SmsAnswer answer = setup.provider().send(setup.message());
		assertEquals(SmsStatus.ACCEPTED, answer.getStatus());
		assertEquals("abc", answer.getMessageId());
		assertEquals(2, server.tokenCalls.size());
		assertEquals(2, server.calls.size());
	}

	@Test
	public void orange_shouldSendNothingWithoutAToken() {
		SmsTestSetup setup = new SmsTestSetup("orange", server.url());
		server.token = new StubSmsServer.Reply(401, "");
		assertEquals("SmsAnswer[REFUSED, token-http-401]", setup.provider().send(setup.message()).toString());
		server.token = new StubSmsServer.Reply(503, "");
		assertEquals("SmsAnswer[TRY_LATER, token-http-503]", setup.provider().send(setup.message()).toString());
		server.token = new StubSmsServer.Reply(200, "nonsense");
		assertEquals("SmsAnswer[REFUSED, token-malformed-answer]", setup.provider().send(setup.message()).toString());
		assertEquals(0, server.calls.size());
	}

	@Test
	public void orange_shouldReadTheBalance() throws Exception {
		SmsTestSetup setup = new SmsTestSetup("orange", server.url());
		server.reply = new StubSmsServer.Reply(200, "[{\"country\":\"LBR\",\"offerName\":\"SMS_OCB\",\"availableUnits\":12,"
		        + "\"status\":\"ACTIVE\",\"expirationDate\":\"2027-02-01T00:00:00Z\"}]");
		assertEquals("{LBR SMS_OCB=12 messages, ACTIVE, until 2027-02-01T00:00:00Z}", setup.provider().balance().toString());
		assertEquals("/sms/admin/v1/contracts", server.last().uri);
	}

	@Test
	public void twilio() throws Exception {
		SmsTestSetup setup = new SmsTestSetup("twilio", server.url());
		setup.environment.put(SmsCredentials.ENV_USERNAME, TWILIO_ACCOUNT);
		setup.provider().send(setup.message());
		assertEquals("/2010-04-01/Accounts/" + TWILIO_ACCOUNT + "/Messages.json", server.last().uri);
		assertEquals(basic(TWILIO_ACCOUNT), server.last().headers.getFirst("Authorization"));
		Map<String, String> form = form(server.last().body);
		assertEquals(SmsTestSetup.NUMBER, form.get("To"));
		assertEquals("MOH Test", form.get("From"));
		assertEquals(SmsTestSetup.TEXT, form.get("Body"));

		String service = "MG00000000000000000000000000000001";
		setup.properties.put(SmsSettings.GP_SENDER_NAME, service);
		setup.provider().send(setup.message());
		assertEquals(service, form(server.last().body).get("MessagingServiceSid"));
		assertNull(form(server.last().body).get("From"));

		server.reply = new StubSmsServer.Reply(200, "{\"balance\":\"4.20\",\"currency\":\"USD\"}");
		assertEquals("{balance=4.20, currency=USD}", setup.provider().balance().toString());
	}

	@Test
	public void infobip() throws Exception {
		SmsTestSetup setup = new SmsTestSetup("infobip", server.url());
		setup.provider().send(setup.message());
		assertEquals("/sms/3/messages", server.last().uri);
		assertEquals("App " + SmsTestSetup.SECRET, server.last().headers.getFirst("Authorization"));
		JsonNode message = new ObjectMapper().readTree(server.last().body).at("/messages/0");
		assertEquals("MOH Test", message.path("sender").asText());
		assertEquals("231990000001", message.at("/destinations/0/to").asText());
		assertEquals("ref-1", message.at("/destinations/0/messageId").asText());
		assertEquals(SmsTestSetup.TEXT, message.at("/content/text").asText());
	}

	@Test
	public void eachProviderNamesWhatIsMissing() {
		SmsTestSetup twilio = new SmsTestSetup("twilio", "");
		twilio.properties.put(SmsSettings.GP_SENDER_NAME, "");
		assertTrue(twilio.provider().problems().toString(), twilio.provider().problems().size() == 3);
		assertTrue(new SmsTestSetup("infobip", "").provider().problems().toString().contains("baseUrl is not set"));
		SmsTestSetup orange = new SmsTestSetup("orange", server.url());
		orange.properties.put(SmsSettings.GP_SENDER_NAME, "Longer than eleven");
		assertTrue(orange.provider().problems().toString().contains("11 letters"));
		assertNull(SmsProviders.create("other", null));
	}
}
