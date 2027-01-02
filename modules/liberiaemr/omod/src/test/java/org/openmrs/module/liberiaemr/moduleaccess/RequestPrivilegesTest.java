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
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Mockito.any;
import static org.mockito.Mockito.anyInt;
import static org.mockito.Mockito.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import javax.mail.MessagingException;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.junit.After;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.GlobalProperty;
import org.openmrs.Patient;
import org.openmrs.Privilege;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.AdministrationService;
import org.openmrs.api.ConceptService;
import org.openmrs.api.EncounterService;
import org.openmrs.api.ProviderService;
import org.openmrs.api.UserService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.PasswordResetToken;
import org.openmrs.module.liberiaemr.api.EmailService;
import org.openmrs.module.liberiaemr.api.dao.PasswordResetTokenDao;
import org.openmrs.module.liberiaemr.api.impl.LiberiaEMRServiceImpl;
import org.openmrs.module.liberiaemr.reminders.ReminderAnswerMerge;
import org.openmrs.module.liberiaemr.web.moduleaccess.BillingVisitFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.ClinicalResponseFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.NoStoreFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.OrderCareSettingFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveValueFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.module.liberiaemr.web.session.ClinicalProviderSessionAdvice;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.module.webservices.rest.web.v1_0.controller.openmrs1_9.SessionController1_9;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;

