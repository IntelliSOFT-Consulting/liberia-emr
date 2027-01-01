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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import javax.servlet.http.HttpServletResponse;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Condition;
import org.openmrs.ConditionClinicalStatus;
import org.openmrs.ConditionVerificationStatus;
import org.openmrs.Diagnosis;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.EncounterService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.api.context.UsernamePasswordCredentials;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessGuard;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.MethodBeforeAdvice;
import org.springframework.aop.framework.Advised;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * Visits, encounters, and observations as the REST module renders them, through the response filter. Each request
 * goes to the controller of webservices.rest, so its own privilege checks and representations apply.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class RenderedRecordsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String CONSULTATION = "Manage General Consultation";
	private static final String REST = "/ws/rest/v1/";
	private static final String[] TYPES = { "anc-initial", "hiv-care-visit", "srh-visit", "mch-family-planning", "vitals", "ward" };
	private static final String ANSWERS = "custom:(uuid,encounters:(uuid,encounterType:(uuid),diagnoses:(uuid,display),obs:(uuid,value)))";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final Map<String, Encounter> stored = new LinkedHashMap<>();
	private Visit visit;
	private Patient patient;

	@Before public void records() {
		ModuleAccessInstaller.install();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		// As OpenMRS seeds it.
		for (String name : new String[] { PrivilegeConstants.GET_LOCATIONS, PrivilegeConstants.GET_GLOBAL_PROPERTIES,
		        PrivilegeConstants.GET_ENCOUNTER_TYPES, PrivilegeConstants.GET_VISIT_TYPES, PrivilegeConstants.GET_CONCEPTS,
		        PrivilegeConstants.GET_PERSONS, PrivilegeConstants.GET_IDENTIFIER_TYPES }) {
			authenticated.addPrivilege(privilege(name));
		}
		Context.getUserService().saveRole(authenticated);
		patient = Context.getPatientService().getPatient(2);
		visit = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		visit.setLocation(Context.getLocationService().getLocation(1));
		visit = Context.getVisitService().saveVisit(visit);
		for (String name : TYPES) {
			EncounterType type = new EncounterType("rendered " + name, name);
			if (!"ward".equals(name)) { type.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid")); }
			if (name.startsWith("hiv") || name.startsWith("srh")) { type.setViewPrivilege(privilege(CONSULTATION)); }
			Encounter encounter = new Encounter();
			encounter.setPatient(patient);
			encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
			encounter.setEncounterDatetime(new Date());
			encounter.setLocation(Context.getLocationService().getLocation(1));
			encounter.setVisit(visit);
			Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
			obs.setValueNumeric(50.0);
			encounter.addObs(obs);
			encounter.setDiagnoses(new HashSet<>(Collections.singleton(new Diagnosis(encounter,
			        new CodedOrFreeText(null, null, "finding " + name), ConditionVerificationStatus.CONFIRMED, 1, patient))));
			stored.put(name, Context.getEncounterService().saveEncounter(encounter));
			visit.addEncounter(stored.get(name));
		}
		Context.flushSession();
	}

	@Test public void theRolesThatOpenFormsReadTheirEncountersComplete() throws Exception {
		physicianAssistant(true);
		complete("[anc-initial, hiv-care-visit, srh-visit]", get("visit", visit.getUuid(), ANSWERS));
		complete("[anc-initial, hiv-care-visit, srh-visit]", get("visit", visit.getUuid(), "full"));
		complete("[anc-initial, hiv-care-visit, srh-visit]", get("encounter", null, "full"));
		assertEquals("[anc-initial, hiv-care-visit, srh-visit, vitals]", obs(get("obs", null, "full")));
		complete("[anc-initial]", get("encounter", stored.get("anc-initial").getUuid(),
		    "custom:(uuid,obs:(uuid,value),diagnoses:(uuid,display),orders:(uuid))"));

		facilityInCharge();
		complete("[anc-initial, hiv-care-visit, mch-family-planning, srh-visit]", get("visit", visit.getUuid(), ANSWERS));
		complete("[anc-initial, hiv-care-visit, mch-family-planning, srh-visit]", get("encounter", null, "full"));
		assertEquals("[anc-initial, hiv-care-visit, mch-family-planning, srh-visit, vitals]", obs(get("obs", null, "full")));
	}

	@Test public void theOtherRolesReadWhatTheyReadBefore() throws Exception {
		as("Nurse", CONSULTATION, "Manage ANC", "Manage Family Planning", PrivilegeConstants.GET_ENCOUNTERS,
		    PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES);
		String all = "[anc-initial, hiv-care-visit, mch-family-planning, srh-visit, vitals, ward]";
		complete(all, get("visit", visit.getUuid(), ANSWERS));
		complete(all, get("visit", visit.getUuid(), "full"));
		complete(all, get("encounter", null, "full"));
		assertEquals(all, obs(get("obs", null, "full")));
		as("Clinician", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES);
		complete("[anc-initial, mch-family-planning, vitals, ward]", get("visit", visit.getUuid(), ANSWERS));
		as("Midwife", "Manage ANC", "Manage Family Planning", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS,
		    PrivilegeConstants.GET_DIAGNOSES);
		complete("[anc-initial, mch-family-planning, vitals, ward]", get("visit", visit.getUuid(), ANSWERS));
		as("Lab Technician", "Manage Laboratory", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS);
		assertEquals("[vitals, ward]", obs(get("visit", visit.getUuid(), ANSWERS)));
		as("Pharmacist", "Manage Pharmacy", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_DIAGNOSES);
		String rendered = get("visit", visit.getUuid(), ANSWERS);
		assertEquals("[vitals, ward]", encounters(rendered));
		assertEquals("[]", obs(rendered));
	}

	/** Properties are named one level at a time. */
	@Test public void aPathInACustomRepresentationIsRefusedForEveryone() throws Exception {
		String visitUuid = visit.getUuid();
		String[] paths = { "custom:(uuid,nonVoidedEncounters[0].diagnoses:(display))", "custom:(nonVoidedEncounters[1].encounterType.name)",
		        "custom:(nonVoidedEncounters[1].encounterDatetime)", "custom:(patient.person.gender)" };
		for (String role : new String[] { "Registrar", "Midwife", "Clinician", "Physician Assistant", "Pharmacist" }) {
			as(role, PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES);
			for (String path : paths) { refused(role, exchange("visit", visitUuid, path)); }
			refused(role, exchange("encounter", stored.get("anc-initial").getUuid(),
			    "custom:(uuid,visit:(nonVoidedEncounters[0].diagnoses:(display)))"));
		}
		Context.authenticate("admin", "test");
		refused("admin", exchange("visit", visitUuid, paths[0]));
		assertEquals(200, exchange("visit", visitUuid, "custom:(uuid,nonVoidedEncounters:(uuid,allObs:(uuid,value)))").getStatus());
	}

	/** The same property under its other name is rendered, and decided like the usual one. */
	@Test public void otherNamesForTheEncountersOfAVisitAreDecided() throws Exception {
		physicianAssistant(false);
		String body = get("visit", visit.getUuid(), "custom:(uuid,nonVoidedEncounters:(uuid,diagnoses:(uuid,display),allObs:(uuid,value)))");
		complete("[anc-initial]", body);
	}

	/** A condition names the encounter it was recorded in. Its path alone does not say so. */
	@Test public void theDiagnosesOfAnEncounterAreDecidedInAnotherResource() throws Exception {
		Map<String, String> conditions = new LinkedHashMap<>();
		for (String kind : new String[] { "anc-initial", "mch-family-planning" }) {
			Condition condition = new Condition();
			condition.setPatient(patient);
			condition.setCondition(new CodedOrFreeText(null, null, "problem " + kind));
			condition.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
			condition.setEncounter(stored.get(kind));
			conditions.put(kind, Context.getConditionService().saveCondition(condition).getUuid());
		}
		as("Midwife", "Manage ANC", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_DIAGNOSES, PrivilegeConstants.GET_CONDITIONS);
		for (String representation : new String[] { "custom:(uuid,encounter:(uuid,diagnoses:(uuid,display)))",
		        "custom:(uuid,encoucustom:nter:(uuid,diagcustom:noses:(uuid,display)))" }) {
			assertTrue(rendered(conditions.get("anc-initial"), representation).contains("finding anc-initial"));
			assertFalse(rendered(conditions.get("mch-family-planning"), representation).contains("finding"));
		}
	}

	/** With the query string that a server also has. */
	private static String rendered(String condition, String representation) throws Exception {
		MockHttpServletRequest request = request("condition/" + condition, representation);
		request.setQueryString("v=" + java.net.URLEncoder.encode(representation, "UTF-8"));
		MockHttpServletResponse response = send(request, "condition", condition);
		assertEquals(response.getContentAsString(), 200, response.getStatus());
		return response.getContentAsString();
	}

	@Test public void aTextSearchCountsAndPagesOnlyWhatTheRoleReads() throws Exception {
		String name = patient.getFamilyName();
		int everything = Context.getEncounterService().getCountOfEncounters(name, false);
		as("Midwife", "Manage ANC", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_PATIENT_IDENTIFIERS);
		// Family planning is a module this user does not hold; the HIV and SRH types name a view privilege.
		assertEquals(everything - 3, Context.getEncounterService().getCountOfEncounters(name, false).intValue());
		JsonNode first = MAPPER.readTree(search(name, 0));
		assertEquals(everything - 3, first.get("totalCount").asInt());
		TreeSet<String> found = new TreeSet<>();
		int listed = 0;
		for (int start = 0; start < everything; start += 2) {
			String page = search(name, start);
			listed += MAPPER.readTree(page).get("results").size();
			for (String kind : TYPES) { if (page.contains(stored.get(kind).getUuid())) { found.add(kind); } }
		}
		assertEquals("every readable encounter is on a page", everything - 3, listed);
		assertEquals("[anc-initial, vitals, ward]", found.toString());
	}

	/** REST asks for the page and then for the count. */
	@Test public void aTextSearchIsRunOnceAndTooManyMatchesAreRefused() throws Exception {
		String name = patient.getFamilyName();
		final List<String> calls = new ArrayList<>();
		Advised service = (Advised) Context.getService(EncounterService.class);
		MethodBeforeAdvice counter = (method, args, target) -> {
			if ("getCountOfEncounters".equals(method.getName()) || ("getEncounters".equals(method.getName()) && args.length == 4)) {
				calls.add(method.getName());
			}
		};
		service.addAdvice(counter);
		Field most = ModuleAccessGuard.class.getDeclaredField("mostMatches");
		most.setAccessible(true);
		int usual = most.getInt(null);
		try {
			for (String role : new String[] { "Midwife", "Clinician" }) {
				as(role, "Manage ANC", PrivilegeConstants.GET_ENCOUNTERS);
				calls.clear();
				assertEquals(200, searching(name, 0).getStatus());
				assertEquals(role, "[getCountOfEncounters, getEncounters]", calls.toString());
				most.setInt(null, 1);
				MockHttpServletResponse refused = searching(name, 0);
				assertEquals(role, 400, refused.getStatus());
				assertTrue(refused.getContentAsString(), refused.getContentAsString().contains("Name a patient"));
				most.setInt(null, usual);
				assertEquals("the next search is not affected", 200, searching(name, 0).getStatus());
			}
		}
		finally {
			most.setInt(null, usual);
			service.removeAdvice(counter);
		}
	}

	/** Another request of the session signs the user out, or signs in somebody else, while this one is rendered. */
	@Test public void aResponseForAUserWhoHasLeftIsNotSent() throws Exception {
		for (String role : new String[] { "Physician Assistant", "Facility in-charge", "Midwife", "Clinician" }) {
			for (boolean switched : new boolean[] { false, true }) {
				for (boolean beforeRendering : new boolean[] { false, true }) {
					for (String path : new String[] { "visit", "encounter", "order", "emrapi/patient/uuid/visit" }) {
						reader(role);
						UserContext session = Context.getUserContext();
						MockHttpServletResponse response = render(path, () -> leave(session, switched), beforeRendering, null);
						String label = role + " " + path + (switched ? " switched" : " signed out") + (beforeRendering ? " before" : " after");
						assertEquals(label, 401, response.getStatus());
						assertEquals(label, "", response.getContentAsString());
					}
				}
			}
			reader(role);
			assertEquals(role, 200, render("visit", () -> { }, false, null).getStatus());
		}
	}

	@Test public void anErrorWhileRenderingIsNotAWayAround() throws Exception {
		reader("Midwife");
		UserContext session = Context.getUserContext();
		MockHttpServletResponse response = render("visit", () -> leave(session, false), false, 500);
		assertEquals(401, response.getStatus());
		assertEquals("", response.getContentAsString());
		reader("Midwife");
		MockHttpServletResponse thrown = new MockHttpServletResponse();
		try {
			new ClinicalResponseFilter().doFilter(request("visit", null), thrown, (req, res) -> {
				res.getOutputStream().write(everything());
				throw new IllegalStateException("rendering failed");
			});
			fail("the error goes on");
		}
		catch (IllegalStateException e) { assertEquals("", thrown.getContentAsString()); }
	}

	@Test public void signingInWithTheRequestAndVisitorsKeepWorking() throws Exception {
		String username = reader("Midwife");
		UserContext session = Context.getUserContext();
		session.logout();
		MockHttpServletResponse signedIn = render("visit", () -> { }, false, null, username);
		assertEquals(200, signedIn.getStatus());
		assertEquals("[anc-initial, vitals, ward]", encounters(signedIn.getContentAsString()));
		session.logout();
		assertEquals("signed in with this request, and out by another", 401,
		    render("visit", session::logout, false, null, username).getStatus());
		// A visitor asks for a password reset, which works with temporary privileges.
		MockHttpServletResponse visitor = new MockHttpServletResponse();
		MockHttpServletRequest reset = request("liberiaemr/passwordreset", null);
		reset.setQueryString("full");
		new ClinicalResponseFilter().doFilter(reset, visitor, (req, res) -> {
			Context.addProxyPrivilege("Get Users");
			assertTrue(Context.hasPrivilege("Get Users"));
			Context.removeProxyPrivilege("Get Users");
			res.getOutputStream().write("{\"sent\":true}".getBytes(StandardCharsets.UTF_8));
		});
		assertEquals("200 {\"sent\":true}", visitor.getStatus() + " " + visitor.getContentAsString());
		// A request that signs its own user out is answered.
		reader("Midwife");
		assertEquals(200, render("visit", Context::logout, false, null).getStatus());
	}

	/** These resources can nest a record without naming a diagnosis. */
	@Test public void aDiagnosisResourceIsAlwaysDecidedForARoleWithoutEncounters() throws Exception {
		physicianAssistant(true);
		MockHttpServletResponse response = new MockHttpServletResponse();
		String body = "{\"visit\":{\"encounters\":[{\"uuid\":\"" + stored.get("anc-initial").getUuid() + "\"},{\"uuid\":\""
		        + stored.get("mch-family-planning").getUuid() + "\"}]}}";
		new ClinicalResponseFilter().doFilter(request("emrapi/patient/uuid/visit", null), response,
		    (req, res) -> res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8)));
		assertEquals("[anc-initial]", encounters(response.getContentAsString()));
	}

	private String reader(String role) throws Exception {
		return as(role, "Manage ANC", PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES,
		    "Midwife".equals(role) || "Clinician".equals(role) ? PrivilegeConstants.GET_ENCOUNTERS : PrivilegeConstants.GET_ENCOUNTER_ROLES);
	}

	private static void leave(UserContext session, boolean switched) {
		if (switched) { session.authenticate(new UsernamePasswordCredentials("admin", "test")); }
		else { session.logout(); }
	}

	private byte[] everything() {
		StringBuilder body = new StringBuilder("{\"diagnoses\":[],\"encounters\":[");
		for (String name : TYPES) {
			body.append(body.toString().endsWith("[") ? "" : ",").append("{\"uuid\":\"").append(stored.get(name).getUuid()).append("\"}");
		}
		return body.append("]}").toString().getBytes(StandardCharsets.UTF_8);
	}

	/** What a resource does: read from its service, render, and write. The user leaves before or after the rendering. */
	private MockHttpServletResponse render(String path, Runnable leave, boolean beforeRendering, Integer status, String... signIn)
	        throws Exception {
		MockHttpServletRequest request = request(path, null);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			if (signIn.length > 0) { Context.authenticate(signIn[0], PASSWORD); }
			Context.getVisitService().getVisitByUuid(visit.getUuid());
			if (beforeRendering) { leave.run(); }
			byte[] rendered = everything();
			if (!beforeRendering) { leave.run(); }
			if (status != null) { ((HttpServletResponse) res).setStatus(status); }
			res.getOutputStream().write(rendered);
		});
		return response;
	}

	/** One browser session has one user context, and the chart sends its requests together. */
	@Test public void aTemporaryPrivilegeIsSeenOnlyByTheRequestThatHoldsIt() throws Exception {
		physicianAssistant(true);
		final UserContext session = Context.getUserContext();
		MockHttpServletRequest outer = request("visit", null);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(outer, response, (req, res) -> {
			Context.getVisitService().getVisitByUuid(visit.getUuid());
			assertTrue("held here", Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
			assertFalse("not in the session", session.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
			FutureTask<Boolean> other = new FutureTask<>(() -> {
				Context.setUserContext(session);
				boolean[] seen = new boolean[1];
				new ClinicalResponseFilter().doFilter(request("queue-entry", null), new MockHttpServletResponse(),
				    (inner, answer) -> seen[0] = Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
				Context.clearUserContext();
				return seen[0];
			});
			new Thread(other).start();
			try { assertFalse("not in another request", other.get(30, TimeUnit.SECONDS)); }
			catch (Exception e) { throw new IllegalStateException(e); }
			assertTrue("still held here", Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
		});
		assertSame(session, Context.getUserContext());
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
	}

	@Test public void theContextOfARequestPassesEverythingElseToTheSession() throws Exception {
		for (Method method : UserContext.class.getMethods()) {
			if (method.getDeclaringClass() != UserContext.class || Modifier.isStatic(method.getModifiers())) { continue; }
			assertNotNull(method.toString(), RequestUserContext.class.getDeclaredMethod(method.getName(), method.getParameterTypes()));
		}
		physicianAssistant(true);
		UserContext session = Context.getUserContext();
		assertNull("signing in and out is left alone", RequestUserContext.begin("/ws/rest/v1/session"));
		assertNull(RequestUserContext.begin("/spa/home"));
		RequestUserContext own = RequestUserContext.begin("/ws/rest/v1/visit");
		try {
			assertNull("once for each request", RequestUserContext.begin("/ws/fhir2/R4/Observation"));
			assertSame(session.getAuthenticatedUser(), Context.getAuthenticatedUser());
			Context.addProxyPrivilege("Temporary");
			Context.addProxyPrivilege("Temporary");
			Context.removeProxyPrivilege("Temporary");
			assertTrue("each add has its own remove", Context.hasPrivilege("Temporary"));
			assertFalse(session.hasPrivilege("Temporary"));
			Context.setLocale(java.util.Locale.FRENCH);
			assertEquals(java.util.Locale.FRENCH, session.getLocale());
			// Basic authentication signs in after this began.
			Context.authenticate("admin", "test");
			assertTrue(session.getAuthenticatedUser().isSuperUser());
			Context.logout();
			assertFalse(session.isAuthenticated());
		}
		finally { RequestUserContext.end(own); }
		assertSame(session, Context.getUserContext());
	}

	/** Each request adds and removes its own copy, whoever else has added the same one. */
	@Test public void anotherHoldersPrivilegeIsNotReliedUpon() throws Exception {
		physicianAssistant(true);
		Context.addProxyPrivilege(PrivilegeConstants.GET_ENCOUNTERS);
		Context.addProxyPrivilege(PrivilegeConstants.GET_OBS);
		MockHttpServletRequest request = request("visit", ANSWERS);
		UserContext session = Context.getUserContext();
		new ClinicalResponseFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			Context.getVisitService().getVisitByUuid(visit.getUuid());
			session.removeProxyPrivilege(PrivilegeConstants.GET_ENCOUNTERS);
			session.removeProxyPrivilege(PrivilegeConstants.GET_OBS);
			assertTrue(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
			assertTrue(Context.hasPrivilege(PrivilegeConstants.GET_OBS));
		});
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
	}

	/** The privileges follow the path that the container serves, not the one that was written. */
	@Test public void onlyThePathThatIsServedDecidesWhatIsRendered() throws Exception {
		physicianAssistant(true);
		MockHttpServletRequest request = request("emrapi/patient/uuid/visit", null);
		request.setRequestURI("/openmrs/ws/rest/v1/visit/..;/emrapi/patient/uuid/visit");
		boolean[] rendered = new boolean[1];
		new ClinicalResponseFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			Context.getVisitService().getVisitByUuid(visit.getUuid());
			rendered[0] = Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS);
		});
		assertFalse(rendered[0]);
	}

	private void complete(String kinds, String body) {
		assertEquals(kinds, encounters(body));
		assertEquals("answers", kinds, obs(body));
		TreeSet<String> diagnoses = new TreeSet<>();
		for (String name : TYPES) { if (body.contains("finding " + name + "\"")) { diagnoses.add(name); } }
		assertEquals("diagnoses", kinds, diagnoses.toString());
	}

	private String encounters(String body) {
		TreeSet<String> found = new TreeSet<>();
		for (String name : TYPES) { if (body.contains("\"" + stored.get(name).getUuid() + "\"")) { found.add(name); } }
		return found.toString();
	}

	private String obs(String body) {
		TreeSet<String> found = new TreeSet<>();
		for (String name : TYPES) {
			if (body.contains("\"" + stored.get(name).getAllObs().iterator().next().getUuid() + "\"")) { found.add(name); }
		}
		return found.toString();
	}

	private static void refused(String label, MockHttpServletResponse response) throws Exception {
		assertEquals(label, 400, response.getStatus());
		assertFalse(label, response.getContentAsString().contains("finding"));
	}

	private String get(String resource, String uuid, String representation) throws Exception {
		MockHttpServletResponse response = exchange(resource, uuid, representation);
		assertEquals(response.getContentAsString(), 200, response.getStatus());
		return response.getContentAsString();
	}

	private String search(String text, int start) throws Exception { return searching(text, start).getContentAsString(); }

	private MockHttpServletResponse searching(String text, int start) throws Exception {
		MockHttpServletRequest request = request("encounter", "default");
		request.addParameter("q", text);
		request.addParameter("totalCount", "true");
		request.addParameter("limit", "2");
		request.addParameter("startIndex", "" + start);
		return send(request, "encounter", null);
	}

	private MockHttpServletResponse exchange(String resource, String uuid, String representation) throws Exception {
		MockHttpServletRequest request = request(uuid == null ? resource : resource + "/" + uuid, representation);
		if (uuid == null) {
			request.addParameter("patient", patient.getUuid());
			request.addParameter("limit", "50");
		}
		return send(request, resource, uuid);
	}

	private static MockHttpServletRequest request(String path, String representation) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs" + REST + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + URLDecoder.decode(path, "UTF-8"));
		if (representation != null) { request.addParameter("v", representation); }
		return request;
	}

	private static MockHttpServletResponse send(MockHttpServletRequest request, String resource, String uuid) throws Exception {
		Context.flushSession();
		MainResourceController controller = Context.getRegisteredComponents(MainResourceController.class).get(0);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try {
				rendered = uuid == null ? controller.get(resource, request, response)
				        : controller.retrieve(resource, uuid, request, response);
			}
			catch (Exception e) { rendered = failed(controller, e, request, response); }
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
		return response;
	}

	private static Object failed(MainResourceController controller, Exception e, MockHttpServletRequest request,
	        MockHttpServletResponse response) {
		try { return controller.handleException(e, request, response); }
		catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
	}

	private void physicianAssistant(boolean consultation) throws Exception {
		as("Physician Assistant", "Manage ANC", "Manage Laboratory", "Manage Pharmacy", "Read Immunization",
		    PrivilegeConstants.GET_ENCOUNTER_ROLES, PrivilegeConstants.GET_OBS, consultation ? CONSULTATION : "Manage ANC");
	}

	private void facilityInCharge() throws Exception {
		as("Facility in-charge", "Manage ANC", "Manage Laboratory", "Manage Pharmacy", "Manage PNC", "Manage Family Planning",
		    CONSULTATION, PrivilegeConstants.GET_ENCOUNTER_ROLES, PrivilegeConstants.GET_OBS, ModulePrivileges.READ_MODULE_ORDERS);
	}

	private String as(String roleName, String... privileges) throws Exception {
		Context.authenticate("admin", "test");
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		role.addPrivilege(privilege(PrivilegeConstants.GET_PATIENTS));
		role.addPrivilege(privilege(PrivilegeConstants.GET_VISITS));
		for (String name : privileges) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "rendered-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Rendered", null, "Reader"));
		user.getPerson().setGender("F");
		user.setUsername(username);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(username, PASSWORD);
		return username;
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}
