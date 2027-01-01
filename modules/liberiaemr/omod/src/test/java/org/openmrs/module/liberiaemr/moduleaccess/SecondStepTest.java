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
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletResponse;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ServiceContext;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.api.context.UserContext;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.audit.AuditLogWriter;
import org.openmrs.module.liberiaemr.web.controller.SecondStepController;
import org.openmrs.module.liberiaemr.web.moduleaccess.NoStoreFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.SecondStepFilter;
import org.openmrs.module.liberiaemr.web.session.SecondStepSessionAdvice;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;

/** The code of an authenticator app after the password (LE-712). Made-up accounts, a made-up key and a phone of this test. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class SecondStepTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Made-up-password1";
	private static final String KEY = Base64.getEncoder().encodeToString("made-up-key-of-32-bytes-for-test".getBytes(StandardCharsets.UTF_8));
	static final long MINUTE = 60_000L;
	private final Map<String, String> environment = new HashMap<>();
	private final TestPhone phone = new TestPhone();
	private final SecondStepController controller = new SecondStepController();
	private final List<Object> audited = new ArrayList<>();
	private long now = 1_800_000_000_000L;

	static void tables() {
		// Before any user is made: H2 commits when a table is created. As in liquibase.xml.
		sql("CREATE TABLE IF NOT EXISTS liberiaemr_second_step (user_id INT PRIMARY KEY, secret VARCHAR(255) NOT NULL, salt VARCHAR(128) NOT NULL,"
		        + " date_enrolled TIMESTAMP NOT NULL, used_codes VARCHAR(2000), wrong_codes INT DEFAULT 0 NOT NULL,"
		        + " locks INT DEFAULT 0 NOT NULL, locked_until BIGINT DEFAULT 0 NOT NULL)");
		sql("CREATE TABLE IF NOT EXISTS liberiaemr_recovery_code (code_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL,"
		        + " code_hash VARCHAR(128) NOT NULL, salt VARCHAR(128) NOT NULL, date_used TIMESTAMP)");
		sql("DELETE FROM liberiaemr_recovery_code");
		sql("DELETE FROM liberiaemr_second_step");
	}

	@Before public void setUp() {
		tables();
		ModuleAccessInstaller.install();
		environment.put(SecondStep.ENV_KEY, KEY);
		SecondStep.environment = environment::get;
		SecondStep.codes = phone;
		SecondStep.clock = () -> now;
		AuditLogWriter audit = mock(AuditLogWriter.class);
		doAnswer(call -> audited.addAll(Arrays.asList(call.getArguments()))).when(audit).record(anyString(), anyString(), any(), any(), any());
		ReflectionTestUtils.setField(controller, "audit", audit);
		set(SecondStep.GP_ENABLED, "true");
		// As the authentication module does it on the server.
		Context.setUserContext(new UserContext(new SecondStepScheme()));
		Context.authenticate("admin", "test");
	}

	@After public void restore() {
		SecondStep.environment = System::getenv;
		SecondStep.codes = new SecondStepCodes();
		SecondStep.clock = System::currentTimeMillis;
		SecondStep.end();
		Context.setUserContext(new UserContext(Context.getAuthenticationScheme()));
	}

	// --- signing in ---------------------------------------------------------------------------------------------

	@Test public void theCodeIsAskedForAfterThePassword() throws Exception {
		User user = enrolled();
		assertEquals("required", outcome(signIn(user, PASSWORD, null)));
		assertFalse(Context.isAuthenticated());
		assertNull("a wrong password tells nothing about it", signIn(user, "wrong", code(0)).get("secondStep"));
		assertFalse(Context.isAuthenticated());
		signIn(user, PASSWORD, code(0));
		assertEquals(user, Context.getAuthenticatedUser());
	}

	/** REST, FHIR and the legacy login all ask OpenMRS in the same way. */
	@Test public void thePasswordAloneIsRefusedWhoeverAsks() {
		User user = enrolled();
		Context.logout();
		for (int i = 0; i < 2; i++) {
			try {
				Context.setUserContext(new UserContext(new SecondStepScheme()));
				Context.authenticate(user.getUsername(), PASSWORD);
				throw new AssertionError("signed in");
			}
			catch (ContextAuthenticationException expected) { assertFalse(Context.isAuthenticated()); }
		}
	}

	@Test public void aUserWithoutItNoticesNothing() throws Exception {
		User user = user("Edits nobody");
		for (String value : new String[] { "true", "false", "" }) {
			set(SecondStep.GP_ENABLED, value);
			assertNull(signIn(user, PASSWORD, null).get("secondStep"));
			assertEquals(user, Context.getAuthenticatedUser());
			assertNull("a code that nobody asked for", signIn(user, PASSWORD, "123456").get("secondStep"));
			assertEquals(user, Context.getAuthenticatedUser());
		}
	}

	@Test public void turnedOffNobodyIsAsked() throws Exception {
		User user = enrolled();
		set(SecondStep.GP_ENABLED, "false");
		assertNull(signIn(user, PASSWORD, null).get("secondStep"));
		assertEquals(user, Context.getAuthenticatedUser());
	}

	@Test public void aCodeWorksOnce() throws Exception {
		User user = enrolled();
		signIn(user, PASSWORD, code(0));
		assertEquals("used", outcome(signIn(user, PASSWORD, code(0))));
		now += MINUTE;
		assertEquals("the same one, which is still in time", "used", outcome(signIn(user, PASSWORD, code(-MINUTE))));
		signIn(user, PASSWORD, code(0));
		assertTrue(Context.isAuthenticated());
		assertEquals("and not after a later one", "used", outcome(signIn(user, PASSWORD, code(-MINUTE))));
		for (int i = 0; i < 20; i++) {
			now += MINUTE / 2;
			signIn(user, PASSWORD, code(MINUTE));
			assertTrue(Context.isAuthenticated());
			for (long away = -MINUTE / 2; away <= MINUTE; away += MINUTE / 2) {
				if (i > 2) { assertEquals("used", outcome(signIn(user, PASSWORD, code(away)))); }
			}
		}
		now += 10 * MINUTE;
		enrolled(user);
		assertEquals("the one that set it up counts too", "used", outcome(signIn(user, PASSWORD, code(0))));
	}

	@Test public void aSlowPhoneWorksAndAWrongClockIsNamed() throws Exception {
		for (long away : new long[] { -MINUTE, MINUTE }) {
			User user = enrolled();
			signIn(user, PASSWORD, code(away));
			assertTrue(String.valueOf(away), Context.isAuthenticated());
		}
		// One that lies ahead was seen by whoever stood by, and would be right later.
		User fast = enrolled();
		String ahead = code(5 * MINUTE);
		assertEquals("late", outcome(signIn(fast, PASSWORD, ahead)));
		now += 4 * MINUTE;
		assertEquals("used", outcome(signIn(fast, PASSWORD, ahead)));
		now += MINUTE;
		assertEquals("used", outcome(signIn(fast, PASSWORD, ahead)));
		signIn(fast, PASSWORD, code(MINUTE));
		assertTrue("the next one is right", Context.isAuthenticated());
		for (long away : new long[] { -2 * MINUTE, -9 * MINUTE, 9 * MINUTE }) {
			Map<String, Object> told = signIn(enrolled(), PASSWORD, code(away));
			assertEquals("late", outcome(told));
			assertNotNull(((Map<?, ?>) told.get("secondStep")).get("serverTime"));
		}
		assertEquals("wrong", outcome(signIn(enrolled(), PASSWORD, code(-60 * MINUTE))));
	}

	@Test public void wrongCodesAreLimited() throws Exception {
		User user = enrolled();
		for (int i = 1; i < SecondStep.WRONG_CODES; i++) { assertEquals("wrong", outcome(signIn(user, PASSWORD, wrong()))); }
		Map<String, Object> told = signIn(user, PASSWORD, wrong());
		assertEquals("locked", outcome(told));
		assertEquals(5L, ((Map<?, ?>) told.get("secondStep")).get("minutes"));
		assertEquals("also the right one", "locked", outcome(signIn(user, PASSWORD, code(0))));
		assertEquals("without a code it is asked for", "required", outcome(signIn(user, PASSWORD, null)));
		now += 5 * MINUTE;
		for (int i = 1; i < SecondStep.WRONG_CODES; i++) { assertEquals("wrong", outcome(signIn(user, PASSWORD, wrong()))); }
		assertEquals("twice as long", 10L, ((Map<?, ?>) signIn(user, PASSWORD, "AAAAA-AAAAA").get("secondStep")).get("minutes"));
		now += 10 * MINUTE;
		signIn(user, PASSWORD, code(0));
		assertTrue(Context.isAuthenticated());
		now += MINUTE;
		for (int i = 1; i < SecondStep.WRONG_CODES; i++) { signIn(user, PASSWORD, wrong()); }
		assertEquals("a right one starts again", 5L, ((Map<?, ?>) signIn(user, PASSWORD, wrong()).get("secondStep")).get("minutes"));
		now -= 3650L * 24 * 60 * MINUTE;
		signIn(user, PASSWORD, code(0));
		assertTrue("a clock that went back keeps nobody out", Context.isAuthenticated());
	}

	// --- recovery codes, and a new phone ---------------------------------------------------------------------------

	@Test public void aRecoveryCodeWorksOnceInPlaceOfThePhone() throws Exception {
		User user = user("Edits nobody");
		List<String> codes = enrolled(user);
		assertEquals(SecondStep.RECOVERY_CODES, new HashSet<>(codes).size());
		for (String code : codes) { assertTrue("80 random bits in groups of four", code.matches("([A-HJ-NP-Z2-9]{4}-){3}[A-HJ-NP-Z2-9]{4}")); }
		signIn(user, PASSWORD, codes.get(3).toLowerCase().replace("-", " "));
		assertEquals(user, Context.getAuthenticatedUser());
		assertEquals(9, controller.status().getBody().get("recoveryCodesLeft"));
		assertEquals("wrong", outcome(signIn(user, PASSWORD, codes.get(3))));
		signIn(user, PASSWORD, codes.get(4));
		assertTrue(Context.isAuthenticated());

		assertEquals(400, controller.recoveryCodes(sent("code", codes.get(4))).getStatusCode().value());
		ResponseEntity<Map<String, Object>> made = controller.recoveryCodes(sent("code", code(0)));
		assertEquals(200, made.getStatusCode().value());
		assertEquals(10, controller.status().getBody().get("recoveryCodesLeft"));
		assertEquals("the earlier ones have ended", "wrong", outcome(signIn(user, PASSWORD, codes.get(5))));
	}

	@Test public void onlyHashesAndAnEncryptedSecretAreKept() throws Exception {
		User user = user("Edits nobody");
		List<String> codes = enrolled(user);
		String stored = Arrays.deepToString(rows("SELECT * FROM liberiaemr_second_step").toArray())
		        + Arrays.deepToString(rows("SELECT * FROM liberiaemr_recovery_code").toArray());
		assertFalse(stored.contains(TestPhone.SECRET));
		assertFalse(stored.contains(code(0)));
		for (String code : codes) { assertFalse(stored.contains(code) || stored.contains(code.replace("-", ""))); }
		assertTrue("in no property of the user", user.getUserProperties().keySet().stream().noneMatch(name -> name.startsWith("authentication")));

		User other = user("Edits nobody");
		enrolled(other);
		sql("UPDATE liberiaemr_second_step SET secret = (SELECT s.secret FROM liberiaemr_second_step s WHERE s.user_id = " + user.getUserId()
		        + ") WHERE user_id = " + other.getUserId());
		assertEquals("the secret of somebody else does not open it", "unavailable", outcome(signIn(other, PASSWORD, code(MINUTE))));
	}

	/** A restore on another server, which has another key or none. */
	@Test public void withoutTheKeyRecoveryCodesStillWork() throws Exception {
		User user = user("Edits nobody");
		List<String> codes = enrolled(user);
		for (String key : new String[] { null, "", "c2hvcnQ=", "no Base64", Base64.getEncoder().encodeToString("another-key-with-32-bytes-in-it!".getBytes()) }) {
			environment.put(SecondStep.ENV_KEY, key);
			assertEquals("unavailable", outcome(signIn(user, PASSWORD, code(MINUTE))));
		}
		signIn(user, PASSWORD, codes.get(0));
		assertTrue(Context.isAuthenticated());
		environment.put(SecondStep.ENV_KEY, null);
		assertEquals(503, controller.start(sent("password", PASSWORD), new MockHttpSession()).getStatusCode().value());
	}

	@Test public void settingItUpNeedsACodeOfThatSecret() throws Exception {
		User user = user("Edits nobody");
		signIn(user, PASSWORD, null);
		MockHttpSession session = new MockHttpSession();
		assertEquals("expired", controller.confirm(sent("code", code(0)), session).getBody().get("outcome"));
		Map<String, Object> offer = controller.start(sent("password", PASSWORD), session).getBody();
		assertEquals(TestPhone.SECRET, offer.get("secret"));
		assertFalse("nothing is stored yet", SecondStep.enrolled(user));
		for (String code : new String[] { null, "", "12345", wrong() }) {
			assertEquals("wrong", controller.confirm(sent("code", code), session).getBody().get("outcome"));
		}
		assertEquals(10, ((List<?>) controller.confirm(sent("code", code(0)), session).getBody().get("recoveryCodes")).size());
		assertTrue(SecondStep.enrolled(user));
		assertEquals("once", "expired", controller.confirm(sent("code", code(0)), session).getBody().get("outcome"));

		// An offer of an open page from before that does not take the place of the phone that is set up now.
		User second = user("Edits nobody");
		signIn(second, PASSWORD, null);
		MockHttpSession open = new MockHttpSession();
		assertEquals(200, controller.start(sent("password", PASSWORD), open).getStatusCode().value());
		enrolled(second);
		String phone = phone(second);
		assertEquals("expired", controller.confirm(sent("code", code(0)), open).getBody().get("outcome"));
		assertEquals("the owner's phone stays", phone, phone(second));
		now += MINUTE;
		assertEquals(200, controller.start(sent("code", code(0)), open).getStatusCode().value());
		SecondStep.reset(second, () -> { });
		assertEquals("taken away meanwhile", "expired", controller.confirm(sent("code", code(0)), open).getBody().get("outcome"));
		assertFalse(SecondStep.enrolled(second));
		signIn(user, PASSWORD, code(0));
		now += MINUTE;

		// Another phone: an open page alone is not enough for that.
		now += MINUTE;
		assertEquals("required", controller.start(sent("password", PASSWORD), session).getBody().get("outcome"));
		assertEquals("wrong", controller.start(sent("code", wrong()), session).getBody().get("outcome"));
		assertEquals(200, controller.start(sent("code", code(0)), session).getStatusCode().value());

		// What was offered to one user is not for the next one in the same browser.
		User next = user("Edits nobody");
		signIn(next, PASSWORD, null);
		assertEquals("expired", controller.confirm(sent("code", code(0)), session).getBody().get("outcome"));
		set(SecondStep.GP_ENABLED, "false");
		signIn(next, PASSWORD, null);
		assertEquals("off", 503, controller.start(sent("password", PASSWORD), session).getStatusCode().value());
	}

	// --- roles that must have it ------------------------------------------------------------------------------------

	@Test public void aRoleThatMustHaveItIsServedAfterSettingItUp() throws Exception {
		User user = user("Must have it");
		String role = user.getRoles().iterator().next().getRole();
		set(SecondStep.GP_ROLES, "Another role, " + role.toUpperCase());
		MockHttpSession session = new MockHttpSession();
		assertEquals(Boolean.TRUE, told(user, session).get("required"));
		for (String refused : new String[] { "GET /ws/rest/v1/patient", "GET /ws/fhir2/R4/Patient", "POST /ws/rest/v1/session",
		        "POST /ws/rest/v1/liberiaemr/secondstep/recoverycodes", "DELETE /ws/rest/v1/liberiaemr/secondstep/a", "GET /ws/rest/v1/session/../patient" }) {
			MockHttpServletResponse answer = send(refused, session);
			assertEquals(refused, 403, answer.getStatus());
			assertTrue(refused, answer.getContentAsString().contains("\"liberiaemr.secondStepRequired\""));
		}
		for (String served : new String[] { "GET /ws/rest/v1/session", "DELETE /ws/rest/v1/session", "POST /ws/rest/v1/password", "GET /ws/liberiaemr/health",
		        "GET /ws/rest/v1/liberiaemr/secondstep", "POST /ws/rest/v1/liberiaemr/secondstep/start", "POST /ws/rest/v1/liberiaemr/secondstep/confirm",
		        "GET /ws/fhir2/R4/metadata", "GET /spa/two-factor-auth", "GET /health/started", "GET /logout" }) {
			assertEquals(served, 299, send(served, session).getStatus());
		}
		assertEquals("/openmrs/spa/two-factor-auth", send("GET /index.htm", session).getRedirectedUrl());

		assertEquals(200, controller.start(sent("password", PASSWORD), session).getStatusCode().value());
		assertEquals(200, controller.confirm(sent("code", code(0)), session).getStatusCode().value());
		assertEquals(299, send("GET /ws/rest/v1/patient", session).getStatus());
		assertEquals(299, send("GET /index.htm", session).getStatus());
	}

	@Test public void aProgramWithSuchARoleIsRefusedAndAServiceIsNot() throws Exception {
		User user = user("Must have it");
		set(SecondStep.GP_ROLES, user.getRoles().iterator().next().getRole());
		for (String path : new String[] { "/ws/rest/v1/patient", "/ws/fhir2/R4/Patient" }) {
			MockHttpServletResponse answer = withPassword(user, path);
			assertEquals(403, answer.getStatus());
			assertTrue(answer.getContentAsString().contains("liberiaemr.secondStepRequired"));
			assertFalse("signed out", Context.isAuthenticated());
		}
		assertEquals("can set it up", 299, withPassword(user, "/ws/rest/v1/liberiaemr/secondstep").getStatus());
		set(PasswordAge.GP_SERVICES, "another, " + user.getUsername());
		assertEquals(299, withPassword(user, "/ws/rest/v1/patient").getStatus());
		assertNull(told(user, new MockHttpSession()).get("required"));
	}

	@Test public void whoHasToIsDecidedAtTheSignIn() throws Exception {
		User user = user("Must have it later");
		String role = user.getRoles().iterator().next().getRole();
		MockHttpSession session = new MockHttpSession();
		assertNull("nobody has to as shipped", told(user, session).get("required"));
		assertEquals(299, send("GET /ws/rest/v1/patient", session).getStatus());
		set(SecondStep.GP_ROLES, role);
		assertEquals("work goes on", 299, send("GET /ws/rest/v1/patient", session).getStatus());
		assertEquals(Boolean.TRUE, told(user, session).get("required"));
		assertEquals(403, send("GET /ws/rest/v1/patient", session).getStatus());

		// Nobody is kept from work by a role while it cannot be set up, or is off.
		environment.put(SecondStep.ENV_KEY, null);
		assertNull(told(user, session).get("required"));
		assertEquals(299, send("GET /ws/rest/v1/patient", session).getStatus());
		environment.put(SecondStep.ENV_KEY, KEY);
		set(SecondStep.GP_ENABLED, "false");
		signIn(user, PASSWORD, null);
		assertEquals(299, send("GET /ws/rest/v1/patient", new MockHttpSession()).getStatus());
	}

	@Test public void aRoleCountsThroughAnotherOne() throws Exception {
		User user = user("Holds the other one");
		User other = user("Is held");
		Role held = other.getRoles().iterator().next();
		user.getRoles().iterator().next().setInheritedRoles(new HashSet<>(Collections.singleton(held)));
		set(SecondStep.GP_ROLES, held.getRole());
		assertTrue(SecondStep.required(user));
		assertFalse(SecondStep.required(user("Is not in it")));
		enrolled(user);
		assertFalse(SecondStep.required(user));
	}

	@Test public void aFirstPhoneNeedsThePassword() throws Exception {
		User user = user("Edits nobody");
		signIn(user, PASSWORD, null);
		MockHttpSession session = new MockHttpSession();
		assertEquals("passwordRequired", controller.start(sent(), session).getBody().get("outcome"));
		for (int i = 1; i < 5; i++) { assertEquals("passwordWrong", controller.start(sent("password", "wrong"), session).getBody().get("outcome")); }
		assertEquals(200, controller.start(sent("password", PASSWORD), session).getStatusCode().value());
		for (int i = 1; i < 5; i++) { controller.start(sent("password", "wrong"), session); }
		assertTrue(Context.isAuthenticated());
		assertEquals(401, controller.start(sent("password", "wrong"), session).getStatusCode().value());
		assertFalse("the fifth one ends the session", Context.isAuthenticated());
		assertTrue(session.isInvalid());
	}

	@Test public void aNameThatIsNoRoleIsFound() {
		String role = user("Is one").getRoles().iterator().next().getRole().toLowerCase();
		assertEquals(Collections.singleton("made-up role"), SecondStep.unknownRoles(new HashSet<>(Arrays.asList(role, "made-up role"))));
	}

	// --- an administrator ---------------------------------------------------------------------------------------------

	@Test public void whoMayEditTheAccountTakesItAway() throws Exception {
		User user = enrolled();
		User clerk = user("Edits nobody");
		User editor = user("Edits accounts", PrivilegeConstants.EDIT_USERS);
		String admin = Context.getAuthenticatedUser().getUuid();
		User strong = user("Holds more", PrivilegeConstants.EDIT_USERS, PrivilegeConstants.EDIT_PATIENTS);
		enrolled(strong);
		enrolled(editor);
		signIn(clerk, PASSWORD, null);
		assertEquals(403, controller.reset(user.getUuid()).getStatusCode().value());
		now += MINUTE;
		signIn(editor, PASSWORD, code(0));
		assertEquals("one's own", 403, controller.reset(editor.getUuid()).getStatusCode().value());
		assertEquals("who holds more", 403, controller.reset(strong.getUuid()).getStatusCode().value());
		assertEquals("a super user", 403, controller.reset(admin).getStatusCode().value());
		assertEquals(403, controller.reset("made-up").getStatusCode().value());
		assertTrue(audited.isEmpty());

		assertEquals(204, controller.reset(user.getUuid()).getStatusCode().value());
		assertEquals("org.openmrs.module.liberiaemr.SecondStepReset", audited.get(0));
		assertEquals(user.getUuid(), audited.get(1));
		assertEquals(editor, audited.get(2));
		assertEquals(404, controller.reset(user.getUuid()).getStatusCode().value());
		assertEquals(0, SecondStep.recoveryCodesLeft(user));
		assertNull(signIn(user, PASSWORD, null).get("secondStep"));
		assertTrue(Context.isAuthenticated());
	}

	@Test public void withoutTheAuditLogNothingIsTakenAway() {
		User user = enrolled();
		AuditLogWriter broken = mock(AuditLogWriter.class);
		doThrow(new IllegalStateException("made up")).when(broken).record(anyString(), anyString(), any(), any(), any());
		ReflectionTestUtils.setField(controller, "audit", broken);
		try { controller.reset(user.getUuid()); }
		catch (IllegalStateException expected) { }
		assertTrue(SecondStep.enrolled(user));
	}

	// --- a fault ----------------------------------------------------------------------------------------------------------

	/** On, and the authentication module is gone: nobody gets in with the password alone. What needs no account goes on. */
	@Test public void withoutTheModuleSigningInStops() throws Exception {
		phone.missing = true;
		User user = enrolled();
		Context.logout();
		MockHttpServletResponse answer = new MockHttpServletResponse();
		send(basic(request("GET", "/ws/rest/v1/session"), user, PASSWORD), answer, (req, res) -> { });
		assertEquals(503, answer.getStatus());
		// Whatever the address is, and also when Spring wraps it.
		for (String address : new String[] { "/ms/legacyui/loginServlet", "/login%53ervlet", "/made-up.form" }) {
			for (boolean wrapped : new boolean[] { false, true }) {
				MockHttpServletResponse page = new MockHttpServletResponse();
				send(request("POST", address), page, (req, res) -> {
					try { Context.authenticate(user.getUsername(), PASSWORD); }
					catch (Error e) {
						if (!wrapped) { throw e; }
						throw new ServletException("as Spring does", e);
					}
				});
				assertEquals(address, 503, page.getStatus());
				assertFalse(Context.isAuthenticated());
			}
		}
		for (String open : new String[] { "GET /ws/rest/v1/session", "GET /ws/liberiaemr/health", "POST /ws/liberiaemr/passwordReset/request", "GET /index.htm" }) {
			boolean[] served = new boolean[1];
			send(request(open.split(" ")[0], open.split(" ")[1]), new MockHttpServletResponse(), (req, res) -> served[0] = true);
			assertTrue(open, served[0]);
		}
	}

	/** The setting cannot be read, and may be on. Only who signs in is refused. */
	@Test public void aFaultOfTheDatabaseStopsSigningInAndNothingElse() throws Exception {
		set(SecondStep.GP_ENABLED, "false");
		User user = user("Edits nobody");
		AdministrationService before = Context.getAdministrationService();
		AdministrationService broken = mock(AdministrationService.class, call -> {
			if (call.getArguments().length > 0 && String.valueOf((Object) call.getArgument(0)).startsWith("liberiaemr.secondStep")) { throw new IllegalStateException("made up"); }
			return call.getMethod().invoke(before, call.getArguments());
		});
		ServiceContext.getInstance().setAdministrationService(broken);
		try {
			for (boolean signedIn : new boolean[] { false, true }) {
				if (!signedIn) { Context.logout(); }
				else { Context.setUserContext(new UserContext(new org.openmrs.api.context.UsernamePasswordAuthenticationScheme())); Context.authenticate("admin", "test"); }
				for (String open : new String[] { "GET /health/started", "GET /ws/liberiaemr/health", "GET /spa/home", "GET /spa/main.js" }) {
					MockHttpServletResponse answer = new MockHttpServletResponse();
					send(request(open.split(" ")[0], open.split(" ")[1]), answer, (req, res) -> ((HttpServletResponse) res).setStatus(299));
					assertEquals(signedIn + " " + open, 299, answer.getStatus());
				}
			}
			assertEquals(503, withPassword(user, "/ws/rest/v1/patient").getStatus());
		}
		finally { ServiceContext.getInstance().setAdministrationService(before); }
		assertEquals(299, withPassword(user, "/ws/rest/v1/patient").getStatus());
	}

	// --- helpers -----------------------------------------------------------------------------------------------------------

	/** Which setting up of this user is stored. */
	private static String phone(User user) {
		List<?> salt = rows("SELECT salt FROM liberiaemr_second_step WHERE user_id = " + user.getUserId());
		return salt.isEmpty() ? null : (String) salt.get(0);
	}

	private String code(long away) { return TestPhone.code(TestPhone.SECRET, now + away); }

	private String wrong() {
		for (int i = 0;; i++) {
			String wrong = String.format("%06d", i);
			if (!phone.matches(TestPhone.SECRET, wrong, SecondStep.RECOGNISED)) { return wrong; }
		}
	}

	private User enrolled() {
		User user = user("Edits nobody");
		enrolled(user);
		return user;
	}

	/** With a code of ten minutes ago, so that the one of now is not used yet. */
	private List<String> enrolled(User user) {
		long before = now;
		try {
			if (!SecondStep.enrolled(user)) { now -= 10 * MINUTE; }
			return SecondStep.enrol(user, TestPhone.SECRET, code(0), phone(user));
		}
		finally { now = before; }
	}

	private static String outcome(Map<String, Object> session) {
		assertNotNull("stopped at the second step: " + session, session.get("secondStep"));
		return (String) ((Map<?, ?>) session.get("secondStep")).get("outcome");
	}

	/** As the login app does it. What the session resource answers, past the real controller. */
	@SuppressWarnings("unchecked")
	private static Map<String, Object> signIn(User user, String password, String code) throws Exception {
		Context.logout();
		Context.setUserContext(new UserContext(new SecondStepScheme()));
		MockHttpServletRequest request = basic(request("GET", "/ws/rest/v1/session"), user, password);
		if (code != null) { request.addHeader("X-Totp-Code", code); }
		Map<String, Object> body = new LinkedHashMap<>();
		MockHttpServletResponse response = new MockHttpServletResponse();
		send(request, response, (req, res) -> new SecondStepSessionAdvice().beforeBodyWrite(body, null, null, null, null, null));
		assertEquals(200, response.getStatus());
		return body;
	}

	/** What the session tells a user who has just signed in to this browser session. */
	private static Map<?, ?> told(User user, MockHttpSession session) throws Exception {
		Context.logout();
		MockHttpServletRequest request = basic(request("GET", "/ws/rest/v1/session"), user, PASSWORD);
		request.setSession(session);
		Map<String, Object> body = new LinkedHashMap<>(Collections.singletonMap("user", new HashMap<>()));
		send(request, new MockHttpServletResponse(),
		    (req, res) -> new SecondStepSessionAdvice().beforeBodyWrite(body, null, null, null, new ServletServerHttpRequest(request), null));
		return body.containsKey("secondStep") ? (Map<?, ?>) body.get("secondStep") : Collections.emptyMap();
	}

	/** In this browser session, as the user who is signed in. 299 when the request was served. */
	private static MockHttpServletResponse send(String what, MockHttpSession session) throws Exception {
		MockHttpServletRequest request = request(what.split(" ")[0], what.split(" ")[1]);
		request.setSession(session);
		MockHttpServletResponse response = new MockHttpServletResponse();
		send(request, response, (req, res) -> ((HttpServletResponse) res).setStatus(299));
		return response;
	}

	/** Signs in with the request itself, as a program does. */
	private static MockHttpServletResponse withPassword(User user, String path) throws Exception {
		Context.logout();
		MockHttpServletResponse response = new MockHttpServletResponse();
		send(basic(request("GET", path), user, PASSWORD), response, (req, res) -> ((HttpServletResponse) res).setStatus(299));
		return response;
	}

	static MockHttpServletRequest basic(MockHttpServletRequest request, User user, String password) {
		request.addHeader("Authorization", "Basic "
		        + Base64.getEncoder().encodeToString((user.getUsername() + ":" + password).getBytes(StandardCharsets.UTF_8)));
		return request;
	}

	static MockHttpServletRequest request(String method, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + path);
		request.setContextPath("/openmrs");
		request.setServletPath(path);
		return request;
	}

	static void send(MockHttpServletRequest request, MockHttpServletResponse response, FilterChain handled, Filter... inside) throws Exception {
		List<Filter> filters = new ArrayList<>(Arrays.asList(new NoStoreFilter(), new PasswordChangeFilter(), new SecondStepFilter()));
		filters.addAll(Arrays.asList(inside));
		filters.add(new AuthorizationFilter());
		FilterChain chain = handled;
		for (int i = filters.size() - 1; i >= 0; i--) {
			Filter filter = filters.get(i);
			filter.init(new MockFilterConfig());
			FilterChain next = chain;
			chain = (req, res) -> filter.doFilter(req, res, next);
		}
		chain.doFilter(request, response);
	}

	private static Map<String, String> sent(String... pairs) {
		return pairs.length == 0 ? new HashMap<>() : new HashMap<>(Collections.singletonMap(pairs[0], pairs[1]));
	}

	static void set(String property, String value) {
		UserContext before = Context.getUserContext();
		Context.setUserContext(new UserContext(new org.openmrs.api.context.UsernamePasswordAuthenticationScheme()));
		try {
			Context.authenticate("admin", "test");
			Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
			Context.flushSession();
		}
		finally { Context.setUserContext(before); }
	}

	static User user(String roleName, String... privileges) {
		UserContext before = Context.getUserContext();
		Context.setUserContext(new UserContext(new org.openmrs.api.context.UsernamePasswordAuthenticationScheme()));
		try {
			Context.authenticate("admin", "test");
			Role role = new Role(roleName + " " + System.nanoTime(), roleName);
			for (String name : privileges) {
				Privilege privilege = Context.getUserService().getPrivilege(name);
				role.addPrivilege(privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name)));
			}
			User user = new User(new Person());
			user.getPerson().addName(new PersonName("Made", null, "Up"));
			user.getPerson().setGender("F");
			user.setUsername("step-" + System.nanoTime());
			user.addRole(Context.getUserService().saveRole(role));
			Context.getUserService().createUser(user, PASSWORD);
			Context.flushSession();
			return user;
		}
		finally { Context.setUserContext(before); }
	}

	@SuppressWarnings("unchecked")
	private static <T> List<T> rows(String sql) { return Context.getRegisteredComponents(DbSessionFactory.class).get(0).getCurrentSession().createSQLQuery(sql).list(); }

	static void sql(String sql) { Context.getRegisteredComponents(DbSessionFactory.class).get(0).getCurrentSession().createSQLQuery(sql).executeUpdate(); }
}