/**
 * Extra privileges last for one request (LE-714). A browser sends several requests of one session at the same time. While
 * the first one holds an extra privilege, a second one, on its own thread, asks for it.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class RequestPrivilegesTest extends BaseModuleContextSensitiveTest {
	private static final String LEGACY = "/admin/encounters/encounter.form";
	private static final String SESSION = "/ws/rest/v1/session";
	/** What the second request held, for each time that it asked. */
	private final List<Set<String>> seen = new ArrayList<>();
	/** What the first request held at those moments. */
	private final List<Set<String>> held = new ArrayList<>();
	private final Map<Advised, Advisor> watchers = new HashMap<>();
	private UserContext session;

	@Before public void install() throws Exception {
		ModuleAccessInstaller.install();
		Context.authenticate("admin", "test");
		ShippedRoles.seedAuthenticated();
	}

	@After public void unwatch() {
		for (Map.Entry<Advised, Advisor> watcher : watchers.entrySet()) { watcher.getKey().removeAdvisor(watcher.getValue()); }
	}

	// --- nothing extra for another request --------------------------------------------------------------------------

	@Test public void askingForAResetLink() throws Exception {
		signIn("Nurse");
		User user = new User(5001);
		user.setEmail("made-up@example.org");
		LiberiaEMRServiceImpl service = resets(user);
		List<Boolean> whileSending = new ArrayList<>();
		EmailService mail = mock(EmailService.class);
		doAnswer(call -> {
			whileSending.add(Context.hasPrivilege(PrivilegeConstants.GET_USERS));
			return null;
		}).when(mail).sendPasswordResetEmail(anyString(), anyString());
		service.setEmailService(mail);

		send("POST", "/ws/liberiaemr/passwordReset/request", (req, res) -> service.requestPasswordReset("made-up@example.org"));
		nothingExtra(PrivilegeConstants.GET_USERS);
		assertEquals("the mail is sent after the privilege has ended", Collections.singletonList(false), whileSending);
	}

	/** The mail still finds its settings, for somebody who may not read them. Nothing listens at this port. */
	@Test public void theMailReadsItsOwnSettings() throws Exception {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.email.host", "127.0.0.1"));
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.email.port", "1"));
		withoutSettings();
		watch(AdministrationService.class, "getGlobalProperty");
		send("POST", "/ws/liberiaemr/passwordReset/request", (req, res) -> {
			try {
				new EmailService().sendPasswordResetEmail("made-up@example.org", "https://localhost/made-up");
				fail("nothing listens there");
			}
			catch (MessagingException expected) { assertTrue(expected.toString(), expected.toString().contains("127.0.0.1")); }
		});
		nothingExtra(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
	}

	@Test public void choosingAPasswordWithTheLink() throws Exception {
		signIn("Nurse");
		User user = new User(5001);
		LiberiaEMRServiceImpl service = resets(user);
		send("POST", "/ws/liberiaemr/passwordReset/confirm", (req, res) -> service.confirmPasswordReset("made-up", "Made-up-password1"));
		nothingExtra(PrivilegeConstants.EDIT_USERS, PrivilegeConstants.EDIT_USER_PASSWORDS);
	}

	@Test public void theFirstSignInOfAProvider() throws Exception {
		Set<String> nurse = new TreeSet<>(ShippedRoles.all().get("Nurse"));
		nurse.add(PrivilegeConstants.ADD_ENCOUNTERS);
		session(nurse);
		watch(ProviderService.class, "saveProvider", "getProvidersByPerson");
		Object[] body = new Object[1];
		send("GET", SESSION, (req, res) -> body[0] = new ClinicalProviderSessionAdvice().beforeBodyWrite(
		    new SessionController1_9().get(), null, null, null, null, null));
		nothingExtra(PrivilegeConstants.GET_PROVIDERS, PrivilegeConstants.MANAGE_PROVIDERS);
		assertNotNull("the provider is made and told", ((Map<?, ?>) body[0]).get("currentProvider"));
	}

	@Test public void aLegacyPageThatReadsEncounters() throws Exception {
		signIn("Nurse", PrivilegeConstants.GET_ENCOUNTERS);
		watch(EncounterService.class, "getEncountersByPatient");
		send("GET", LEGACY, (req, res) -> Context.getEncounterService().getEncountersByPatient(new Patient(7)));
		nothingExtra(PrivilegeConstants.GET_ENCOUNTERS);
	}

	@Test public void theReadsAroundBillingOrdersAndPharmacy() throws Throwable {
		String[][] cases = { { "Finance", BillingMetadataAccess.MANAGE_CASHIER_METADATA }, { "Lab Technician", PrivilegeConstants.GET_PROVIDERS },
		        { "Pharmacist", "Made up " } };
		MethodInterceptor[] reads = { new BillingMetadataAccess(), new OrderProviderAccess(), new ModuleAccessInstaller.PharmacyFhirRead("Made up ") };
		for (int i = 0; i < reads.length; i++) {
			signIn(cases[i][0], cases[i][1]);
			MethodInterceptor read = reads[i];
			MethodInvocation call = mock(MethodInvocation.class);
			when(call.getMethod()).thenReturn(ProviderService.class.getMethod("getProvider", Integer.class));
			when(call.proceed()).thenAnswer(asked -> another());
			send("GET", LEGACY, (req, res) -> {
				try { read.invoke(call); }
				catch (Throwable e) { throw new IllegalStateException(e); }
			});
			nothingExtra(cases[i][1]);
		}
	}

	/** Before the request reaches its resource. */
	@Test public void theSettingOfThePasswordChange() throws Exception {
		withoutSettings();
		User user = Context.getAuthenticatedUser();
		user.setUserProperty("forcePassword", "true");
		Context.flushSession();
		watch(AdministrationService.class, "getGlobalProperty");
		for (String address : new String[] { "/ws/rest/v1/patient/x", "/ws/liberiaemr/x", SESSION }) {
			send("GET", address, (req, res) -> { });
			nothingExtra(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	@Test public void theAnswersOfAMerge() throws Exception {
		withoutSettings();
		watch(ConceptService.class, "getConceptByUuid");
		Method read = ReminderAnswerMerge.class.getDeclaredMethod("id", String.class);
		read.setAccessible(true);
		send("POST", "/admin/patients/mergePatients.form", (req, res) -> {
			try { read.invoke(null, "var.concept.national.not-asked.uuid"); }
			catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
		});
		nothingExtra(PrivilegeConstants.GET_CONCEPTS);
	}

	/** Every address, also one that has nothing to do with this module. */
	@Test public void whateverTheAddress() throws Exception {
		signIn("Nurse");
		for (String address : new String[] { "/", "/index.htm", LEGACY, "/ms/legacyui/loginServlet", "/module/x/y.form", "/dwr/call/x", SESSION,
		        SESSION + "/x", "/ws/rest/v1/password", "/ws/liberiaemr/passwordReset/request", "/ws/rest/v1/patient", "/ws/fhir2/R4/metadata" }) {
			send("GET", address, (req, res) -> {
				Context.addProxyPrivilege("Made up");
				try { another(); }
				finally { Context.removeProxyPrivilege("Made up"); }
			});
			nothingExtra("Made up");
			assertSame("the session's own is back", session, Context.getUserContext());
		}
	}

	// --- nothing is lost -------------------------------------------------------------------------------------------

	@Test public void signingInAndOutChangesTheSession() throws Exception {
		signIn("Nurse");
		String name = Context.getAuthenticatedUser().getUsername();
		User nurse = Context.getAuthenticatedUser();
		for (String address : new String[] { SESSION, "/ms/legacyui/loginServlet" }) {
			session.logout();
			MockHttpSession browser = new MockHttpSession();
			MockHttpServletRequest request = request("GET", address, browser);
			request.addHeader("Authorization", "Basic "
			        + Base64.getEncoder().encodeToString((name + ":" + ShippedRoles.PASSWORD).getBytes(StandardCharsets.UTF_8)));
			send(request, (req, res) -> new AuthorizationFilter().doFilter(req, res, (in, out) -> {
				assertEquals(nurse, Context.getAuthenticatedUser());
				browser.setAttribute("made-up", "kept");
			}));
			assertEquals(address, nurse, session.getAuthenticatedUser());
			assertEquals("kept", browser.getAttribute("made-up"));
		}

		Map<String, String> chosen = new HashMap<>();
		chosen.put("sessionLocation", Context.getLocationService().getLocation(2).getUuid());
		chosen.put("locale", "en_GB");
		MockHttpSession browser = new MockHttpSession();
		send(request("POST", SESSION, browser), (req, res) -> new SessionController1_9().post((MockHttpServletRequest) unwrapped(req), chosen));
		assertEquals(Integer.valueOf(2), session.getLocationId());
		assertEquals(Locale.UK, session.getLocale());
		assertEquals(2, browser.getAttribute("emrContext.sessionLocationId"));
		send("GET", LEGACY, (req, res) -> {
			assertEquals(Integer.valueOf(2), Context.getUserContext().getLocationId());
			assertEquals(Locale.UK, Context.getLocale());
			Context.setLocale(Locale.FRENCH);
		});
		assertEquals(Locale.FRENCH, session.getLocale());

		MockHttpServletRequest out = request("DELETE", SESSION, browser);
		out.setRequestedSessionIdValid(true);
		send(out, (req, res) -> new SessionController1_9().delete((MockHttpServletRequest) unwrapped(req)));
		assertFalse(session.isAuthenticated());
		assertNull(session.getLocationId());
		assertTrue(browser.isInvalid());
		assertSame(session, Context.getUserContext());
	}

	/** OpenMRS 2.8.9 and later ask for the privilege of a setting without the temporary ones. */
	@Test public void aSettingWithItsOwnPrivilege() throws Exception {
		Method protect = method(GlobalProperty.class, "setViewPrivilege", Privilege.class);
		Assume.assumeTrue("this OpenMRS has no privilege for one setting", protect != null);
		GlobalProperty setting = new GlobalProperty("made.up", "yes");
		protect.invoke(setting, Context.getUserService().savePrivilege(new Privilege("See made up", "QA")));
		Context.getAdministrationService().saveGlobalProperty(setting);
		Context.flushSession();
		Set<String> nurse = new TreeSet<>(ShippedRoles.all().get("Nurse"));
		nurse.add(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		session(nurse);
		send("GET", LEGACY, (req, res) -> {
			assertFalse("without the privilege", readsTheSetting());
			Method own = method(UserContext.class, "hasPrivilege", String.class, boolean.class);
			Method any = method(UserContext.class, "hasProxyPrivileges");
			if (any != null) { assertEquals(false, call(any)); }
			Context.addProxyPrivilege("See made up");
			try {
				assertTrue(Context.hasPrivilege("See made up"));
				if (own != null) {
					assertEquals(true, call(own, "See made up", true));
					assertEquals(false, call(own, "See made up", false));
					assertEquals(true, call(own, PrivilegeConstants.GET_GLOBAL_PROPERTIES, false));
				}
				if (any != null) { assertEquals(true, call(any)); }
			}
			finally { Context.removeProxyPrivilege("See made up"); }
		});
		nurse.add("See made up");
		session(nurse);
		send("GET", LEGACY, (req, res) -> assertTrue("with the privilege", readsTheSetting()));
	}

	private static boolean readsTheSetting() {
		try { return "yes".equals(Context.getAdministrationService().getGlobalProperty("made.up")); }
		catch (APIException refused) { return false; }
	}

	private static Method method(Class<?> type, String name, Class<?>... arguments) {
		try { return type.getMethod(name, arguments); }
		catch (NoSuchMethodException older) { return null; }
	}

	private static Object call(Method method, Object... arguments) {
		try { return method.invoke(Context.getUserContext(), arguments); }
		catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
	}

	/** A failure takes nothing with it into the next request of the thread. */
	@Test public void theSessionIsBackAfterAFailure() throws Exception {
		signIn("Nurse");
		try {
			send("GET", LEGACY, (req, res) -> {
				Context.addProxyPrivilege("Made up");
				throw new IllegalStateException("made up");
			});
		}
		catch (IllegalStateException expected) { }
		assertSame(session, Context.getUserContext());
		assertFalse(Context.hasPrivilege("Made up"));
	}

	// --- helpers ---------------------------------------------------------------------------------------------------

	/** The role as it is shipped, less what this test is about. */
	private void signIn(String role, String... without) throws Exception {
		Set<String> privileges = new TreeSet<>(ShippedRoles.all().get(role));
		privileges.removeAll(Arrays.asList(without));
		session(privileges, role);
	}

	private void session(Set<String> privileges) throws Exception { session(privileges, "Nurse"); }

	private void session(Set<String> privileges, String role) throws Exception {
		Context.authenticate("admin", "test");
		ShippedRoles.signIn(role, privileges);
		session = Context.getUserContext();
		// Loads the roles that every user has, which the second thread has no database for.
		session.hasPrivilege("Nothing");
	}

	/** A role without the privileges that every signed-in user usually has. */
	private void withoutSettings() throws Exception {
		org.openmrs.Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.setPrivileges(new HashSet<>());
		Context.getUserService().saveRole(authenticated);
		Context.flushSession();
		signIn("Nurse", PrivilegeConstants.GET_GLOBAL_PROPERTIES, PrivilegeConstants.GET_CONCEPTS);
	}

	/** Settings, users and tokens that are made up. Each call is a moment at which the other request asks. */
	private LiberiaEMRServiceImpl resets(User user) {
		AdministrationService settings = mock(AdministrationService.class);
		when(settings.getGlobalProperty(anyString(), anyString())).thenAnswer(call -> {
			another();
			return call.getArgument(1);
		});
		UserService users = mock(UserService.class);
		when(users.getUserByUsernameOrEmail(anyString())).thenReturn(user);
		doAnswer(call -> another()).when(users).changePassword(any(User.class), anyString());
		PasswordResetTokenDao tokens = mock(PasswordResetTokenDao.class);
		when(tokens.getPasswordResetToken(anyString())).thenReturn(
		    new PasswordResetToken(user, "made-up", new Date(), new Date(System.currentTimeMillis() + 60000)));
		when(tokens.isCurrentPassword(anyInt(), anyString())).thenReturn(false);
		LiberiaEMRServiceImpl service = new LiberiaEMRServiceImpl();
		service.setAdminService(settings);
		service.setUserService(users);
		service.setTokenDao(tokens);
		return service;
	}

	/** At each call of these methods, after the privileges for it were added, the other request asks. */
	private void watch(Class<?> service, String... methods) {
		Advised proxy = (Advised) Context.getService(service);
		Advisor watcher = new StaticMethodMatcherPointcutAdvisor((MethodInterceptor) invocation -> {
			another();
			return invocation.proceed();
		}) {
			@Override
			public boolean matches(Method method, Class<?> target) { return Arrays.asList(methods).contains(method.getName()); }
		};
		proxy.addAdvisor(watcher);
		watchers.put(proxy, watcher);
	}

	private static final String[] ASKED = { PrivilegeConstants.GET_USERS, PrivilegeConstants.EDIT_USERS, PrivilegeConstants.EDIT_USER_PASSWORDS,
	        PrivilegeConstants.GET_GLOBAL_PROPERTIES, PrivilegeConstants.GET_PROVIDERS, PrivilegeConstants.MANAGE_PROVIDERS,
	        PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_CONCEPTS, BillingMetadataAccess.MANAGE_CASHIER_METADATA, "Made up ", "Made up" };

	/** The second request of the session, from its first filter on. */
	private Object another() {
		if (session == null) { return null; }
		Set<String> mine = new TreeSet<>();
		for (String privilege : ASKED) { if (Context.hasPrivilege(privilege)) { mine.add(privilege); } }
		Callable<Set<String>> request = () -> {
			Set<String> found = new TreeSet<>();
			Context.setUserContext(session);
			try {
				NoStoreFilter first = new NoStoreFilter();
				first.init(new MockFilterConfig());
				first.doFilter(request("GET", "/index.htm", new MockHttpSession()), new MockHttpServletResponse(), (req, res) -> {
					for (String privilege : ASKED) { if (Context.hasPrivilege(privilege)) { found.add(privilege); } }
				});
			}
			finally { Context.clearUserContext(); }
			return found;
		};
		FutureTask<Set<String>> second = new FutureTask<>(request);
		Thread thread = new Thread(second);
		thread.setContextClassLoader(getClass().getClassLoader());
		thread.start();
		held.add(mine);
		try { seen.add(second.get()); }
		catch (Exception e) { throw new IllegalStateException(e); }
		return null;
	}

	/** The first request held each of these at some moment, and the second one never. */
	private void nothingExtra(String... privileges) {
		for (String privilege : privileges) {
			assertFalse("the user's own: " + privilege, ModulePrivileges.own(privilege));
			assertTrue("held while it was asked: " + privilege + " " + held, held.stream().anyMatch(at -> at.contains(privilege)));
			for (Set<String> at : seen) { assertFalse("held by the other request: " + privilege, at.contains(privilege)); }
			assertFalse("it has ended", Context.hasPrivilege(privilege));
		}
		held.clear();
		seen.clear();
	}

	private static Object unwrapped(Object request) {
		Object found = request;
		while (found instanceof javax.servlet.http.HttpServletRequestWrapper) { found = ((javax.servlet.http.HttpServletRequestWrapper) found).getRequest(); }
		return found;
	}

	private static MockHttpServletRequest request(String method, String path, MockHttpSession browser) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + path);
		request.setContextPath("/openmrs");
		request.setServletPath(path);
		request.setSession(browser);
		request.setRequestedSessionId(browser.getId());
		request.setRequestedSessionIdValid(true);
		return request;
	}

	private void send(String method, String path, FilterChain handled) throws Exception { send(request(method, path, new MockHttpSession()), handled); }

	/** Through the filters of this module, in the order of config.xml. */
	private void send(MockHttpServletRequest request, FilterChain handled) throws Exception {
		FilterChain chain = handled;
		Filter[] filters = { new NoStoreFilter(), new PasswordChangeFilter(), new SensitiveValueFilter(), new ClinicalResponseFilter(),
		        new OrderCareSettingFilter(), new BillingVisitFilter() };
		for (int i = filters.length - 1; i >= 0; i--) {
			Filter filter = filters[i];
			filter.init(new MockFilterConfig());
			FilterChain next = chain;
			chain = (req, res) -> filter.doFilter(req, res, next);
		}
		chain.doFilter(request, new MockHttpServletResponse());
	}
}
