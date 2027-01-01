/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.reminders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Configurator;
import org.hibernate.jdbc.Work;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.GlobalProperty;
import org.openmrs.Location;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.sms.SmsGatewayService;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.openmrs.scheduler.timer.TimerSchedulerTask;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import liquibase.Contexts;
import liquibase.Liquibase;
import liquibase.database.DatabaseFactory;
import liquibase.database.jvm.JdbcConnection;
import liquibase.resource.FileSystemResourceAccessor;

/**
 * LE-16: the reminder job with the real gateway, its real table and the provider "log", which sends nothing. The
 * appointments are rows of a table with the columns that the job reads; the appointments module's own mapping is
 * not in the test database.
 */
public class ReminderSenderServiceTest extends BaseModuleContextSensitiveTest {
	private static final String SERVICE = "11111111-1111-4111-8111-111111111111";
	private static final String OTHER_SERVICE = "22222222-2222-4222-8222-222222222222";
	private static final String PACKAGE = "org.openmrs.module.liberiaemr";
	private static final int ANNA = 7;
	private static final int BERTHA = 8;

	@Autowired private DbSessionFactory sessionFactory;
	@Autowired private PlatformTransactionManager transactions;
	@Autowired private SmsGatewayService gateway;

	private ReminderSender sender;
	private RowAppointments appointments;
	private boolean facility = true;
	private final StringBuilder logged = new StringBuilder();
	private AbstractAppender appender;
	private Level level;

	/** Builds the appointment from its row, as the appointments module would. Public for Spring. */
	public static class RowAppointments extends ReminderAppointments {
		@Autowired private DbSessionFactory sessions;

		/** Happens right before the next appointment is read again. */
		Runnable meanwhile;

		@Override public Prepared prepare(String uuid, Date from, Date before, Date now) {
			if (meanwhile != null) {
				Runnable once = meanwhile;
				meanwhile = null;
				once.run();
			}
			return super.prepare(uuid, from, before, now);
		}

		@Override protected Appointment load(String uuid) {
			Appointment appointment = new Appointment();
			sessions.getCurrentSession().doWork(connection -> {
				try (PreparedStatement select = connection.prepareStatement("SELECT patient_id, status, start_date_time, voided, "
				        + "test_service FROM patient_appointment WHERE uuid = ?")) {
					select.setString(1, uuid);
					try (ResultSet row = select.executeQuery()) {
						assertTrue(row.next());
						AppointmentServiceDefinition service = new AppointmentServiceDefinition();
						service.setUuid(row.getString(5));
						appointment.setUuid(uuid);
						appointment.setPatient(Context.getPatientService().getPatient(row.getInt(1)));
						appointment.setStatus(AppointmentStatus.valueOf(row.getString(2)));
						appointment.setStartDateTime(new Date(row.getTimestamp(3).getTime()));
						appointment.setVoided(row.getBoolean(4));
						appointment.setService(service);
					}
				}
			});
			return appointment;
		}
	}

	@Before public void setUp() throws Exception {
		schema();
		for (String concept : new String[] { ReminderDecisions.YES, ReminderDecisions.NO, ReminderDecisions.NOT_ASKED }) { concept(concept); }
		type(ReminderDecisions.AGREED, "org.openmrs.Concept");
		type(ReminderDecisions.PHONE, "java.lang.String");
		client(ANNA, "0990000001");
		client(BERTHA, "0990000002");
		Location clinic = new Location();
		clinic.setName("Test Clinic");
		clinic.setDescription("Test Clinic");
		set("liberiaemr.facility.locationUuid", Context.getLocationService().saveLocation(clinic).getUuid());
		set(ReminderDecisions.GP_ALLOWED_SERVICES, SERVICE);
		set(ReminderText.GP_TEMPLATE, "You have an appointment at {facility} on {date} at {time}.");
		set(ReminderSettings.GP_ENABLED, "true");
		set("liberiaemr.sms.enabled", "true");
		set("liberiaemr.sms.provider", "log");

		appointments = new RowAppointments();
		applicationContext.getAutowireCapableBeanFactory().autowireBean(appointments);
		sender = new ReminderSender() {
			@Override protected boolean isFacility() { return facility; }
		};
		applicationContext.getAutowireCapableBeanFactory().autowireBean(sender);
		sender.setAppointments(appointments);
		at("2027-01-10T09:00");

		appender = new AbstractAppender("reminder-test", null, null, false, null) {
			@Override public void append(LogEvent event) {
				logged.append(event.getLevel()).append(' ').append(event.getMessage().getFormattedMessage()).append('\n');
			}
		};
		appender.start();
		level = logger().getLevel();
		Configurator.setLevel(PACKAGE, Level.INFO);
		logger().addAppender(appender);
	}

