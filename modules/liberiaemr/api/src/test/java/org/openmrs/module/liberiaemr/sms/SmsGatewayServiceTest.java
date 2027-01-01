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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.hibernate.jdbc.ReturningWork;
import org.hibernate.jdbc.Work;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.beans.factory.annotation.Autowired;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.Database;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;

/** The rules around a send, with the real tables and a provider on this machine. */
public class SmsGatewayServiceTest extends BaseModuleContextSensitiveTest {

	private static final String PACKAGE = "org.openmrs.module.liberiaemr.sms";

	private static final String NUMBER = "0990000001";

	private static final String TEXT = "Private words 4711";

	@Autowired
	private SmsGatewayService service;

	@Autowired
	private SmsMessageStore store;

	@Autowired
	private DbSessionFactory sessionFactory;

	private StubSmsServer server;

	private SmsTestSetup setup;

	private final StringBuilder logged = new StringBuilder();

	private AbstractAppender appender;

	private Level level;

	private static Logger logger() {
		return (Logger) LogManager.getLogger(PACKAGE);
	}

	@Before
	public void setUp() throws Exception {
		schema();
		server = new StubSmsServer();
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"ok\",\"message_id\":\"m-1\"}");
		setup = new SmsTestSetup("http", server.url());
		setup.properties.put(SmsSettings.GP_TEMPLATE, HttpTemplateProviderTest.TERMII);
		for (Map.Entry<String, String> property : setup.properties.entrySet()) {
			set(property.getKey(), property.getValue());
		}
		service.setEnvironment(setup.environment);

