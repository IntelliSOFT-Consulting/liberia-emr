/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.UserService;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.api.dao.PasswordResetTokenDao;
import org.openmrs.module.liberiaemr.api.impl.LiberiaEMRServiceImpl;
import org.openmrs.module.liberiaemr.web.controller.PasswordAccountsController;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilterTest;
import org.openmrs.module.liberiaemr.web.session.PasswordChangeSessionAdvice;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.openmrs.util.Security;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.DispatcherServlet;

/** How old a password may become, and which ones cannot be chosen again (LE-711). Made-up accounts and passwords. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class PasswordAgeTest extends BaseModuleContextSensitiveTest {
	private static final long DAY = PasswordAge.DAY;
	private static final long START = 1_800_000_000_000L;
	private static final String RECORD = "GET /ws/rest/v1/patient/x";
	private long now = START;

	@Before public void tables() {
		// Before any user is made: H2 commits when a table is created. As in liquibase.xml.
		sql("CREATE TABLE IF NOT EXISTS liberiaemr_password (password_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL,"
		        + " password_hash VARCHAR(128) NOT NULL, salt VARCHAR(128), date_set TIMESTAMP, counted_from TIMESTAMP NOT NULL)");
		sql("CREATE TABLE IF NOT EXISTS liberiaemr_password_state (state_id INT PRIMARY KEY, last_seen TIMESTAMP, back_since TIMESTAMP,"
		        + " applied_days INT DEFAULT 0 NOT NULL)");
		sql("DELETE FROM liberiaemr_password");
		sql("DELETE FROM liberiaemr_password_state");
		sql("INSERT INTO liberiaemr_password_state (state_id, applied_days) VALUES (1, 0)");
		ModuleAccessInstaller.install();
		PasswordAge.clock = () -> now;
		set(PasswordChange.GP_ENFORCED, "true");
	}

	@After public void clock() { PasswordAge.clock = System::currentTimeMillis; }

	// --- the age ------------------------------------------------------------------------------------------

	@Test public void aPasswordThatIsTooOldIsChangedAtTheNextSignIn() throws Exception {
		rules(90, 3);
		User user = user(password(1));
		MockHttpSession session = new MockHttpSession();
		signIn(user, password(1));
		assertEquals(200, send(in(session, RECORD)).getStatus());

		use(90);
		assertEquals("work that is under way goes on", 200, send(in(session, RECORD)).getStatus());
		assertFalse(session(session).containsKey("passwordTooOld"));

		signIn(user, password(1));
		MockHttpSession next = new MockHttpSession();
		MockHttpServletResponse refused = send(in(next, RECORD));
		assertEquals(403, refused.getStatus());
		assertTrue(refused.getContentAsString().contains("liberiaemr.passwordChangeRequired"));
		Map<String, Object> told = session(next);
		assertEquals(true, told.get("passwordTooOld"));
		assertEquals("true", properties(told).get("forcePassword"));
		assertEquals("kept", properties(told).get("other"));
		assertFalse("nothing is stored", PasswordChange.stored(user));

		changeOwn(password(1), password(2));
		assertEquals("the same session", 200, send(in(next, RECORD)).getStatus());
		assertFalse(properties(session(next)).containsKey("forcePassword"));
		signIn(user, password(2));
		assertEquals(200, send(in(new MockHttpSession(), RECORD)).getStatus());
	}

	@Test public void aRequestWithItsOwnSignInIsRefusedToo() throws Exception {
		rules(90, 3);
		User user = user(password(1));
		Context.logout();
		assertEquals(200, send(basic(user, password(1))).getStatus());
		use(90);
		Context.logout();
		assertEquals(403, send(basic(user, password(1))).getStatus());
		assertFalse(Context.isAuthenticated());

		set(PasswordAge.GP_SERVICES, " other, " + user.getUsername().toUpperCase() + " ");
		Context.logout();
		assertEquals("a service on the list", 200, send(basic(user, password(1))).getStatus());
		set(PasswordAge.GP_SERVICES, user.getSystemId());
		Context.logout();
		assertEquals("by its system id", 200, send(basic(user, password(1))).getStatus());
	}

	@Test public void theOwnerIsToldSomeDaysBefore() throws Exception {
		rules(90, 3);
		User user = user(password(1));
		signIn(user, password(1));
		use(75);
		assertFalse("15 days", session(new MockHttpSession()).containsKey("passwordDaysLeft"));
		now += DAY;
		assertEquals(14L, session(new MockHttpSession()).get("passwordDaysLeft"));
		now += 13 * DAY + 1000;
		assertEquals(1L, session(new MockHttpSession()).get("passwordDaysLeft"));
		assertFalse(properties(session(new MockHttpSession())).containsKey("forcePassword"));
		set(PasswordAge.GP_NOTICE, "0");
		signIn(user, password(1));
		assertFalse(session(new MockHttpSession()).containsKey("passwordDaysLeft"));
	}

	@Test public void zeroTurnsEachOff() throws Exception {
		rules(0, 0);
		User user = user(password(1));
		use(100);
		assertNull(PasswordAge.due(user));
		change(user, password(2));
		change(user, password(1));
		assertEquals("nothing is kept", 0, kept(user));

		rules(0, 3);
		refused(user, password(1));
		assertNull(PasswordAge.due(user));
		rules(90, 0);
		change(user, password(2));
		change(user, password(1));
		assertEquals("only the present one, for its age", 1, kept(user));
		use(90);
		assertTrue(PasswordAge.due(user).passed);
		set(PasswordChange.GP_ENFORCED, "false");
		signIn(user, password(1));
		assertEquals("the server waits only with its setting", 200, send(in(new MockHttpSession(), RECORD)).getStatus());
		assertEquals("the login app asks", true, session(new MockHttpSession()).get("passwordTooOld"));
	}

	@Test public void aSettingThatIsNoNumberTurnsNothingOff() {
		rules(90, 3);
		set(PasswordAge.GP_DAYS, "ninety");
		set(PasswordAge.GP_LAST, "three");
		User user = user(password(1));
		refused(user, password(1));
		use(90);
		assertTrue(PasswordAge.due(user).passed);
	}

	/** Editing an account moves users.date_changed, and not this. */
	@Test public void savingTheAccountDoesNotMakeThePasswordYounger() {
		rules(90, 3);
		User user = user(password(1));
		Date on = PasswordAge.due(user).on;
		now += 30 * DAY;
		user.setUserProperty("other", "changed");
		user.setEmail("made-up@example.org");
		users().saveUser(user);
		Context.flushSession();
		assertEquals(on, PasswordAge.due(user).on);
	}

	/** A password that somebody put into the database is counted from when it is first seen. */
	@Test public void aPasswordSetPastOpenmrsIsNoted() {
		rules(90, 3);
		User user = user(password(1));
		use(89);
		put(user, password(2));
		assertEquals(90, PasswordAge.due(user).daysLeft);
		use(90);
		assertTrue(PasswordAge.due(user).passed);
		refused(user, password(1));
		refused(user, password(2));
	}

	// --- the start, and the clock ----------------------------------------------------------------------------

	@Test public void anUpgradeGivesEachPasswordADayOfItsOwn() {
		List<User> staff = staff(30);
		rules(90, 3);
		now += 3 * DAY;
		Map<Long, Integer> byDay = new HashMap<>();
		for (User user : staff) {
			PasswordAge.Due due = PasswordAge.due(user);
			assertTrue("the notice comes first: " + due.daysLeft, due.daysLeft >= 14 && due.daysLeft <= 90);
			byDay.merge(due.daysLeft, 1, Integer::sum);
		}
		assertTrue("not together: " + byDay, Collections.max(byDay.values()) <= 1);
	}

	@Test public void everybodyIsAskedWithinTheLimitAfterAnUpgrade() {
		List<User> staff = staff(20);
		rules(90, 3);
		PasswordAge.due(staff.get(0));
		int before = 0;
		for (int day = 1; day <= 90; day++) {
			now += DAY;
			int passed = passed(staff);
			assertTrue("day " + day, passed - before <= 1);
			if (day < 14) { assertEquals(0, passed); }
			before = passed;
		}
		assertEquals(20, before);
	}

	/** The limit is turned on, or made shorter, after passwords were noted. */
	@Test public void aNewLimitDoesNotEndThemTogether() {
		rules(0, 3);
		List<User> staff = staff(20);
		now += 200 * DAY;
		rules(90, 3);
		assertEquals(0, passed(staff));
		rules(365, 3);
		assertEquals(0, passed(staff));
		for (int day = 0; day < 20; day++) {
			now += 10 * DAY;
			PasswordAge.due(staff.get(0));
		}
		rules(60, 3);
		assertEquals(0, passed(staff));
	}

	/** More accounts than days in the limit. */
	@Test public void aLargeFacilityIsSpreadEvenly() {
		List<User> staff = staff(60);
		rules(30, 3);
		Map<Long, Integer> byDay = new HashMap<>();
		for (User user : staff) { byDay.merge(PasswordAge.due(user).daysLeft, 1, Integer::sum); }
		assertTrue(byDay.toString(), Collections.max(byDay.keySet()) <= 30 && Collections.min(byDay.keySet()) >= 14);
		assertTrue(byDay.toString(), Collections.max(byDay.values()) <= 6);
	}

	@Test public void oneThatHadEndedStaysEnded() {
		rules(90, 3);
		User user = user(password(1));
		use(95);
		assertTrue(PasswordAge.due(user).passed);
		now += 40 * DAY;
		assertTrue("the server was off", PasswordAge.due(user).passed);
		rules(60, 3);
		assertTrue("a shorter limit", PasswordAge.due(user).passed);
	}

	@Test public void aClockThatIsSetForwardEndsNone() {
		rules(90, 3);
		List<User> staff = staff(20);
		assertEquals(0, passed(staff));
		now += 3650 * DAY;
		assertEquals(0, passed(staff));
		now = START + DAY;
		assertEquals("and back again", 0, passed(staff));
		int before = 0;
		for (int day = 1; day <= 100; day++) {
			now += DAY;
			int passed = passed(staff);
			assertTrue("day " + day, passed - before <= 1);
			before = passed;
		}
		assertEquals("the limit counts again", 20, before);
	}

	/** An empty battery: the server starts in 1970 or so, and is set right later. */
	@Test public void aClockThatGoesBackEndsNone() {
		rules(90, 3);
		List<User> staff = staff(20);
		User old = user(password(1));
		Map<User, Date> days = new LinkedHashMap<>();
		for (User user : staff) { days.put(user, PasswordAge.due(user).on); }
		now = 1_000_000_000_000L;
		assertEquals(0, passed(staff));
		now += HOURS_AWAY;
		users().changePassword(old, password(2));
		Context.flushSession();
		now = START + 2 * DAY;
		for (User user : staff) { assertEquals("the days are as before", days.get(user), PasswordAge.due(user).on); }
		assertEquals("changed in the meantime", 88, PasswordAge.due(old).daysLeft);

		now = 1_000_000_000_000L;
		assertEquals(0, passed(staff));
		for (int day = 0; day < 30; day++) {
			now += DAY;
			assertEquals("it stays wrong", 0, passed(staff.subList(staff.size() - 5, staff.size())));
		}
		now = START + 60 * DAY;
		int ended = passed(staff);
		now += DAY;
		assertTrue("set right after a month: " + ended, ended < 10);
	}

	private static final long HOURS_AWAY = 5 * PasswordAge.HOUR;

	@Test public void aFaultKeepsNobodyFromSigningIn() {
		rules(90, 3);
		User user = user(password(1));
		PasswordAge.clock = () -> { throw new IllegalStateException("made up"); };
		assertNull(PasswordAge.due(user));
	}

	/** The state has one row. When it is lost, passwords can still be set, and it is made again. */
	@Test public void aLostStateIsMadeAgain() {
		rules(90, 3);
		User user = user(password(1));
		for (Runnable set : new Runnable[] { () -> change(stored(user), password(2)), () -> reset(user, password(3)), () -> user(password(1)) }) {
			sql("DELETE FROM liberiaemr_password_state");
			set.run();
			Context.flushSession();
			assertEquals(1, rows("SELECT state_id, applied_days FROM liberiaemr_password_state WHERE applied_days = 90").size());
		}
		sql("DELETE FROM liberiaemr_password_state");
		assertEquals("signing in", 90, PasswordAge.due(user).daysLeft);
		refused(user, password(2));
	}

	/** The notice can be turned off. The services still have to be named before the first password ends. */
	@Test public void withoutANoticeNoneEndsAtOnce() {
		List<User> staff = staff(20);
		set(PasswordAge.GP_NOTICE, "0");
		rules(90, 3);
		for (User user : staff) { assertTrue(PasswordAge.due(user).daysLeft >= 14); }
		rules(10, 3);
		for (User user : staff) { assertTrue("a short limit", PasswordAge.due(user).daysLeft >= 9); }
		rules(1, 3);
		assertEquals(0, passed(staff));
	}

	/** On MariaDB two new users at the same moment would wait for each other. H2 has no such locks, so the statements are read. */
	@Test public void aNewUserTakesNoLock() {
		rules(90, 3);
		User user = user(password(1));
		sql("DELETE FROM liberiaemr_password");
		List<String> sent = new ArrayList<>();
		Context.getRegisteredComponents(DbSessionFactory.class).get(0).getCurrentSession().doWork(connection -> {
			Connection recorded = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] { Connection.class }, (proxy, method, sentValues) -> {
				if ("prepareStatement".equals(method.getName())) { sent.add((String) sentValues[0]); }
				return method.invoke(connection, sentValues);
			});
			PasswordAge.note(recorded, user.getUserId(), null, new PasswordAge.Stored("made-up", "salt"), 3, 90);
		});
		assertEquals(1, kept(user));
		assertTrue(sent.toString(), sent.stream().anyMatch(sql -> sql.startsWith("INSERT INTO liberiaemr_password ")));
		for (String sql : sent) {
			assertFalse(sql, sql.contains("FROM liberiaemr_password ") && (sql.contains("FOR UPDATE") || sql.contains("DELETE")));
		}
	}

	// --- the pages and the answers of REST ------------------------------------------------------------------------

	/** They look for the mark themselves. For the age, they are led to their own page for the password. */
	@Test public void theLegacyPagesAskToo() throws Exception {
		rules(90, 3);
		User user = user(password(1));
		signIn(user, password(1));
		assertEquals(200, send(in(new MockHttpSession(), "GET /admin/index.htm")).getStatus());
		use(90);
		signIn(user, password(1));
		MockHttpSession session = new MockHttpSession();
		for (String page : new String[] { "GET /admin/index.htm", "GET /index.htm", "POST /admin/users/user.form", "GET /patientDashboard.form" }) {
			assertEquals(page, "/openmrs/admin/users/changePassword.form", send(in(session, page)).getRedirectedUrl());
		}
		for (String needed : new String[] { "GET /admin/users/changePassword.form", "POST /admin/users/changePassword.form", "GET /logout", "GET /ms/logout",
		        "GET /csrfguard", "GET /openmrs.js", "GET /images/alert.gif", "GET /health/started", "GET /spa/home" }) {
			assertNull(needed, send(in(session, needed)).getRedirectedUrl());
		}
		changeOwn(password(1), password(2));
		assertNull(send(in(session, "GET /admin/index.htm")).getRedirectedUrl());
		use(90);
		set(PasswordChange.GP_ENFORCED, "false");
		signIn(user, password(2));
		assertNull("with the setting only", send(in(new MockHttpSession(), "GET /admin/index.htm")).getRedirectedUrl());
	}

	/** What REST makes of the refusal. PasswordReset.cy.ts expects the same of a running server. */
	@Test public void anAdministratorIsToldWhyByRest() throws Exception {
		rules(90, 3);
		User user = user(password(1));
		change(user, password(2));
		DispatcherServlet servlet = PasswordChangeFilterTest.servlet(applicationContext);
		for (String[] sent : new String[][] { { "/rest/v1/password/", "newPassword" }, { "/rest/v1/user/", "password" } }) {
			MockHttpServletRequest request = request("POST /ws" + sent[0] + user.getUuid());
			request.setServletPath("/ws");
			request.setPathInfo(sent[0] + user.getUuid());
			request.setContentType("application/json");
			request.setContent(("{\"" + sent[1] + "\":\"" + password(1) + "\"}").getBytes(StandardCharsets.UTF_8));
			MockHttpServletResponse response = new MockHttpServletResponse();
			servlet.service(request, response);
			assertEquals(sent[0] + response.getContentAsString(), 500, response.getStatus());
			assertTrue(response.getContentAsString(), response.getContentAsString().contains("one of your last 3 passwords"));
			undo();
		}
	}

	// --- one of the last passwords ---------------------------------------------------------------------------

	@Test public void oneOfTheLastThreeIsRefusedOnEveryWay() {
		rules(90, 3);
		User user = user(password(1));
		change(user, password(2));
		change(user, password(3));
		for (int used = 1; used <= 3; used++) {
			String typed = password(used);
			refused("an administrator, REST", () -> users().changePassword(stored(user), typed));
			refused("an administrator, legacy page", () -> users().changePassword(stored(user), null, typed));
			refused("the link of this module", () -> reset(user, typed));
			refused("the link of OpenMRS", () -> byActivationKey(user, typed));
			refused("the secret answer", () -> bySecretAnswer(user, password(3), typed));
			if (used < 3) {
				refused("the user", () -> own(user, password(3), typed));
				refused("the user, legacy page", () -> users().changePassword(stored(user), password(3), typed));
			}
			else { refusedByCore(() -> own(user, password(3), typed)); }
			signIn(user, password(3));
			Context.authenticate("admin", "test");
		}
		change(stored(user), password(4));
		assertEquals(3, kept(user));
		refused(user, password(2));
		change(stored(user), password(1));
		signIn(user, password(1));
	}

	/** Each way also notes the password that it sets, and its day. */
	@Test public void everyWayIsNoted() {
		rules(90, 3);
		User user = user(password(1));
		Runnable[] ways = { () -> users().changePassword(stored(user), password(2)), () -> users().changePassword(stored(user), null, password(3)),
		        () -> reset(user, password(4)), () -> byActivationKey(user, password(5)), () -> bySecretAnswer(user, password(5), password(6)),
		        () -> own(user, password(6), password(7)), () -> users().changePassword(stored(user), password(7), password(8)),
		        () -> users().changeHashedPassword(stored(user), Security.encodeString(password(9) + "made-up-salt"), "made-up-salt") };
		for (int way = 0; way < ways.length; way++) {
			now += 10 * DAY;
			assertEquals(80, PasswordAge.due(user).daysLeft);
			ways[way].run();
			Context.flushSession();
			assertEquals("way " + way, 90, PasswordAge.due(user).daysLeft);
			assertEquals("way " + way, Math.min(3, way + 2), kept(user));
			Context.authenticate("admin", "test");
			for (int used = Math.max(1, way); used <= way + 2; used++) { refused(user, password(used)); }
		}
	}

	/** Somebody who does not know the password learns nothing about it. */
	@Test public void aWrongOldPasswordIsAnsweredAsBefore() {
		rules(90, 3);
		User user = user(password(1));
		refusedByCore(() -> own(user, "wrong", password(1)));
		refusedByCore(() -> bySecretAnswer(user, password(1), password(1), "wrong"));
		refusedByCore(() -> users().changePasswordUsingActivationKey("made-up", password(1)));
		refusedByCore(() -> reset(user, password(1), "another-token"));
	}

	@Test public void thePasswordBeforeTheUpgradeCountsToo() {
		User user = user(password(1));
		rules(0, 3);
		change(user, password(2));
		refused(user, password(1));
		assertEquals(2, kept(user));
	}

	@Test public void anotherUserMayChooseTheSame() {
		rules(90, 3);
		user(password(1));
		user(password(1));
	}

	@Test public void onlyHashesAreKept() {
		rules(90, 3);
		User user = user(password(1));
		change(user, password(2));
		for (Object[] row : rows("SELECT password_hash, salt FROM liberiaemr_password WHERE user_id = " + user.getUserId())) {
			assertEquals("SHA-512, as OpenMRS makes it", 128, String.valueOf(row[0]).length());
			assertTrue(String.valueOf(row[1]).length() >= 128);
		}
		assertFalse("in no property of the user", new HashSet<>(user.getUserProperties().values()).toString().contains(password(2)));
	}

	@Test public void theResetLinkStillWorksAfterARefusal() {
		rules(90, 3);
		User user = user(password(1));
		token(user, "made-up-token");
		refused("used before", () -> resets().confirmPasswordReset("made-up-token", password(1)));
		resets().confirmPasswordReset("made-up-token", password(2));
		signIn(user, password(2));
	}

	// --- for the administrator ----------------------------------------------------------------------------------

	@Test @SuppressWarnings("unchecked") public void anAdministratorSeesTheAgeOfEveryPassword() {
		User before = user(password(1));
		User service = user(password(1));
		rules(90, 3);
		set(PasswordAge.GP_SERVICES, service.getUsername());
		User user = user(password(1));
		now += 10 * DAY;
		Map<String, Object> answer = new PasswordAccountsController().accounts().getBody();
		assertEquals(90, answer.get("expiryDays"));
		Map<Object, Map<String, Object>> accounts = new HashMap<>();
		for (Map<String, Object> account : (List<Map<String, Object>>) answer.get("accounts")) { accounts.put(account.get("uuid"), account); }
		assertEquals(10L, accounts.get(user.getUuid()).get("ageInDays"));
		assertEquals(80L, accounts.get(user.getUuid()).get("daysLeft"));
		assertEquals(false, accounts.get(user.getUuid()).get("serviceAccount"));
		assertNull("not known", accounts.get(before.getUuid()).get("ageInDays"));
		assertNotNull(accounts.get(before.getUuid()).get("mustChangeOn"));
		assertEquals(true, accounts.get(service.getUuid()).get("serviceAccount"));
		assertNull(accounts.get(service.getUuid()).get("daysLeft"));
		Set<String> shown = new HashSet<>(Arrays.asList("uuid", "username", "systemId", "serviceAccount", "dateSet", "ageInDays", "mustChangeOn", "daysLeft"));
		assertEquals(shown, accounts.get(user.getUuid()).keySet());
		signIn(user, password(1));
		assertEquals(403, new PasswordAccountsController().accounts().getStatusCode().value());
	}

	// --- helpers --------------------------------------------------------------------------------------------------

	private static String password(int number) { return "Made-up-password" + number; }

	private static UserService users() { return Context.getUserService(); }

	private static void rules(int days, int last) {
		set(PasswordAge.GP_DAYS, String.valueOf(days));
		set(PasswordAge.GP_LAST, String.valueOf(last));
	}

	private static void set(String property, String value) {
		Context.authenticate("admin", "test");
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
		Context.flushSession();
	}

	private static User user(String password) {
		Context.authenticate("admin", "test");
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Made", null, "Up"));
		user.getPerson().setGender("F");
		user.setUsername("age-" + System.nanoTime());
		user.addRole(users().saveRole(new Role("Made up " + System.nanoTime(), "Holds nothing")));
		user.setUserProperty("other", "kept");
		users().createUser(user, password);
		Context.flushSession();
		return user;
	}

	private static List<User> staff(int count) {
		List<User> staff = new ArrayList<>();
		for (int i = 0; i < count; i++) { staff.add(user(password(1))); }
		return staff;
	}

	private static int passed(List<User> staff) {
		int passed = 0;
		for (User user : staff) { if (PasswordAge.due(user).passed) { passed++; } }
		return passed;
	}

	/** On a server that is in use. */
	private void use(int days) {
		for (int day = 0; day < days; day++) {
			now += DAY;
			PasswordAge.accounts();
		}
	}

	private static User stored(User user) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_USERS);
		try { return users().getUser(user.getUserId()); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_USERS); }
	}

	private static void signIn(User user, String password) {
		Context.logout();
		Context.authenticate(user.getUsername(), password);
	}

	private static void changeOwn(String from, String to) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try { users().changePassword(from, to); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
		Context.flushSession();
	}

	private static void change(User user, String to) {
		users().changePassword(user, to);
		Context.flushSession();
	}

	private static void own(User user, String from, String to) {
		String present = from.equals("wrong") ? password(1) : from;
		signIn(user, present);
		try { changeOwn(from, to); }
		finally { Context.clearSession(); Context.authenticate("admin", "test"); }
	}

	private static void bySecretAnswer(User user, String present, String to) { bySecretAnswer(user, present, to, "made-up answer"); }

	private static void bySecretAnswer(User user, String present, String to, String answer) {
		Context.authenticate("admin", "test");
		users().changeQuestionAnswer(stored(user), "made-up question", "made-up answer");
		Context.flushSession();
		signIn(user, present);
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			users().changePasswordUsingSecretAnswer(answer, to);
			Context.flushSession();
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
			Context.clearSession();
			Context.authenticate("admin", "test");
		}
	}

	private static void byActivationKey(User user, String to) {
		String key = "made-up-key-" + System.nanoTime();
		sql("UPDATE users SET activation_key = '" + Security.encodeString(key) + ":" + (System.currentTimeMillis() + DAY) + "' WHERE user_id = "
		        + user.getUserId());
		Context.clearSession();
		users().changePasswordUsingActivationKey(key, to);
	}

	private static void reset(User user, String to) { reset(user, to, null); }

	private static void reset(User user, String to, String other) {
		String token = "token-" + System.nanoTime();
		token(user, token);
		resets().confirmPasswordReset(other == null ? token : other, to);
	}

	private static LiberiaEMRServiceImpl resets() {
		PasswordResetTokenDao dao = new PasswordResetTokenDao();
		ReflectionTestUtils.setField(dao, "sessionFactory", Context.getRegisteredComponents(DbSessionFactory.class).get(0));
		LiberiaEMRServiceImpl service = new LiberiaEMRServiceImpl();
		service.setTokenDao(dao);
		service.setUserService(users());
		return service;
	}

	private static void token(User user, String token) {
		sql("INSERT INTO liberiaemr_password_reset_token (user_id, token, date_created, date_expires, voided) VALUES (" + user.getUserId() + ", '"
		        + token + "', NOW(), DATEADD('DAY', 1, NOW()), FALSE)");
	}

	private static void put(User user, String password) {
		sql("UPDATE users SET password = '" + Security.encodeString(password + "another-salt") + "', salt = 'another-salt' WHERE user_id = " + user.getUserId());
		Context.clearSession();
	}

	private static void refused(User user, String password) { refused(password, () -> users().changePassword(stored(user), password)); }

	private static void refused(String who, Runnable set) {
		Context.flushSession();
		try {
			set.run();
			fail(who);
		}
		catch (PasswordAge.UsedBefore e) { assertTrue(e.getMessage(), e.getMessage().contains("last 3 passwords")); }
		finally { undo(); }
	}

	/** In a test the transaction goes on, so what was not written is dropped. */
	private static void undo() {
		Context.clearSession();
		Context.authenticate("admin", "test");
	}

	private static void refusedByCore(Runnable set) {
		try {
			set.run();
			fail("refused");
		}
		catch (PasswordAge.UsedBefore e) { fail(e.getMessage()); }
		catch (APIException expected) { }
		finally { undo(); }
	}

	private static long kept(User user) {
		return ((Number) rows("SELECT COUNT(*), 1 FROM liberiaemr_password WHERE user_id = " + user.getUserId()).get(0)[0]).longValue();
	}

	@SuppressWarnings("unchecked")
	private static List<Object[]> rows(String sql) { return Context.getRegisteredComponents(DbSessionFactory.class).get(0).getCurrentSession().createSQLQuery(sql).list(); }

	private static void sql(String sql) { Context.getRegisteredComponents(DbSessionFactory.class).get(0).getCurrentSession().createSQLQuery(sql).executeUpdate(); }

	/** What the session resource answers to this user, past the real controller. */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> session(MockHttpSession session) {
		Map<String, Object> user = new LinkedHashMap<>();
		user.put("userProperties", new HashMap<>(Context.getAuthenticatedUser().getUserProperties()));
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("user", user);
		return (Map<String, Object>) new PasswordChangeSessionAdvice().beforeBodyWrite(body, null, null, null,
		    new ServletServerHttpRequest(in(session, "GET /ws/rest/v1/session")), null);
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> properties(Map<String, Object> session) {
		return (Map<String, Object>) ((Map<String, Object>) session.get("user")).get("userProperties");
	}

	private static MockHttpServletRequest basic(User user, String password) {
		MockHttpServletRequest request = request(RECORD);
		request.addHeader("Authorization", "Basic "
		        + Base64.getEncoder().encodeToString((user.getUsername() + ":" + password).getBytes(StandardCharsets.UTF_8)));
		return request;
	}

	private static MockHttpServletRequest in(MockHttpSession session, String methodAndPath) {
		MockHttpServletRequest request = request(methodAndPath);
		request.setSession(session);
		request.setRequestedSessionId(session.getId());
		request.setRequestedSessionIdValid(true);
		return request;
	}

	private static MockHttpServletRequest request(String methodAndPath) {
		String[] parts = methodAndPath.split(" ");
		MockHttpServletRequest request = new MockHttpServletRequest(parts[0], "/openmrs" + parts[1]);
		request.setContextPath("/openmrs");
		request.setServletPath(parts[1]);
		return request;
	}

	/** With the filter that signs a user in, inside ours as on the server. */
	private static MockHttpServletResponse send(MockHttpServletRequest request) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		new PasswordChangeFilter().doFilter(request, response,
		    (req, res) -> new AuthorizationFilter().doFilter(req, res, (in, out) -> { }));
		return response;
	}
}
