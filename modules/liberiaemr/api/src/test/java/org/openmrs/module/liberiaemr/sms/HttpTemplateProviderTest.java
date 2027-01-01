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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Map;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

public class HttpTemplateProviderTest {

	/** The example of docs/runbooks/sms-gateway.md. */
	static final String TERMII = "{\"path\":\"/api/sms/send\",\"format\":\"json\",\"authentication\":{\"type\":\"none\"},"
	        + "\"body\":{\"api_key\":\"{{secret}}\",\"to\":\"{{toDigits}}\",\"from\":\"{{sender}}\",\"sms\":\"{{text}}\","
	        + "\"type\":\"plain\",\"channel\":\"generic\"},\"response\":{\"successPath\":\"/code\",\"successValues\":[\"ok\"],"
	        + "\"idPath\":\"/message_id\",\"errorPath\":\"/code\"}}";

	private static final String BODY = "\"body\":{\"to\":\"{{to}}\",\"text\":\"{{text}}\"}";

	private static final String RESPONSE = "\"response\":{\"idPath\":\"/id\"}";

	private StubSmsServer server;

	private SmsTestSetup setup;

	@Before
	public void start() throws Exception {
		server = new StubSmsServer();
		setup = new SmsTestSetup("http", server.url());
	}

	@After
	public void stop() {
		server.close();
	}

	private SmsAnswer send(String template) {
		setup.properties.put(SmsSettings.GP_TEMPLATE, template);
		SmsProvider provider = setup.provider();
		assertEquals("[]", provider.problems().toString());
		return provider.send(setup.message());
	}

	private static String template(String authentication) {
		return "{\"path\":\"/send\",\"authentication\":" + authentication + "," + BODY + "," + RESPONSE + "}";
	}

	@Test
	public void valuesCannotChangeTheJson() throws Exception {
		send(TERMII);
		JsonNode body = new ObjectMapper().readTree(server.last().body);
		assertEquals(SmsTestSetup.TEXT, body.path("sms").asText());
		assertEquals(SmsTestSetup.SECRET, body.path("api_key").asText());
		assertEquals("231990000001", body.path("to").asText());
		assertEquals(6, body.size());
	}

	@Test
	public void valuesCannotChangeAForm() throws Exception {
		send("{\"path\":\"/{{sender}}/send\",\"format\":\"form\",\"headers\":{\"X-Ref\":\"{{reference}}\"},"
		        + "\"authentication\":{\"type\":\"none\"}," + BODY + "," + RESPONSE + "}");
		Map<String, String> form = SmsProviderRequestTest.form(server.last().body);
		assertEquals(2, form.size());
		assertEquals(SmsTestSetup.TEXT, form.get("text"));
		assertEquals("/MOH%20Test/send", server.last().uri);
		assertEquals("ref-1", server.last().headers.getFirst("X-Ref"));
	}

	@Test
	public void aHeaderCannotBeSplit() {
		setup.environment.put(SmsCredentials.ENV_SECRET, "a\r\nX-Other: b");
		SmsAnswer answer = send(template("{\"type\":\"header\",\"header\":\"X-Key\"}"));
		assertEquals("SmsAnswer[TRY_LATER, invalid-request]", answer.toString());
		assertEquals(0, server.calls.size());
	}

	@Test
	public void authentication() {
		send(template("{\"type\":\"basic\"}"));
		assertTrue(server.last().headers.getFirst("Authorization").startsWith("Basic "));
		send(template("{\"type\":\"bearer\"}"));
		assertEquals("Bearer " + SmsTestSetup.SECRET, server.last().headers.getFirst("Authorization"));
		send(template("{\"type\":\"header\",\"header\":\"Authorization\",\"prefix\":\"Token \"}"));
		assertEquals("Token " + SmsTestSetup.SECRET, server.last().headers.getFirst("Authorization"));
		send(template("{\"type\":\"none\"}"));
		assertFalse(server.last().headers.containsKey("Authorization"));
		send(template("{\"type\":\"oauth2\",\"tokenUrl\":\"" + server.url() + "/token\",\"scope\":\"sms\"}"));
		assertEquals("Bearer tok-1", server.last().headers.getFirst("Authorization"));
		assertEquals("grant_type=client_credentials&scope=sms", server.tokenCalls.get(0).body);
	}

