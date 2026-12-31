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

import java.net.ServerSocket;
import java.net.Socket;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** What every HTTP adapter must do, whatever the provider. */
@RunWith(Parameterized.class)
public class SmsProviderContractTest {

	private static final String AT_REFUSED = "{\"SMSMessageData\":{\"Message\":\"Sent to 0/1\",\"Recipients\":[{\"statusCode\":403,"
	        + "\"number\":\"+231990000001\",\"status\":\"InvalidPhoneNumber\",\"messageId\":\"None\"}]}}";

	@Parameters(name = "{0}")
	public static Collection<Object[]> providers() {
		return Arrays.asList(new Object[][] {
		        { "africastalking", 201, "{\"SMSMessageData\":{\"Message\":\"Sent to 1/1\",\"Recipients\":[{\"statusCode\":101,"
		                + "\"number\":\"+231990000001\",\"status\":\"Success\",\"messageId\":\"ATXid_1\"}]}}", "ATXid_1",
		                201, AT_REFUSED, "status-403" },
		        { "orange", 201, "{\"outboundSMSMessageRequest\":{\"address\":[\"tel:+231990000001\"],\"senderAddress\":"
		                + "\"tel:+2310000\",\"resourceURL\":\"https://api.orange.com/smsmessaging/v1/outbound/tel:+2310000/"
		                + "requests/9d523078-1d3d-4c90-8984-7216e18deb97\"}}", "9d523078-1d3d-4c90-8984-7216e18deb97", 400,
		                "{\"requestError\":{\"serviceException\":{\"messageId\":\"SVC0004\",\"text\":\"No valid addresses "
		                        + "+231990000001\"}}}", "http-400:SVC0004" },
		        { "twilio", 201, "{\"sid\":\"SM00000000000000000000000000000001\",\"status\":\"queued\"}",
		                "SM00000000000000000000000000000001", 400,
		                "{\"code\":21211,\"message\":\"The 'To' number +231990000001 is not valid\",\"status\":400}",
		                "http-400:21211" },
		        { "infobip", 200, "{\"messages\":[{\"messageId\":\"ref-1\",\"status\":{\"groupId\":1,\"groupName\":\"PENDING\","
		                + "\"id\":26}}]}", "ref-1", 200,
		                "{\"messages\":[{\"messageId\":\"ref-1\",\"status\":{\"groupId\":5,\"groupName\":\"REJECTED\",\"id\":8}}]}",
		                "status-8" },
		        { "http", 200, "{\"code\":\"ok\",\"message_id\":\"77\"}", "77", 200,
		                "{\"code\":\"invalid_to\",\"message\":\"+231990000001 is wrong\"}", "invalid_to" } });
	}

	private final String id;

	private final StubSmsServer.Reply success;

	private final String messageId;

	private final StubSmsServer.Reply refusal;

	private final String refusalCode;

	private StubSmsServer server;

	private SmsTestSetup setup;

	public SmsProviderContractTest(String id, int status, String body, String messageId, int refusedStatus,
	    String refused, String refusalCode) {
		this.id = id;
		this.success = new StubSmsServer.Reply(status, body);
		this.messageId = messageId;
		this.refusal = new StubSmsServer.Reply(refusedStatus, refused);
		this.refusalCode = refusalCode;
	}

	@Before
	public void start() throws Exception {
		server = new StubSmsServer();
		setup = new SmsTestSetup(id, server.url());
		if ("twilio".equals(id)) {
			setup.environment.put(SmsCredentials.ENV_USERNAME, "AC00000000000000000000000000000001");
		}
		setup.properties.put(SmsSettings.GP_TEMPLATE, HttpTemplateProviderTest.TERMII);
	}

	@After
	public void stop() {
		server.close();
	}

	private SmsAnswer send() {
		SmsProvider provider = setup.provider();
		assertEquals(Collections.emptyList(), provider.problems());
		return provider.send(setup.message());
	}

	private void assertAnswer(SmsStatus status, String code, SmsAnswer answer) {
		assertEquals(status, answer.getStatus());
		assertEquals(code, answer.getCode());
		assertEquals("one attempt only", 1, server.calls.size());
		assertFalse(String.valueOf(answer.getCode()).contains("990000001"));
	}

	@Test
	public void success() {
		server.reply = success;
		SmsAnswer answer = send();
		assertAnswer(SmsStatus.ACCEPTED, null, answer);
		assertEquals(messageId, answer.getMessageId());
		assertEquals("POST", server.last().method);
	}