		appender = new AbstractAppender("sms-test", null, null, false, null) {

			@Override
			public void append(LogEvent event) {
				logged.append(event.getMessage().getFormattedMessage()).append(' ').append(event.getThrown()).append('\n');
			}
		};
		appender.start();
		level = logger().getLevel();
		Configurator.setLevel(PACKAGE, Level.ALL);
		logger().addAppender(appender);
	}

	@After
	public void tearDown() {
		logger().removeAppender(appender);
		Configurator.setLevel(PACKAGE, level);
		service.setEnvironment(System.getenv());
		server.close();
	}

	/** Applies the module's own liquibase.xml, and empties the table: its writes are committed at once. */
	private void schema() throws Exception {
		File file = null;
		for (URL url : Collections.list(getClass().getClassLoader().getResources("liquibase.xml"))) {
			if ("file".equals(url.getProtocol()) && new String(Files.readAllBytes(new File(url.toURI()).toPath()),
			        StandardCharsets.UTF_8).contains("liberiaemr_sms_message")) {
				file = new File(url.toURI());
			}
		}
		assertNotNull("the module's liquibase.xml", file);
		final File directory = file.getParentFile();
		sessionFactory.getCurrentSession().doWork(new Work() {

			@Override
			public void execute(Connection connection) throws SQLException {
				try {
					Database database = DatabaseFactory.getInstance().findCorrectDatabaseImplementation(
					    new JdbcConnection(connection));
					new Liquibase("liquibase.xml", new FileSystemResourceAccessor(directory), database)
					        .update(new Contexts());
				}
				catch (Exception e) {
					throw new IllegalStateException("could not apply liquibase.xml to the test database", e);
				}
				run(connection, "DELETE FROM liberiaemr_sms_message");
				connection.commit();
			}
		});
	}

	private static int run(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) {
			return statement.executeUpdate(sql);
		}
	}

	private void sql(final String sql) {
		sessionFactory.getCurrentSession().doReturningWork(new ReturningWork<Void>() {

			@Override
			public Void execute(Connection connection) throws SQLException {
				run(connection, sql);
				connection.commit();
				return null;
			}
		});
	}

	private static void set(String property, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
	}

	private static SmsRequest reminder(String key) {
		return new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, key, NUMBER, TEXT, SmsConsent.given());
	}

	private static void assertNotSent(String reason, SmsResult result) {
		assertEquals(SmsStatus.NOT_SENT, result.getStatus());
		assertEquals(reason, result.getReason());
	}

	@Test
	public void send_shouldSendOnceAndRecordNoNumberAndNoText() {
		SmsResult first = service.send(reminder("a"));
		assertEquals(SmsStatus.ACCEPTED, first.getStatus());
		assertEquals("m-1", first.getProviderMessageId());
		assertFalse(first.isAlreadyHandled());
		assertTrue(server.last().body.contains("231990000001"));

		SmsResult second = service.send(reminder("a"));
		assertEquals(SmsStatus.ACCEPTED, second.getStatus());
		assertTrue(second.isAlreadyHandled());
		assertEquals(first.getUuid(), second.getUuid());
		assertEquals(1, server.calls.size());

		List<Map<String, Object>> rows = service.getMessages(10);
		assertEquals(1, rows.size());
		assertEquals("APPOINTMENT_REMINDER", rows.get(0).get("purpose"));
		assertEquals("http", rows.get(0).get("provider"));
		assertEquals("+**********01", rows.get(0).get("to"));
		assertEquals("ACCEPTED", rows.get(0).get("status"));
		assertEquals(1, rows.get(0).get("attempts"));
		assertSilent(rows + " " + first + " " + second + " " + reminder("a"));
	}

	/** Nothing written down may hold the number, the text, the key or the account. */
	private void assertSilent(String more) {
		String all = logged + more;
		for (String secret : new String[] { "990000001", "4711", SmsTestSetup.SECRET, "account" }) {
			assertFalse(secret + " in: " + all, all.contains(secret));
		}
	}

	@Test
	public void send_shouldSendNothingWhenOffOrWithoutConsent() {
		for (SmsConsent consent : new SmsConsent[] { null, SmsConsent.notGiven() }) {
			assertNotSent(SmsResult.REASON_NO_CONSENT, service.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "a",
			        NUMBER, TEXT, consent)));
		}
		set(SmsSettings.GP_ENABLED, "false");
		assertNotSent(SmsResult.REASON_OFF, service.send(reminder("a")));
		assertNotSent(SmsResult.REASON_OFF, service.sendTest(NUMBER, null));
		set(SmsSettings.GP_ENABLED, "");
		assertNotSent(SmsResult.REASON_OFF, service.send(reminder("a")));
		assertEquals(0, server.calls.size());
		assertEquals(0, service.getMessages(10).size());
	}

	@Test
	public void send_shouldRefuseWhatItCannotTrust() {
		for (String text : new String[] { null, " ", "bell\u0007", String.join("", Collections.nCopies(460, "x")) }) {
			assertNotSent(SmsResult.REASON_INVALID_TEXT, service.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "a",
			        NUMBER, text, SmsConsent.given())));
		}
		assertNotSent(SmsResult.REASON_INVALID_NUMBER, service.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "a",
		        "12", TEXT, SmsConsent.given())));
		assertNotSent(SmsResult.REASON_COUNTRY, service.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "a",
		        "+44 1234 5678", TEXT, SmsConsent.given())));
		set(SmsSettings.GP_PROVIDER, "");
		assertNotSent(SmsResult.REASON_NOT_CONFIGURED, service.send(reminder("a")));
		set(SmsSettings.GP_PROVIDER, "pigeon");
		assertNotSent(SmsResult.REASON_NOT_CONFIGURED, service.send(reminder("a")));
		assertEquals(0, server.calls.size());
		assertSilent("");
	}

	@Test
	public void aRequestNeedsAPurposeAndAKey() {
		for (Object[] bad : new Object[][] { { null, "a" }, { SmsPurpose.APPOINTMENT_REMINDER, " " } }) {
			try {
				new SmsRequest((SmsPurpose) bad[0], (String) bad[1], NUMBER, TEXT, SmsConsent.given());
				fail("accepted");
			}
			catch (IllegalArgumentException e) {
				// as it should be
			}
		}
		try {
			service.send(new SmsRequest(SmsPurpose.TEST, "a", NUMBER, TEXT, SmsConsent.given()));
			fail("a test with a text of its own");
		}
		catch (IllegalArgumentException e) {
			// as it should be
		}
	}

	@Test
	public void send_shouldTryLaterAFewTimesAndThenGiveUp() {
		server.reply = new StubSmsServer.Reply(429, "{}");
		for (int attempt = 1; attempt <= 2; attempt++) {
			SmsResult result = service.send(reminder("a"));
			assertEquals(SmsStatus.TRY_LATER, result.getStatus());
			assertTrue(result.getNextAttempt().getTime() > System.currentTimeMillis() + 4 * 60000L * attempt);
			SmsResult early = service.send(reminder("a"));
			assertNotSent(SmsResult.REASON_WAITING, early);
			assertNotNull(early.getNextAttempt());
			assertEquals(attempt, server.calls.size());
			sql("UPDATE liberiaemr_sms_message SET date_next_attempt = '2020-01-01 00:00:00'");
		}
		assertEquals(SmsStatus.GAVE_UP, service.send(reminder("a")).getStatus());
		assertTrue(service.send(reminder("a")).isAlreadyHandled());
		assertEquals(3, server.calls.size());
		assertEquals(3, service.getMessages(1).get(0).get("attempts"));
	}

	@Test
	public void send_shouldAskForConsentAgainBeforeALaterAttempt() {
		server.reply = new StubSmsServer.Reply(429, "{}");
		service.send(reminder("a"));
		sql("UPDATE liberiaemr_sms_message SET date_next_attempt = '2020-01-01 00:00:00'");
		assertNotSent(SmsResult.REASON_NO_CONSENT, service.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "a",
		        NUMBER, TEXT, SmsConsent.notGiven())));
		assertEquals(1, server.calls.size());
	}

	@Test
	public void send_shouldNeverRepeatWhatMayHaveBeenSent() {
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"ok\"}").after(2500);
		assertEquals(SmsStatus.UNKNOWN, service.send(reminder("a")).getStatus());
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"ok\"}");
		SmsResult again = service.send(reminder("a"));
		assertEquals(SmsStatus.UNKNOWN, again.getStatus());
		assertTrue(again.isAlreadyHandled());
		assertEquals(1, server.calls.size());
	}

	@Test
	public void aServerThatStoppedWhileSendingLeavesUnknown() {
		service.send(reminder("a"));
		sql("UPDATE liberiaemr_sms_message SET status = 'SENDING'");
		assertEquals(SmsStatus.SENDING, service.send(reminder("a")).getStatus());
		service.markInterrupted();
		SmsResult result = service.send(reminder("a"));
		assertEquals(SmsStatus.UNKNOWN, result.getStatus());
		assertEquals("server-stopped", result.getReason());
		assertEquals(1, server.calls.size());
	}

	@Test
	public void theRecordIsSavedBeforeTheRequestGoesOut() {
		final int[] rows = new int[1];
		server.reply = new StubSmsServer.Reply(200, "{\"code\":\"ok\",\"message_id\":\"1\"}").after(300);
		Thread watcher = new Thread(() -> {
			while (server.calls.isEmpty()) {
				Thread.yield();
			}
			Context.openSession();
			try {
				rows[0] = store.countSince(new java.util.Date(0), null);
			}
			finally {
				Context.closeSession();
			}
		});
		watcher.start();
		service.send(reminder("a"));
		try {
			watcher.join(5000);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		assertEquals(1, rows[0]);
	}

	@Test
	public void theLimitsHold() {
		set(SmsSettings.GP_PER_MINUTE, "2");
		service.send(reminder("a"));
		service.send(reminder("b"));
		assertNotSent(SmsResult.REASON_LIMIT, service.send(reminder("c")));
		sql("UPDATE liberiaemr_sms_message SET date_last_attempt = DATEADD('HOUR', -2, CURRENT_TIMESTAMP)");
		assertEquals(SmsStatus.ACCEPTED, service.send(reminder("c")).getStatus());
		set(SmsSettings.GP_PER_DAY, "3");
		assertNotSent(SmsResult.REASON_LIMIT, service.send(reminder("d")));
		assertEquals(3, server.calls.size());
	}

	@Test
	public void sendTest_shouldSendTheFixedTextOnceAMinuteAndSayWhoAsked() {
		SmsResult result = service.sendTest(NUMBER, Context.getAuthenticatedUser());
		assertEquals(SmsStatus.ACCEPTED, result.getStatus());
		assertTrue(server.last().body.contains(SmsGatewayService.TEST_TEXT));
		assertNotSent(SmsResult.REASON_LIMIT, service.sendTest(NUMBER, Context.getAuthenticatedUser()));
		assertEquals(1, server.calls.size());
		Map<String, Object> row = service.getMessages(1).get(0);
		assertEquals("TEST", row.get("purpose"));
		assertEquals("admin", row.get("requestedBy"));
		assertTrue(logged.toString().contains("AUDIT: SMS test message requested by user id 1"));
		assertSilent("");
	}

	@Test
	public void sendTest_shouldNotPromiseALaterAttempt() {
		server.reply = new StubSmsServer.Reply(429, "{}");
		SmsResult result = service.sendTest(NUMBER, null);
		assertEquals(SmsStatus.GAVE_UP, result.getStatus());
		assertNull(result.getNextAttempt());
	}

	@Test
	public void theLogProviderSendsNothing() {
		set(SmsSettings.GP_PROVIDER, "log");
		service.setEnvironment(new HashMap<String, String>());
		assertEquals(SmsStatus.ACCEPTED, service.send(reminder("a")).getStatus());
		assertEquals(0, server.calls.size());
		assertEquals(true, service.getStatus().get("sendsNothing"));
		assertTrue(logged.toString().contains("was NOT sent"));
		assertSilent("");
	}

	@Test
	public void getStatus_shouldNameProblemsAndNoSecret() {
		assertEquals(false, service.getStatus().get("sendsNothing"));
		assertEquals("[]", service.getStatus().get("problems").toString());
		setup.environment.remove(SmsCredentials.ENV_SECRET);
		assertEquals(true, service.getStatus().get("sendsNothing"));
		assertTrue(service.getStatus().get("problems").toString().contains(SmsCredentials.ENV_SECRET));
		assertSilent(service.getStatus().toString());
	}

	/** Core 2.8 lets only a holder of Get Global Properties read a setting. The gateway's own users are not that. */
	@Test
	public void theGatewaysPrivilegeIsEnoughForEveryRequest() {
		Privilege privilege = Context.getUserService().savePrivilege(new Privilege("Manage SMS Gateway", "Test"));
		Role role = new Role("SMS administrator", "Test");
		role.addPrivilege(privilege);
		Context.getUserService().saveRole(role);
		Person person = new Person();
		person.addName(new PersonName("Sam", null, "Gateway"));
		person.setGender("M");
		User user = new User(person);
		user.setUsername("smsadmin");
		user.addRole(role);
		Context.getUserService().createUser(user, "Test-Only-4711");
		Context.flushSession();
		Context.logout();
		Context.authenticate("smsadmin", "Test-Only-4711");
		try {
			assertTrue(Context.hasPrivilege("Manage SMS Gateway"));
			assertFalse(Context.hasPrivilege("Get Global Properties"));
			assertEquals(true, service.getStatus().get("enabled"));
			assertEquals("This provider's balance cannot be read here", service.getBalance().get("message"));
			assertEquals(0, service.getMessages(10).size());
			assertEquals(SmsStatus.ACCEPTED, service.sendTest(NUMBER, null).getStatus());
			assertFalse("nothing is left behind", Context.hasPrivilege("Get Global Properties"));
		}
		finally {
			Context.logout();
			authenticate();
		}
	}

	@Test
	public void getBalance_shouldAnswerForAProviderWithoutOne() {
		assertEquals(false, service.getBalance().get("ok"));
		assertEquals("This provider's balance cannot be read here", service.getBalance().get("message"));
	}

	@Test
	public void waits() {
		assertEquals(300000L, SmsGatewayService.waitMs(1, 0));
		assertEquals(1200000L, SmsGatewayService.waitMs(3, 0));
		assertEquals(900000L, SmsGatewayService.waitMs(1, 900));
		assertEquals(86400000L, SmsGatewayService.waitMs(1, 999999999L));
	}
}
