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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.servlet.Filter;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.User;
import org.openmrs.api.context.AuthenticationScheme;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.web.session.SecondStepSessionAdvice;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.OpenmrsClassLoader;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * The second step with the OpenMRS authentication module itself: its filter, its scheme and its codes (LE-712). Skipped
 * where the module is not on the class path, as in this build. SecondStep.cy.ts does the same on a running server.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class SecondStepModuleTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Made-up-password1";
	private Filter filter;

	@Before public void module() throws Exception {
		try {
			filter = (Filter) OpenmrsClassLoader.getInstance().loadClass("org.openmrs.module.authentication.web.AuthenticationFilter")
			        .getDeclaredConstructor().newInstance();
		}
		catch (ClassNotFoundException | NoClassDefFoundError absent) { assumeTrue("the authentication module is not here", false); }
		SecondStepTest.tables();
		SecondStep.environment = name -> name.equals(SecondStep.ENV_KEY)
		        ? Base64.getEncoder().encodeToString("made-up-key-of-32-bytes-for-test".getBytes(StandardCharsets.UTF_8)) : null;
	}

	@After public void restore() {
		SecondStep.environment = System::getenv;
		SecondStep.end();
		if (filter != null) { new SecondStepCodes().use(false); }
		Context.setUserContext(new UserContext(Context.getAuthenticationScheme()));
	}

	@Test public void nothingChangesForWhoHasNotSetItUp() throws Exception {
		User user = SecondStepTest.user("Edits nobody");
		for (String value : new String[] { "false", "true", "false" }) {
			SecondStepTest.set(SecondStep.GP_ENABLED, value);
			for (String open : new String[] { "GET /", "GET /index.htm", "GET /login.htm", "POST /loginServlet", "POST /ms/legacyui/loginServlet",
			        "GET /admin/index.htm", "GET /health/started", "GET /ws/liberiaemr/health", "POST /ws/liberiaemr/passwordReset/request",
			        "POST /ws/liberiaemr/passwordReset/confirm", "GET /ws/fhir2/R4/metadata", "GET /ws/fhir2/R4/Patient", "GET /ws/rest/v1/session",
			        "GET /ws/rest/v1/location", "DELETE /ws/rest/v1/session" }) {
				visitor();
				MockHttpServletResponse answer = new MockHttpServletResponse();
				boolean[] served = new boolean[1];
				String[] parts = open.split(" ");
				SecondStepTest.send(SecondStepTest.request(parts[0], parts[1]), answer, (req, res) -> served[0] = true, filter);
				assertTrue(value + " " + open, served[0]);
				assertNull(answer.getRedirectedUrl());
				assertNull(answer.getHeader("Location"));
			}
			for (String address : new String[] { "/ws/rest/v1/session", "/ws/rest/v1/patient", "/ws/fhir2/R4/Patient" }) {
				visitor();
				SecondStepTest.send(SecondStepTest.basic(SecondStepTest.request("GET", address), user, PASSWORD), new MockHttpServletResponse(),
				    (req, res) -> assertEquals(user, Context.getAuthenticatedUser()), filter);
			}
			visitor();
			SecondStepTest.send(SecondStepTest.request("POST", "/loginServlet"), new MockHttpServletResponse(),
			    (req, res) -> Context.authenticate(user.getUsername(), PASSWORD), filter);
			assertEquals("as the legacy page signs in", user, Context.getAuthenticatedUser());
		}
	}

	@Test public void aPhoneIsSetUpAndAskedFor() throws Exception {
		User user = SecondStepTest.user("Edits nobody");
		SecondStepTest.set(SecondStep.GP_ENABLED, "true");
		visitor();
		signIn(user, null);
		assertTrue(SecondStep.available());
		SecondStep.Offer offer = SecondStep.offer(user);
		assertEquals(32, offer.secret.length());
		assertTrue(offer.qrCode.startsWith("data:image/png;base64,"));
		assertNull(SecondStep.enrol(user, offer.secret, "000000".equals(code(offer, 0)) ? "000001" : "000000", null));
		assertEquals(SecondStep.RECOVERY_CODES, SecondStep.enrol(user, offer.secret, code(offer, -1), null).size());

		assertEquals("required", signIn(user, null));
		assertFalse(Context.isAuthenticated());
		try {
			Context.authenticate(user.getUsername(), PASSWORD);
			throw new AssertionError("signed in with the password alone");
		}
		catch (ContextAuthenticationException expected) { }
		assertEquals("used", signIn(user, code(offer, -1)));
		assertEquals("late", signIn(user, code(offer, -10)));
		assertNull(signIn(user, code(offer, 0)));
		assertEquals(user, Context.getAuthenticatedUser());
		SecondStepTest.set(SecondStep.GP_ENABLED, "false");
		assertNull(signIn(user, null));
		assertEquals(user, Context.getAuthenticatedUser());
	}

	private static String code(SecondStep.Offer offer, int halfMinutes) {
		return TestPhone.code(offer.secret, System.currentTimeMillis() + halfMinutes * 30_000L);
	}

	/** The scheme that OpenMRS asks on the server. */
	private static void visitor() throws Exception {
		Context.setUserContext(new UserContext((AuthenticationScheme) OpenmrsClassLoader.getInstance()
		        .loadClass("org.openmrs.module.authentication.DelegatingAuthenticationScheme").getDeclaredConstructor().newInstance()));
	}

	private String signIn(User user, String code) throws Exception {
		visitor();
		MockHttpServletRequest request = SecondStepTest.basic(SecondStepTest.request("GET", "/ws/rest/v1/session"), user, PASSWORD);
		if (code != null) { request.addHeader("X-Totp-Code", code); }
		Map<String, Object> body = new LinkedHashMap<>();
		SecondStepTest.send(request, new MockHttpServletResponse(),
		    (req, res) -> new SecondStepSessionAdvice().beforeBodyWrite(body, null, null, null, null, null), filter);
		Map<?, ?> told = (Map<?, ?>) body.get("secondStep");
		return told == null ? null : (String) told.get("outcome");
	}
}