	@Test
	public void refusal() {
		server.reply = refusal;
		assertAnswer(SmsStatus.REFUSED, refusalCode, send());
	}

	@Test
	public void unauthorised() {
		server.reply = new StubSmsServer.Reply(401, "").header("WWW-Authenticate", "Basic realm=\"x\"");
		SmsAnswer answer = send();
		assertEquals(SmsStatus.REFUSED, answer.getStatus());
		assertEquals("http-401", answer.getCode());
	}

	@Test
	public void tooManyRequests() {
		server.reply = new StubSmsServer.Reply(429, "{}").header("Retry-After", "900");
		SmsAnswer answer = send();
		assertAnswer(SmsStatus.TRY_LATER, "http-429", answer);
		assertEquals(900, answer.getRetryAfterSeconds());
	}

	@Test
	public void serverErrorsMayHaveSent() {
		for (int status : new int[] { 500, 502, 503, 504 }) {
			server.calls.clear();
			server.reply = new StubSmsServer.Reply(status, "<html>oops</html>");
			assertAnswer(SmsStatus.UNKNOWN, "http-" + status, send());
		}
	}

	@Test
	public void aTimeOutMayHaveSent() {
		server.reply = new StubSmsServer.Reply(success.status, success.body).after(2500);
		assertAnswer(SmsStatus.UNKNOWN, "SocketTimeoutException", send());
	}

	@Test
	public void malformedAnswersMayHaveSent() {
		for (String body : new String[] { "", "not json", "[]", "{}", "{\"messages\":[]}", "\"text\"" }) {
			server.calls.clear();
			server.reply = new StubSmsServer.Reply(success.status, body);
			assertAnswer(SmsStatus.UNKNOWN, "malformed-answer", send());
		}
	}

	@Test
	public void redirectsAreNotFollowed() throws Exception {
		try (StubSmsServer elsewhere = new StubSmsServer()) {
			server.reply = new StubSmsServer.Reply(307, "").header("Location", elsewhere.url() + "/x");
			assertAnswer(SmsStatus.REFUSED, "http-307", send());
			assertEquals(0, elsewhere.calls.size());
		}
	}

	@Test
	public void nobodyListeningMeansNothingWasSent() {
		SmsProvider provider = setup.provider();
		server.close();
		SmsAnswer answer = provider.send(setup.message());
		assertEquals(SmsStatus.TRY_LATER, answer.getStatus());
		assertTrue(answer.getCode(), answer.getCode().endsWith("ConnectException"));
	}

	/** Left to itself the JDK repeats a POST once when the connection closes without an answer. */
	@Test
	public void aDroppedConnectionIsNotRepeated() throws Exception {
		AtomicInteger connections = new AtomicInteger();
		try (ServerSocket socket = new ServerSocket(0)) {
			Thread thread = new Thread(() -> {
				try {
					while (true) {
						try (Socket client = socket.accept()) {
							connections.incrementAndGet();
							client.setSoTimeout(200);
							byte[] buffer = new byte[8192];
							try {
								while (client.getInputStream().read(buffer) > 0) {
									continue;
								}
							}
							catch (java.net.SocketTimeoutException e) {
								// The whole request is in: hang up.
							}
						}
					}
				}
				catch (java.io.IOException e) {
					// closed
				}
			});
			thread.setDaemon(true);
			thread.start();
			SmsHttp http = new SmsHttp(SmsEndpointPolicy.fromEnvironment(setup.environment), 2000);
			try {
				http.request("POST", "http://127.0.0.1:" + socket.getLocalPort() + "/", Collections
				        .<String, String> emptyMap(), SmsHttp.JSON, "{}");
				throw new AssertionError("an answer from nowhere");
			}
			catch (SmsHttpException e) {
				assertTrue(e.isPossiblySent());
			}
			Thread.sleep(300);
		}
		assertEquals(1, connections.get());
	}

	@Test
	public void theHostMustBeAllowed() {
		setup.environment.put(SmsEndpointPolicy.ENV_ALLOWED_HOSTS, "sms.example.org");
		SmsProvider provider = setup.provider();
		assertTrue(provider.problems().toString(), provider.problems().toString().contains("not an allowed SMS host"));
		assertEquals(SmsStatus.TRY_LATER, provider.send(setup.message()).getStatus());
		assertEquals(0, server.calls.size() + server.tokenCalls.size());
	}

	@Test
	public void theSecretMustBeSet() {
		setup.environment.remove(SmsCredentials.ENV_SECRET);
		assertTrue(setup.provider().problems().toString().contains(SmsCredentials.ENV_SECRET));
	}
}