	@Test
	public void theTokenAddressMustBeAllowedToo() {
		setup.properties.put(SmsSettings.GP_TEMPLATE, template("{\"type\":\"oauth2\",\"tokenUrl\":\"https://evil.example/t\"}"));
		assertTrue(setup.provider().problems().toString().contains("'evil.example' is not an allowed SMS host"));
	}

	@Test
	public void answers() {
		String statusOnly = "{\"path\":\"/send\",\"authentication\":{\"type\":\"none\"}," + BODY
		        + ",\"response\":{\"statusOnly\":true,\"tryLaterStatuses\":[402]}}";
		server.reply = new StubSmsServer.Reply(202, "");
		assertEquals(SmsStatus.ACCEPTED, send(statusOnly).getStatus());
		server.reply = new StubSmsServer.Reply(402, "");
		assertEquals("SmsAnswer[TRY_LATER, http-402]", send(statusOnly).toString());
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"231990000001\"}");
		assertEquals("a number is not a code", "SmsAnswer[REFUSED, not-successful]", send(TERMII).toString());
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"ok\",\"message_id\":\"to-231990000001\"}");
		assertEquals("an id with the number is dropped", null, send(TERMII).getMessageId());
	}

	@Test
	public void mistakesAreNamed() {
		assertWrong("", "no template");
		assertWrong("{", "not valid JSON");
		assertWrong("[]", "must be an object");
		assertWrong(template("{\"type\":\"magic\"}"), "authentication.type");
		assertWrong(template("{\"type\":\"none\",\"key\":\"x\"}"), "authentication may hold only");
		String none = "\"authentication\":{\"type\":\"none\"},";
		assertWrong("{\"path\":\"@evil.example/\"," + none + BODY + "," + RESPONSE + "}", "path must start");
		assertWrong("{\"path\":\"/s?text={{text}}\"," + none + BODY + "," + RESPONSE + "}", "path may use only");
		assertWrong("{\"path\":\"/s?key={{secret}}\"," + none + BODY + "," + RESPONSE + "}", "path may use only");
		assertWrong("{\"method\":\"GET\",\"path\":\"/s\"," + none + BODY + "," + RESPONSE + "}", "POST or PUT");
		assertWrong("{\"path\":\"/s\"," + none + "\"body\":{\"to\":\"{{to}}\"}," + RESPONSE + "}", "must use {{text}}");
		assertWrong("{\"path\":\"/s\"," + none + "\"body\":{\"to\":\"{{phone}}\"}," + RESPONSE + "}", "body may use only");
		assertWrong("{\"path\":\"/s\",\"headers\":{\"Authorization\":\"Key x\"}," + none + BODY + "," + RESPONSE + "}",
		    "for a key use authentication");
		assertWrong("{\"path\":\"/s\",\"format\":\"form\"," + none
		        + "\"body\":{\"to\":\"{{to}}\",\"text\":\"{{text}}\",\"a\":{}}," + RESPONSE + "}", "nested");
		assertWrong("{\"path\":\"/s\"," + none + BODY + ",\"response\":{}}", "successPath or idPath");
		assertWrong("{\"path\":\"/s\"," + none + BODY + ",\"response\":{\"idPath\":\"id\"}}", "JSON pointer");
		assertWrong("{\"path\":\"/s\"," + none + BODY + ",\"response\":{\"idPath\":\"/id\",\"tryLaterStatuses\":[500]}}",
		    "4xx only");
	}

	private static void assertWrong(String template, String expected) {
		try {
			SmsHttpTemplate.parse(template);
		}
		catch (IllegalArgumentException e) {
			assertTrue(e.getMessage(), e.getMessage().contains(expected));
			return;
		}
		fail("accepted: " + template);
	}
}
