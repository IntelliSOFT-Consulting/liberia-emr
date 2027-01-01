/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.InvalidCharactersPasswordException;
import org.openmrs.api.UserService;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.PasswordCharacters;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** Which passwords can be set, and that each of them signs in through the filter of the REST module. Made-up accounts. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class PasswordCharactersTest extends BaseModuleContextSensitiveTest {
	private static final String FIRST = "First-made-up-password1";
	private static final String[] WITH_COLON = { ":Made-up-password1", "Made-up:password1", "Made-up-password1:", "Made::up-password1" };
	/** Accented letters, quotes of a phone keyboard, an emoji, other alphabets, spaces at the ends, all other signs of a keyboard. */
	private static final String[] ACCEPTED = { "Made-up-passw\u00e9rd1", "Made-up-passwe\u0301rd1", "Made-up-passw\u00f1rd1",
	        "\u201cMade-up-password1\u201d", "Made-up-password1\ud83d\ude00", "Made-up-pass\u0142ord1", "Made-up-password1\u6c34",
	        "Made-up\uff1apassword1", "Made-up\u00a0password1", " Made-up-password1 ", "Aa1!\"#$%&'()*+,-./;<=>?@[\\]^_`{|}~" };

	@Before public void install() { ModuleAccessInstaller.install(); }

	@Test public void everyOtherCharacterCanBeSetAndSignsIn() throws Exception {
		for (String password : ACCEPTED) {
			User created = user(password);
			assertTrue(password, signsIn(created.getUsername(), password));
			assertFalse(password, signsIn(created.getUsername(), password + "x"));

			User changed = user(FIRST);
			users().changePassword(changed, password);
			Context.flushSession();
			assertTrue(password, signsIn(changed.getUsername(), password));
		}
	}

	/** Fails once the REST module reads such a password whole. The rule is then no longer needed for it. */
	@Test public void aStoredPasswordWithAColonDoesNotSignInThere() throws Exception {
		for (String password : WITH_COLON) {
			User user = user(FIRST);
			storeAsBefore(user, password);
			assertFalse(password, signsIn(user.getUsername(), password));
			Context.authenticate(user.getUsername(), password);
			assertEquals("it stays as it is", user, Context.getAuthenticatedUser());
		}
	}

	@Test public void aColonIsRefusedWhereverAPasswordIsSet() throws Exception {
		assertSame("the REST module is given this service", users(), Context.getRegisteredComponent("userService", UserService.class));
		for (String password : WITH_COLON) {
			User user = user(FIRST);
			refused("an administrator", () -> users().changePassword(user, password));
			refused("an administrator, legacy page", () -> users().changePassword(user, null, password));
			refused("the user, legacy page", () -> users().changePassword(user, FIRST, password));
			refused("a new user", () -> users().createUser(person(), password));
			refused("the link of the REST module", () -> users().changePasswordUsingActivationKey("made-up", password));
			Context.logout();
			Context.authenticate(user.getUsername(), FIRST);
			Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
			try {
				refused("the user", () -> users().changePassword(FIRST, password));
				refused("the secret answer", () -> users().changePasswordUsingSecretAnswer("made-up", password));
			}
			finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
			assertTrue("the old one still signs in", signsIn(user.getUsername(), FIRST));
		}
	}

	/** An account with such a password can still be saved, and can be given another one. */
	@Test public void theRuleLooksOnlyAtTheNewPassword() throws Exception {
		User user = user(FIRST);
		storeAsBefore(user, WITH_COLON[1]);
		users().saveUser(user);
		Context.authenticate(user.getUsername(), WITH_COLON[1]);
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try { users().changePassword(WITH_COLON[1], FIRST); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
		Context.flushSession();
		assertTrue(signsIn(user.getUsername(), FIRST));
	}

	@Test public void theOtherRulesStay() {
		User user = user(FIRST);
		for (String weak : new String[] { "\u00e9\u00e91Aa", "made-up-passw\u00e9rd1", "Made-up-passw\u00e9rd", user.getUsername() }) {
			try {
				users().changePassword(user, weak);
				fail(weak);
			}
			catch (APIException expected) { assertFalse(PasswordCharacters.REFUSED.equals(expected.getMessage())); }
		}
	}

	/** User names are plain letters, digits and a few signs, so none can hold the colon. */
	@Test public void aUserNameHasNoSuchCharacters() {
		Context.authenticate("admin", "test");
		for (String name : new String[] { "na:me", ":name", "name:", "n\u00e9mo", "na me" }) {
			User user = person();
			user.setUsername(name);
			try {
				users().createUser(user, FIRST);
				fail(name);
			}
			catch (APIException expected) { Context.clearSession(); }
		}
	}

	// --- helpers --------------------------------------------------------------------------------------

	private static UserService users() { return Context.getUserService(); }

	private static void refused(String who, Runnable set) {
		try {
			set.run();
			fail(who);
		}
		catch (InvalidCharactersPasswordException e) { assertEquals(who, PasswordCharacters.REFUSED, e.getMessage()); }
	}

	private static User person() {
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Made", null, "Up"));
		user.getPerson().setGender("F");
		user.setUsername("characters-" + System.nanoTime());
		return user;
	}

	private static User user(String password) {
		Context.authenticate("admin", "test");
		User user = users().createUser(person(), password);
		Context.flushSession();
		return user;
	}

	/** As it was stored before this rule. */
	private static void storeAsBefore(User user, String password) {
		String salt = "made-up-salt";
		users().changeHashedPassword(user, org.openmrs.util.Security.encodeString(password + salt), salt);
		Context.flushSession();
	}

	private static boolean signsIn(String name, String password) throws Exception {
		Context.logout();
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws/rest/v1/session");
		request.addHeader("Authorization",
		    "Basic " + Base64.getEncoder().encodeToString((name + ":" + password).getBytes(StandardCharsets.UTF_8)));
		new AuthorizationFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> { });
		boolean signedIn = Context.isAuthenticated();
		Context.logout();
		return signedIn;
	}
}