	@After public void tearDown() {
		if (appender != null) {
			logger().removeAppender(appender);
			Configurator.setLevel(PACKAGE, level);
		}
	}

	private static Logger logger() { return (Logger) LogManager.getLogger(PACKAGE); }

	// ---- never twice

	@Test public void oneMessageHoweverOftenTheJobRuns() {
		book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T10:00");
		for (int i = 0; i < 3; i++) { run(); }
		assertSent(2);
		expect("due=2, sent=2, unknown=0, waiting={}, notSent={}");
		// A restart forgets the counts, not the messages.
		ReminderSender restarted = new ReminderSender() {
			@Override protected boolean isFacility() { return true; }
		};
		applicationContext.getAutowireCapableBeanFactory().autowireBean(restarted);
		restarted.setAppointments(appointments);
		sender = restarted;
		at("2027-01-10T11:00");
		run();
		assertSent(2);
		expect("due=2, sent=2, unknown=0, waiting={}, notSent={}");
	}

	@Test public void twoCallsAtOnceDoTheWorkOnce() throws Exception {
		CountDownLatch inside = new CountDownLatch(1);
		CountDownLatch go = new CountDownLatch(1);
		int[] calls = new int[1];
		sender.setAppointments(new ReminderAppointments() {
			@Override public Collection<List<String>> scheduled(Date from, Date before) {
				calls[0]++;
				inside.countDown();
				try { go.await(20, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
				return Collections.emptyList();
			}
		});
		Thread second = new Thread(() -> {
			try { inside.await(20, TimeUnit.SECONDS); sender.run(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
			finally { go.countDown(); }
		});
		second.start();
		sender.run();
		second.join(20000);
		assertEquals(1, calls[0]);
	}

	@Test public void oneMessageForAClientWithSeveralAppointmentsThatDay() {
		book("a", ANNA, "2027-01-11T09:00");
		book("b", ANNA, "2027-01-11T14:00");
		run();
		run();
		assertSent(1);
		expect("due=1, sent=1, unknown=0, waiting={}, notSent={}");
	}

	@Test public void theNextAppointmentIsUsedWhenTheFirstMayNotBeReminded() {
		book("a", ANNA, "2027-01-11T09:00", OTHER_SERVICE);
		run();
		assertSent(0);
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={SERVICE_NOT_ALLOWED=1}");
		book("b", ANNA, "2027-01-11T14:00");
		run();
		assertSent(1);
	}

	// ---- changes

	@Test public void aMovedAppointmentIsRemindedForItsNewDayOnly() {
		book("a", ANNA, "2027-01-11T09:00");
		change("a", "start_date_time = '2027-01-15 09:00:00'");
		run();
		assertSent(0);
		at("2027-01-14T09:00");
		run();
		assertSent(1);
		// Moved again, after its reminder went out.
		change("a", "start_date_time = '2027-01-20 09:00:00'");
		at("2027-01-19T09:00");
		run();
		run();
		assertSent(2);
		// Another time on the same day is no new message.
		change("a", "start_date_time = '2027-01-20 11:00:00'");
		run();
		assertSent(2);
	}

	@Test public void aCancelledOrVoidedAppointmentIsNotReminded() {
		book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T09:00");
		change("a", "status = 'Cancelled'");
		change("b", "voided = TRUE");
		run();
		assertSent(0);
		expect("due=0, sent=0, unknown=0, waiting={}, notSent={}");
	}

	@Test public void onlyTheDayAfterIsDue() {
		book("today", ANNA, "2027-01-10T20:00");
		book("midnight", BERTHA, "2027-01-12T00:00");
		run();
		expect("due=0, sent=0, unknown=0, waiting={}, notSent={}");
		book("last", ANNA, "2027-01-11T23:59");
		run();
		assertSent(1);
		set(ReminderSettings.GP_DAYS_BEFORE, "2");
		run();
		assertSent(2);
	}

	// ---- the client's answer

	@Test public void theAnswerIsReadAgainEachTime() {
		book("a", ANNA, "2027-01-11T09:00");
		answer(ANNA, ReminderDecisions.NO);
		run();
		assertSent(0);
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={REFUSED=1}");
		answer(ANNA, ReminderDecisions.YES);
		run();
		assertSent(1);
	}

	/** The change is made behind the back of this session, as another user's request would make it. */
	@Test public void anAnswerChangedWhileTheListIsSentCounts() {
		book("a", ANNA, "2027-01-11T09:00");
		String no = Context.getConceptService().getConceptByUuid(ContentUuids.get(ReminderDecisions.NO)).getConceptId().toString();
		Integer type = Context.getPersonService().getPersonAttributeTypeByUuid(ContentUuids.get(ReminderDecisions.AGREED)).getId();
		appointments.meanwhile = () -> {
			assertFalse(Context.getPatientService().getPatient(ANNA).getActiveAttributes().isEmpty());
			sessionFactory.getCurrentSession().doWork(connection -> update(connection, "UPDATE person_attribute SET value = '" + no
			        + "' WHERE person_attribute_type_id = " + type + " AND person_id = " + ANNA));
		};
		run();
		assertSent(0);
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={REFUSED=1}");
	}

	@Test public void aDeathThatIsOnlyOnAFormStopsTheReminder() {
		book("a", ANNA, "2027-01-11T09:00");
		concept("var.concept.ciel.deceased.uuid");
		Concept died = Context.getConceptService().getConceptByUuid(ContentUuids.get("var.concept.ciel.deceased.uuid"));
		Obs obs = new Obs(Context.getPatientService().getPatient(ANNA), died, new Date(0), null);
		obs.setValueCoded(died);
		Context.getObsService().saveObs(obs, null);
		run();
		assertSent(0);
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={CARE_ENDED=1}");
		assertFalse(logged.toString(), logged.toString().contains("CARE_ENDED"));
	}

	@Test public void aMessageThatHadToWaitIsSentAgainOnlyWithConsentAndInTheWindow() {
		book("a", ANNA, "2027-01-11T09:00");
		run();
		// As if the provider had been busy. The gateway has its own clock.
		sms("status = 'TRY_LATER', date_next_attempt = '2100-01-01 00:00:00'");
		run();
		expect("due=1, sent=0, unknown=0, waiting={TRY_LATER=1}, notSent={}");
		sms("date_next_attempt = '2020-01-01 00:00:00'");
		answer(ANNA, ReminderDecisions.NO);
		run();
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={REFUSED=1}");
		assertEquals(1, messages().get(0).get("attempts"));
		answer(ANNA, ReminderDecisions.YES);
		at("2027-01-10T17:00");
		run();
		assertEquals("after the window", 1, messages().get(0).get("attempts"));
		at("2027-01-10T16:50");
		run();
		assertSent(1);
		assertEquals(2, messages().get(0).get("attempts"));
		expect("due=1, sent=1, unknown=0, waiting={}, notSent={}");
	}

	@Test public void aWaitingMessageOfACancelledAppointmentIsDropped() {
		book("a", ANNA, "2027-01-11T09:00");
		run();
		sms("status = 'TRY_LATER', date_next_attempt = '2020-01-01 00:00:00'");
		change("a", "status = 'Cancelled'");
		run();
		assertEquals("TRY_LATER", messages().get(0).get("status"));
		assertEquals(1, messages().get(0).get("attempts"));
	}

	@Test public void whatMayHaveBeenSentIsNotSentAgain() {
		book("a", ANNA, "2027-01-11T09:00");
		run();
		sms("status = 'UNKNOWN'");
		run();
		expect("due=1, sent=0, unknown=1, waiting={}, notSent={}");
		assertEquals(1, messages().get(0).get("attempts"));
	}

	// ---- limits

	@Test public void theGatewaysLimitLeavesTheRestForLater() {
		set("liberiaemr.sms.maxPerMinute", "1");
		book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T10:00");
		run();
		assertSent(1);
		expect("due=2, sent=1, unknown=0, waiting={LIMIT_REACHED=1}, notSent={}");
		set("liberiaemr.sms.maxPerMinute", "30");
		run();
		assertSent(2);
	}

	@Test public void anAppointmentThatIsTooNearIsNotReminded() {
		book("a", ANNA, "2027-01-11T04:00");
		at("2027-01-10T16:30");
		run();
		assertSent(0);
		expect("due=1, sent=0, unknown=0, waiting={}, notSent={TOO_LATE=1}");
		at("2027-01-10T16:00");
		run();
		assertSent(1);
	}

	@Test public void aListThatRunsIntoTheEveningStops() {
		book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T10:00");
		at("2027-01-10T16:59");
		appointments.meanwhile = () -> appointments.meanwhile = () -> at("2027-01-10T17:00");
		run();
		assertSent(1);
		expect("due=2, sent=1, unknown=0, waiting={WINDOW_ENDED=1}, notSent={}");
		run();
		expect("due=2, sent=1, unknown=0, waiting={}, notSent={WINDOW_ENDED=1}");
		// The day after is the day of the appointment: nothing is made up for.
		at("2027-01-11T09:00");
		run();
		assertSent(1);
	}

	@Test public void switchingOffStopsAListThatIsBeingSent() {
		for (String setting : new String[] { ReminderSettings.GP_ENABLED, "liberiaemr.sms.enabled" }) {
			book(setting + "a", ANNA, "2027-01-11T09:00");
			book(setting + "b", BERTHA, "2027-01-11T10:00");
			int before = messages().size();
			appointments.meanwhile = () -> appointments.meanwhile = () -> { set(setting, "false"); Context.flushSession(); };
			run();
			assertEquals(setting, before + 1, messages().size());
			expect("due=2, sent=1, unknown=0, waiting={SWITCHED_OFF=1}, notSent={}");
			set(setting, "true");
			change(setting + "a", "voided = TRUE");
			change(setting + "b", "voided = TRUE");
		}
	}

	@Test public void oneClientsTroubleDoesNotStopTheOthers() {
		attribute(ANNA, ReminderDecisions.PHONE, "12");
		book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T10:00");
		run();
		assertSent(1);
		expect("due=2, sent=1, unknown=0, waiting={}, notSent={INVALID_NUMBER=1}");
		attribute(ANNA, ReminderDecisions.PHONE, "0990000001");
		appointments.meanwhile = () -> { throw new IllegalArgumentException("Anna's record"); };
		run();
		expect("due=2, sent=1, unknown=0, waiting={}, notSent={CHECK_FAILED=1}");
		assertFalse(logged.toString(), logged.toString().contains("Anna"));
		run();
		assertSent(2);
	}

	// ---- off, and half set up

	@Test public void offSendsNothingAndLogsNothing() {
		book("a", ANNA, "2027-01-11T09:00");
		set(ReminderSettings.GP_ENABLED, "false");
		set("liberiaemr.sms.enabled", "false");
		set("liberiaemr.sms.provider", "");
		for (int day = 10; day < 13; day++) {
			at("2027-01-" + day + "T09:00");
			run();
		}
		assertSent(0);
		assertEquals("", logged.toString());
	}

	@Test public void centralNeverSends() {
		facility = false;
		book("a", ANNA, "2027-01-11T09:00");
		run();
		assertSent(0);
		assertTrue(sender.getStatus().get("problems").toString(), sender.getStatus().get("problems").toString().contains("Only a facility"));
		assertEquals(true, sender.getStatus().get("sendsNothing"));
	}

	@Test public void halfSetUpIsSaidOnceADay() {
		book("a", ANNA, "2027-01-11T09:00");
		set("liberiaemr.sms.enabled", "false");
		set("liberiaemr.sms.provider", "orange");
		run();
		run();
		assertSent(0);
		assertEquals(1, logged.toString().split("none can be sent", -1).length - 1);
		assertTrue(logged.toString(), logged.toString().contains("liberiaemr.sms.enabled is not true"));
		at("2027-01-11T09:00");
		run();
		assertEquals(2, logged.toString().split("none can be sent", -1).length - 1);
		set("liberiaemr.sms.enabled", "true");
		set("liberiaemr.sms.provider", "log");
		set("liberiaemr.facility.locationUuid", "");
		assertEquals("[This server does not know which facility it is]", sender.getStatus().get("problems").toString());
	}

	// ---- what is written down

	@Test public void theLogAndTheCountsNameNobody() {
		String uuid = book("a", ANNA, "2027-01-11T09:00");
		book("b", BERTHA, "2027-01-11T10:00");
		answer(BERTHA, ReminderDecisions.NO);
		run();
		at("2027-01-10T17:00");
		run();
		run();
		String line = "INFO Appointment reminders for 2027-01-11: 2 clients due, 1 accepted by the provider, 0 not known, 1 not sent";
		assertEquals(logged.toString(), 2, logged.toString().split(line, -1).length);
		assertFalse(logged.toString(), logged.toString().contains("REFUSED"));
		Patient anna = Context.getPatientService().getPatient(ANNA);
		String all = logged + sender.getStatus().toString() + messages();
		for (String secret : new String[] { "990000001", "990000002", uuid, anna.getUuid(), anna.getFamilyName(), "Test Clinic" }) {
			assertFalse(secret + " in " + all, all.contains(secret));
		}
		Map<?, ?> day = (Map<?, ?>) ((List<?>) sender.getStatus().get("days")).get(0);
		assertEquals(true, day.get("finished"));
		assertEquals("the log provider sends nothing", true, sender.getStatus().get("sendsNothing"));
	}

	@Test public void theStateNeedsNoOtherPrivilegeAndLeavesNone() {
		Context.logout();
		try {
			assertEquals(true, sender.getStatus().get("enabled"));
			assertFalse(Context.hasPrivilege("Get Global Properties"));
			assertFalse(Context.hasPrivilege("Get Locations"));
		}
		finally { authenticate(); }
	}

	/** The scheduler runs a task without a user, in a thread and a session of its own. */
	@Test public void theSchedulersThreadMayReadWhatTheJobNeeds() {
		Object[] found = new Object[3];
		new TimerSchedulerTask(new AbstractTask() {
			@Override public void execute() {
				found[0] = Context.getUserContext().getAuthenticatedUser() == null || Daemon.isDaemonThread();
				found[1] = Context.hasPrivilege("View Appointments") && Context.hasPrivilege("Get Concepts");
				found[2] = sender.getStatus().get("enabled");
				sender.run();
			}
		}).run();
		assertEquals(true, found[0]);
		assertEquals(true, found[1]);
		assertEquals("its own session does not see this test's settings", false, found[2]);
		assertFalse(logged.toString(), logged.toString().contains("FATAL") || logged.toString().contains("ERROR"));
	}

	// ---- helpers

	private void run() {
		Context.flushSession();
		sender.run();
	}

	private void at(String local) {
		sender.setClock(Clock.fixed(LocalDateTime.parse(local).atZone(ReminderDecisions.ZONE).toInstant(), ReminderDecisions.ZONE));
	}

	private List<Map<String, Object>> messages() { return gateway.getMessages(50); }

	private void assertSent(int expected) {
		assertEquals(expected, messages().stream().filter(row -> "ACCEPTED".equals(row.get("status"))).count());
	}

	private void expect(String counts) {
		String days = sender.getStatus().get("days").toString();
		assertTrue(days, days.contains(counts));
	}

	private String book(String name, int patient, String start) { return book(name, patient, start, SERVICE); }

	private String book(String name, int patient, String start, String service) {
		String uuid = uuid(name);
		sessionFactory.getCurrentSession().doWork(connection -> {
			try (PreparedStatement insert = connection.prepareStatement("INSERT INTO patient_appointment (patient_appointment_id, "
			        + "patient_id, uuid, status, start_date_time, voided, test_service) "
			        + "VALUES ((SELECT COUNT(*) + 1 FROM patient_appointment), ?, ?, 'Scheduled', ?, FALSE, ?)")) {
				insert.setInt(1, patient);
				insert.setString(2, uuid);
				insert.setTimestamp(3, new Timestamp(LocalDateTime.parse(start).atZone(ReminderDecisions.ZONE).toInstant().toEpochMilli()));
				insert.setString(4, service);
				insert.executeUpdate();
			}
		});
		return uuid;
	}

	private static String uuid(String name) { return java.util.UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)).toString(); }

	private void change(String name, String set) {
		sessionFactory.getCurrentSession().doWork(connection -> update(connection,
		    "UPDATE patient_appointment SET " + set + " WHERE uuid = '" + uuid(name) + "'"));
	}

	/** In a transaction of its own, as the gateway writes. Committing the test's own would leave its data behind. */
	private void sms(String set) {
		TransactionTemplate own = new TransactionTemplate(transactions);
		own.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		own.execute(status -> {
			sessionFactory.getCurrentSession().doWork(connection -> update(connection, "UPDATE liberiaemr_sms_message SET " + set));
			return null;
		});
	}

	private static void update(Connection connection, String sql) throws SQLException {
		try (Statement statement = connection.createStatement()) { statement.executeUpdate(sql); }
	}

	/** Before any data of the test is made, because this commits. */
	private void schema() throws Exception {
		File file = null;
		for (URL url : Collections.list(getClass().getClassLoader().getResources("liquibase.xml"))) {
			if ("file".equals(url.getProtocol()) && new String(Files.readAllBytes(new File(url.toURI()).toPath()),
			        StandardCharsets.UTF_8).contains("liberiaemr_sms_message")) {
				file = new File(url.toURI());
			}
		}
		assertNotNull("the module's liquibase.xml", file);
		File directory = file.getParentFile();
		sessionFactory.getCurrentSession().doWork(new Work() {
			@Override public void execute(Connection connection) throws SQLException {
				try {
					new Liquibase("liquibase.xml", new FileSystemResourceAccessor(directory), DatabaseFactory.getInstance()
					        .findCorrectDatabaseImplementation(new JdbcConnection(connection))).update(new Contexts());
				}
				catch (Exception e) { throw new IllegalStateException("could not apply liquibase.xml to the test database", e); }
				update(connection, "CREATE TABLE IF NOT EXISTS patient_appointment (patient_appointment_id INT PRIMARY KEY, patient_id INT, "
				        + "uuid VARCHAR(38), status VARCHAR(45), start_date_time TIMESTAMP, voided BOOLEAN, test_service VARCHAR(38))");
				update(connection, "DELETE FROM liberiaemr_sms_message");
				connection.commit();
			}
		});
	}

	private static void set(String property, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
	}

	private static void client(int id, String phone) {
		Patient patient = Context.getPatientService().getPatient(id);
		patient.setBirthdate(new Date(0));
		patient.setBirthdateEstimated(false);
		patient.setDead(false);
		patient.setDeathDate(null);
		attribute(id, ReminderDecisions.PHONE, phone);
		answer(id, ReminderDecisions.YES);
	}

	private static void answer(int id, String answer) {
		attribute(id, ReminderDecisions.AGREED, Context.getConceptService().getConceptByUuid(ContentUuids.get(answer)).getConceptId().toString());
	}

	private static void attribute(int id, String type, String value) {
		Patient patient = Context.getPatientService().getPatient(id);
		if (patient.getAttributes() == null) { patient.setAttributes(new TreeSet<>()); }
		for (PersonAttribute old : patient.getActiveAttributes()) {
			if (old.getAttributeType().getUuid().equals(ContentUuids.get(type))) { old.voidAttribute("changed"); }
		}
		PersonAttribute attribute = new PersonAttribute(Context.getPersonService().getPersonAttributeTypeByUuid(ContentUuids.get(type)), value);
		attribute.setCreator(Context.getAuthenticatedUser());
		attribute.setDateCreated(new Date());
		patient.addAttribute(attribute);
		Context.flushSession();
	}

	private static void type(String variable, String format) {
		PersonAttributeType type = new PersonAttributeType();
		type.setUuid(ContentUuids.get(variable));
		type.setName("Test " + type.getUuid());
		type.setDescription(variable);
		type.setFormat(format);
		Context.getPersonService().savePersonAttributeType(type);
	}

	private static void concept(String variable) {
		Concept concept = new Concept();
		concept.setUuid(ContentUuids.get(variable));
		concept.addName(new ConceptName(variable, Context.getLocale()));
		concept.addDescription(new ConceptDescription(variable, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		Context.getConceptService().saveConcept(concept);
	}
}
