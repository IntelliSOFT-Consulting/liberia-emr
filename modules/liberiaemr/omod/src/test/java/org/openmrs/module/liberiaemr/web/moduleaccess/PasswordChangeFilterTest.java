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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Collections;
import javax.servlet.FilterChain;
import javax.servlet.ServletException;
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
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.PasswordChange;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.OpenmrsConstants;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.context.ApplicationContext;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletConfig;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.View;
import org.springframework.web.servlet.handler.SimpleMappingExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.view.BeanNameViewResolver;

/** The filter with the services of OpenMRS and the sign-in filter of the REST module, for made-up accounts. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class PasswordChangeFilterTest extends BaseModuleContextSensitiveTest {
	private static final String MARK = OpenmrsConstants.USER_PROPERTY_CHANGE_PASSWORD;
	private static final String FIRST = "First-made-up-password1";
	private static final String SECOND = "Second-made-up-password2";
	private static final String[] RECORDS = { "GET /ws/rest/v1/patient/x", "POST /ws/rest/v1/encounter", "GET /ws/fhir2/R4/Patient",
	        "GET /ms/fhir2Servlet/Patient", "POST /ws/rest/v1/user/x", "POST /ws/rest/v1/password/x", "POST /ws/rest/v1/session",
	        "GET /ws/rest/v1/session/x", "GET /ws/rest/v1/password", "GET /ws/module/x.form", "GET /ws/rest/v1/liberiaemr/syncstatus",
	        "GET /ws/fhir2/R4/Location" };
	private int served;

	@Before public void account() {
		ModuleAccessInstaller.install();
		enforce("true");
	}

	// --- what is served ---------------------------------------------------------------------------

	@Test public void aMarkedUserIsServedOnlyWhatTheChangeNeeds() throws Exception {
		signIn(user(true), FIRST);
		for (String record : RECORDS) {
			MockHttpServletResponse answer = send(request(record));
			assertEquals(record, 403, answer.getStatus());
			assertEquals(record, "application/json;charset=UTF-8", answer.getContentType());
			JsonNode body = new ObjectMapper().readTree(answer.getContentAsString());
			boolean fhir = record.contains("fhir2");
			assertEquals(record, PasswordChangeFilter.CODE,
			    (fhir ? body.at("/issue/0/details/coding/0/code") : body.at("/error/code")).asText());
		}
		assertEquals(0, served);
		for (String needed : PasswordChangeFilter.SERVED) { assertEquals(needed, 200, send(request(needed)).getStatus()); }
		assertEquals(200, send(request("GET /ws/fhir2/R4/metadata")).getStatus());
		assertEquals("not a web service", 200, send(request("GET /index.htm")).getStatus());
	}

	/** The container and the REST module can read a path differently. */
	@Test public void aPathWrittenAnotherWayIsNotServed() throws Exception {
		signIn(user(true), FIRST);
		for (String written : new String[] { "/openmrs/ws/rest/v1/session/..;/patient", "/openmrs/ws/rest/v1/session;x=1", "/openmrs//ws/rest/v1/session",
		        "/openmrs/ws/rest/v1/%73ession" }) {
			MockHttpServletRequest request = request("GET /ws/rest/v1/session");
			request.setRequestURI(written);
			assertEquals(written, 403, send(request).getStatus());
		}
		MockHttpServletRequest dispatched = request("GET /ws/rest/v1/patient");
		dispatched.setRequestURI("/openmrs/ws/rest/v1/session");
		assertEquals(403, send(dispatched).getStatus());
		dispatched = request("GET /index.htm");
		dispatched.setRequestURI("/openmrs/ws/rest/v1/patient");
		assertEquals(403, send(dispatched).getStatus());
	}

	@Test public void otherUsersAndVisitorsAreServed() throws Exception {
		signIn(user(false), FIRST);
		for (String record : RECORDS) { assertEquals(record, 200, send(request(record)).getStatus()); }
		Context.logout();
		for (String record : RECORDS) { assertEquals(record, 200, send(request(record)).getStatus()); }
	}

	@Test public void nothingIsRefusedWhileTheSettingIsOff() throws Exception {
		User user = user(true);
		for (String off : new String[] { "false", "", " " }) {
			enforce(off);
			signIn(user, FIRST);
			assertEquals(200, send(request(RECORDS[0])).getStatus());
			Context.logout();
			assertEquals(200, send(basic(request(RECORDS[0]), user, FIRST)).getStatus());
		}
		enforce(" true ");
		signIn(user, FIRST);
		assertEquals(403, send(request(RECORDS[0])).getStatus());
	}

	// --- a user name and password with the request -------------------------------------------------

	@Test public void aRequestWithItsOwnSignInIsRefusedBeforeItIsHandled() throws Exception {
		User user = user(true);
		for (String record : RECORDS) {
			if (!record.contains("/ws/rest/") || record.contains("/session")) { continue; }
			Context.logout();
			MockHttpServletResponse answer = send(basic(request(record), user, FIRST));
			assertEquals(record, 403, answer.getStatus());
			assertTrue(record, answer.getContentAsString().contains(PasswordChangeFilter.CODE));
			assertFalse("the session is not left signed in", Context.isAuthenticated());
			assertFalse("the context of the request is gone", Context.getUserContext() instanceof RequestUserContext);
		}
		assertEquals(0, served);
	}

	@Test public void otherSignInsWithTheRequestGoOn() throws Exception {
		User other = user(false);
		User marked = user(true);
		Context.logout();
		assertEquals(200, send(basic(request(RECORDS[0]), other, FIRST)).getStatus());
		assertEquals(other, Context.getAuthenticatedUser());
		Context.logout();
		// A wrong password is answered inside, as before.
		assertEquals(200, send(basic(request(RECORDS[0]), marked, "wrong")).getStatus());
		assertFalse(Context.isAuthenticated());
	}

	@Test public void theChangeItselfCanBringItsOwnSignIn() throws Exception {
		User user = user(true);
		Context.logout();
		assertEquals(200, send(basic(request("POST /ws/rest/v1/password"), user, FIRST)).getStatus());
		assertEquals(user, Context.getAuthenticatedUser());
	}

	// --- the end of the mark -------------------------------------------------------------------------

	@Test public void changingThePasswordEndsIt() throws Exception {
		User user = user(true);
		signIn(user, FIRST);
		assertEquals(200, send(request("POST /ws/rest/v1/password"), change(FIRST, SECOND)).getStatus());
		assertFalse(PasswordChange.stored(user));
		assertEquals("the same session", 200, send(request("GET /ws/rest/v1/session")).getStatus());
		assertFalse("the session no longer says it", PasswordChange.asked(Context.getAuthenticatedUser()));
		assertEquals(200, send(request(RECORDS[0])).getStatus());
		signIn(user, SECOND);
		assertEquals(200, send(request(RECORDS[0])).getStatus());
	}

	/** Two windows: the session of the other one still holds the user as it was at the sign-in. */
	@Test public void anotherSessionOfTheUserIsServedToo() throws Exception {
		User user = user(true);
		signIn(user, FIRST);
		assertEquals(403, send(request(RECORDS[0])).getStatus());
		User signedIn = Context.getAuthenticatedUser();
		Context.evictFromSession(signedIn);
		marked(stored(user), false);
		assertTrue(PasswordChange.asked(signedIn));
		assertEquals(200, send(request(RECORDS[0])).getStatus());
		assertFalse(PasswordChange.asked(signedIn));
	}

	@Test public void anotherPasswordIsNeeded() throws Exception {
		User user = user(true);
		signIn(user, FIRST);
		for (String[] tried : new String[][] { { FIRST, FIRST }, { "wrong", SECOND }, { FIRST, "short" }, { FIRST, "" } }) {
			try {
				change(tried[0], tried[1]).doFilter(null, null);
				fail(tried[1]);
			}
			catch (APIException expected) { }
			assertTrue(PasswordChange.stored(user));
		}
		assertEquals(403, send(request(RECORDS[0])).getStatus());
	}

	/** As on the server: the controller of REST, and the error page that openmrs-servlet.xml sets for every exception. */
	@Test public void theReasonOfARefusedPasswordIsSent() throws Exception {
		DispatcherServlet servlet = servlet(applicationContext);
		FilterChain controller = (request, response) -> servlet.service(request, response);
		signIn(user(true), FIRST);
		for (String[] tried : new String[][] { { "wrong", SECOND, "password" }, { FIRST, "Made-up:password1", "must not contain a colon" } }) {
			MockHttpServletResponse answer = send(passwords(tried[0], tried[1]), controller);
			assertEquals(400, answer.getStatus());
			assertEquals("application/json;charset=UTF-8", answer.getContentType());
			JsonNode error = new ObjectMapper().readTree(answer.getContentAsString()).get("error");
			assertEquals("liberiaemr.passwordRefused", error.get("code").asText());
			assertTrue(error.toString(), error.get("message").asText().contains(tried[2]));
		}
		MockHttpServletResponse changed = send(passwords(FIRST, SECOND), controller);
		assertEquals(200, changed.getStatus());
		assertEquals("", changed.getContentAsString());
		MockHttpServletRequest unreadable = passwords(SECOND, FIRST);
		unreadable.setContent("x".getBytes(StandardCharsets.UTF_8));
		assertEquals("another error stays with REST", 400, send(unreadable, controller).getStatus());
	}

	private static MockHttpServletRequest passwords(String from, String to) {
		MockHttpServletRequest request = request("POST /ws/rest/v1/password");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/password");
		request.setContentType("application/json");
		request.setContent(("{\"oldPassword\":\"" + from + "\",\"newPassword\":\"" + to + "\"}").getBytes(StandardCharsets.UTF_8));
		return request;
	}

	/** The controllers of REST as the server runs them. */
	public static DispatcherServlet servlet(ApplicationContext applicationContext) throws ServletException {
		GenericWebApplicationContext web = new GenericWebApplicationContext(new MockServletContext());
		web.setParent(applicationContext);
		web.registerBean(RequestMappingHandlerMapping.class, () -> {
			RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
			mapping.setDetectHandlerMethodsInAncestorContexts(true);
			return mapping;
		});
		web.registerBean(RequestMappingHandlerAdapter.class, () -> {
			RequestMappingHandlerAdapter adapter = new RequestMappingHandlerAdapter();
			adapter.setMessageConverters(Collections.singletonList(new MappingJackson2HttpMessageConverter()));
			return adapter;
		});
		web.registerBean(ExceptionHandlerExceptionResolver.class);
		web.registerBean(SimpleMappingExceptionResolver.class, () -> {
			SimpleMappingExceptionResolver resolver = new SimpleMappingExceptionResolver();
			resolver.setDefaultErrorView("uncaughtException");
			return resolver;
		});
		web.registerBean("uncaughtException", View.class, () -> (model, request, response) -> response.getWriter().write("<html>an error page"));
		web.registerBean(BeanNameViewResolver.class);
		web.refresh();
		DispatcherServlet servlet = new DispatcherServlet(web);
		servlet.init(new MockServletConfig(web.getServletContext(), "openmrs"));
		return servlet;
	}

	/** The password that an administrator sets for somebody else is not one that the user chose. */
	@Test public void aPasswordSetByAnAdministratorDoesNotEndIt() {
		User user = user(true);
		Context.authenticate("admin", "test");
		users().changePassword(stored(user), SECOND);
		Context.flushSession();
		assertTrue(PasswordChange.stored(user));
	}

	/** An open page sends the user properties that it read earlier. */
	@Test public void savingOnesOwnAccountKeepsTheMarkAsItIs() {
		User admin = marked(stored(Context.getAuthenticatedUser()), true);
		users().removeUserProperty(admin, MARK);
		Context.flushSession();
		assertTrue(PasswordChange.stored(admin));
		admin.setUserProperties(new java.util.HashMap<>(Collections.singletonMap("defaultLocation", "x")));
		users().saveUser(admin);
		Context.flushSession();
		assertTrue(PasswordChange.stored(admin));
		assertEquals("x", stored(admin).getUserProperty("defaultLocation"));

		marked(admin, false);
		users().setUserProperty(admin, MARK, "true");
		Context.flushSession();
		assertFalse(PasswordChange.stored(admin));
	}

	@Test public void anAdministratorSetsAndEndsItForOthers() {
		User user = user(false);
		Context.authenticate("admin", "test");
		users().setUserProperty(stored(user), MARK, "true");
		Context.flushSession();
		assertTrue(PasswordChange.stored(user));
		users().removeUserProperty(stored(user), MARK);
		Context.flushSession();
		assertFalse(PasswordChange.stored(user));
	}

	/** Work that is under way goes on, also after OpenMRS has read the user again. Then the next sign-in asks. */
	@Test public void aMarkSetDuringASessionWaitsForTheNextSignIn() throws Exception {
		User user = user(false);
		signIn(user, FIRST);
		MockHttpSession session = new MockHttpSession();
		assertEquals(200, send(in(session, RECORDS[0])).getStatus());
		markInTheMeantime(user);
		assertEquals(200, send(in(session, RECORDS[0])).getStatus());

		// As REST does after somebody saves their own account, with the privileges for it.
		Context.addProxyPrivilege(PrivilegeConstants.GET_USERS);
		try { Context.refreshAuthenticatedUser(); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_USERS); }
		assertTrue(PasswordChange.asked(Context.getAuthenticatedUser()));
		assertEquals(200, send(in(session, RECORDS[0])).getStatus());
		assertTrue(PasswordChangeFilter.notYet(in(session, RECORDS[0]), Context.getAuthenticatedUser()));
		assertTrue("the mark itself stays", PasswordChange.stored(user));

		signIn(user, FIRST);
		assertEquals("a new session", 403, send(in(new MockHttpSession(), RECORDS[0])).getStatus());
	}

	/** The server can keep the session of the browser from one sign-in to the next. */
	@Test public void theNextSignInInTheSameSessionIsAskedToo() throws Exception {
		User user = user(false);
		signIn(user, FIRST);
		MockHttpSession session = new MockHttpSession();
		assertEquals(200, send(in(session, RECORDS[0])).getStatus());
		markInTheMeantime(user);

		Context.logout();
		assertEquals("signs in with the request", 403, send(basic(in(session, RECORDS[0]), user, FIRST)).getStatus());
		assertEquals(200, send(in(session, "GET /index.htm")).getStatus());
		signIn(user, FIRST);
		assertEquals(403, send(in(session, RECORDS[0])).getStatus());
	}

	@Test public void anotherUserOfTheSameSessionIsAsked() throws Exception {
		User marked = user(true);
		signIn(user(false), FIRST);
		MockHttpSession session = new MockHttpSession();
		assertEquals(200, send(in(session, RECORDS[0])).getStatus());
		signIn(marked, FIRST);
		assertEquals(403, send(in(session, RECORDS[0])).getStatus());
	}

	/** Somebody who signed in with the mark never becomes one who signed in without it. */
	@Test public void aMarkedSignInStaysOne() throws Exception {
		signIn(user(true), FIRST);
		MockHttpSession session = new MockHttpSession();
		for (String request : new String[] { "GET /ws/rest/v1/session", "GET /index.htm", RECORDS[0], "GET /ws/rest/v1/session" }) {
			send(in(session, request));
			assertNull(request, session.getAttribute(PasswordChangeFilter.UNMARKED));
		}
		assertEquals(403, send(in(session, RECORDS[0])).getStatus());
	}

	// --- helpers --------------------------------------------------------------------------------------

	private static UserService users() { return Context.getUserService(); }

	private static User stored(User user) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_USERS);
		try { return users().getUser(user.getUserId()); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_USERS); }
	}

	private static FilterChain change(String from, String to) {
		return (request, response) -> {
			Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
			try {
				users().changePassword(from, to);
				Context.flushSession();
			}
			finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
		};
	}

	/** As the database would have it, past the service. */
	private static User marked(User user, boolean marked) {
		if (marked) { user.setUserProperty(MARK, "true"); }
		else { user.removeUserProperty(MARK); }
		Context.flushSession();
		return user;
	}

	private static void enforce(String value) {
		if (!Context.isAuthenticated() || !Context.getAuthenticatedUser().isSuperUser()) { Context.authenticate("admin", "test"); }
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(PasswordChange.GP_ENFORCED, value));
		Context.flushSession();
	}

	private static User user(boolean marked) {
		Context.authenticate("admin", "test");
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Made", null, "Up"));
		user.getPerson().setGender("F");
		user.setUsername("change-" + System.nanoTime());
		Role role = new Role("Made up " + System.nanoTime(), "Holds nothing");
		user.addRole(users().saveRole(role));
		if (marked) { user.setUserProperty(MARK, "true"); }
		users().createUser(user, FIRST);
		Context.flushSession();
		return user;
	}

	private static void signIn(User user, String password) {
		Context.logout();
		Context.authenticate(user.getUsername(), password);
	}

	private static MockHttpServletRequest basic(MockHttpServletRequest request, User user, String password) {
		request.addHeader("Authorization", "Basic "
		        + Base64.getEncoder().encodeToString((user.getUsername() + ":" + password).getBytes(StandardCharsets.UTF_8)));
		return request;
	}

	/** As an administrator does it on another computer: the user object of the session does not see it. */
	private static void markInTheMeantime(User user) {
		Context.evictFromSession(Context.getAuthenticatedUser());
		marked(stored(user), true);
		assertFalse(PasswordChange.asked(Context.getAuthenticatedUser()));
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

	private MockHttpServletResponse send(MockHttpServletRequest request) throws Exception {
		return send(request, (req, res) -> served++);
	}

	/** With the filter that signs a user in, inside ours as on the server. */
	private MockHttpServletResponse send(MockHttpServletRequest request, FilterChain handled) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		new PasswordChangeFilter().doFilter(request, response,
		    (req, res) -> new AuthorizationFilter().doFilter(req, res, handled));
		return response;
	}
}
