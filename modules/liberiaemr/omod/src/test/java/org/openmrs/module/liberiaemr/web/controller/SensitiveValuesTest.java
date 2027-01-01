/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.controller;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.audit.AuditLogWriter;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.openmrs.module.liberiaemr.web.moduleaccess.ClinicalResponseFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.NoStoreFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveValueFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

/**
 * Hiding, showing, and saving sensitive values against stored records (ADR 0016). The payloads have the
 * shape that the visit, encounter, obs, obstree, and FHIR resources write.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class SensitiveValuesTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String HIDDEN = "Hidden: sensitive";
	private static final String VIEW_TYPE = "Manage General Consultation";
	private static final String VISIT = "/ws/rest/v1/visit/x";
	private static final String ENCOUNTER = "/ws/rest/v1/encounter/";
	private static final String FHIR = "/ws/fhir2/R4/Observation";

	private final List<String> audited = new ArrayList<>();
	private boolean auditFails;
	private SensitiveValuesController controller;
	private MockHttpSession session;
	private Encounter first;
	private Encounter other;
	private Obs coded;
	private Obs number;
	private Obs group;

	@Before public void records() {
		ModuleAccessInstaller.install();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		for (String name : new String[] { PrivilegeConstants.GET_LOCATIONS, PrivilegeConstants.GET_GLOBAL_PROPERTIES }) {
			authenticated.addPrivilege(privilege(name));
		}
		Context.getUserService().saveRole(authenticated);
		first = encounter(2);
		other = encounter(7);
		coded = first.getAllObs().stream().filter(o -> o.getValueCoded() != null && o.getObsGroup() == null).findFirst().get();
		number = first.getAllObs().stream().filter(o -> o.getValueNumeric() != null && o.getObsGroup() == null).findFirst().get();
		group = first.getAllObs().stream().filter(Obs::hasGroupMembers).findFirst().get();
		set(SensitiveSettings.RULES + "national", rules("questions", coded.getConcept().getUuid()));
		session = new MockHttpSession();
		controller = new SensitiveValuesController();
		controller.setAudit(new AuditLogWriter() {
			@Override public void record(String type, String identifier, User user, Map<String, Object> details, Date when) {
				if (auditFails) { throw new IllegalStateException("no table"); }
				audited.add(type + " " + identifier + " " + user.getUsername() + " " + details);
			}
		});
	}

	// --- off --------------------------------------------------------------------------------------

	/** The same bytes. The headers say the same as for any other REST or FHIR response: not kept, no validator. */
	@Test public void offTheBodyDoesNotChange() throws Exception {
		as("Nurse");
		byte[] body = ("{ \"encounters\" : [" + json(first) + "], \"n\": 1.50 }").getBytes(StandardCharsets.UTF_8);
		for (String choice : new String[] { "", "false" }) {
			set(SensitiveSettings.ENABLED, choice);
			for (String path : new String[] { VISIT, ENCOUNTER + first.getUuid(), FHIR, "/ws/rest/v1/session" }) {
				MockHttpServletResponse plain = send("GET", path, null, body, new ShallowEtagHeaderFilter());
				MockHttpServletResponse filtered = send("GET", path, null, body, new NoStoreFilter(), new SensitiveValueFilter(),
				    new ShallowEtagHeaderFilter());
				assertArrayEquals(path, plain.getContentAsByteArray(), filtered.getContentAsByteArray());
				Set<String> headers = new HashSet<>(plain.getHeaderNames());
				assertTrue(path, headers.remove("ETag"));
				headers.add("Cache-Control");
				assertEquals(path, headers, new HashSet<>(filtered.getHeaderNames()));
				assertEquals(path, "no-store", filtered.getHeader("Cache-Control"));
			}
		}
	}

	@Test public void offAChangeArrivesAsItWasSent() throws Exception {
		as("Nurse");
		String change = "{ \"obs\":[{\"uuid\":\"" + coded.getUuid() + "\",\"voided\":true, \"comment\":\"\\u00e9\"}] }";
		assertEquals(change, received("POST", ENCOUNTER + first.getUuid(), change));
	}

	/** Off and on: another module's filter casts the request of an upload, so there may be nothing around it. */
	@Test public void anUploadIsPassedOnAsItIs() throws Exception {
		as("Nurse");
		for (String choice : new String[] { "false", "true" }) {
			set(SensitiveSettings.ENABLED, choice);
			MockHttpServletRequest upload = request("POST", "/ws/rest/v1/attachment");
			upload.setContentType("multipart/form-data; boundary=b");
			List<Object> passed = new ArrayList<>();
			new NoStoreFilter().doFilter(upload, new MockHttpServletResponse(),
			    (req, res) -> new SensitiveValueFilter().doFilter(req, res, (inner, answer) -> passed.add(inner)));
			assertEquals(1, passed.size());
			assertSame(choice, upload, passed.get(0));
		}
	}

	// --- hidden -----------------------------------------------------------------------------------

	@Test public void theRestReadsOfTheChartHideTheValueAndKeepTheRest() throws Exception {
		on();
		as("Nurse");
		for (String path : new String[] { VISIT, "/ws/rest/v1/emrapi/patient/x/visit" }) {
			String body = get(path, "{\"encounters\":[" + json(first) + "]}");
			assertFalse(path, body.contains(answer()));
			assertTrue(path, body.contains(coded.getConcept().getName().getName() + ": " + HIDDEN));
			assertTrue(path, body.contains("\"value\":50.0"));
		}
		String one = get(ENCOUNTER + first.getUuid(), json(first));
		assertTrue(one, !one.contains(answer()) && one.contains(HIDDEN) && one.contains("\"value\":50.0"));
		String list = get("/ws/rest/v1/obs", "{\"results\":[" + json(coded) + "," + json(number) + "],\"links\":[{\"rel\":\"next\",\"uri\":\"u\"}]}");
		assertTrue(list, !list.contains(answer()) && list.contains("\"value\":50.0") && list.contains("\"rel\":\"next\""));
	}

	/** The representation names only the record, so the database has to say what it is. */
	@Test public void aRepresentationWithoutTheQuestionIsStillHidden() throws Exception {
		on();
		as("Nurse");
		String body = get("/ws/rest/v1/obs", "{\"results\":[{\"uuid\":\"" + coded.getUuid() + "\",\"display\":\"Q: " + answer()
		        + "\"},{\"uuid\":\"" + number.getUuid() + "\",\"display\":\"WEIGHT: 50\"}]}");
		assertFalse(body, body.contains(answer()));
		assertTrue(body, body.contains("WEIGHT: 50"));
	}

	@Test public void aGroupsDisplayDoesNotRepeatAHiddenMember() throws Exception {
		on();
		as("Nurse");
		assertTrue(group.getValueAsString(Locale.ENGLISH).contains(answer()));
		// With and without its members in the payload.
		String alone = "{\"uuid\":\"" + group.getUuid() + "\",\"display\":\"Group: " + answer() + "\"}";
		for (String shape : new String[] { json(group), alone }) {
			assertFalse(get("/ws/rest/v1/obs/" + group.getUuid(), shape).contains(answer()));
		}
		// fhir2 gives the group itself a valueString of all its members' values.
		String fhir = get(FHIR + "/" + group.getUuid(), "{\"resourceType\":\"Observation\",\"id\":\"" + group.getUuid()
		        + "\",\"code\":{\"text\":\"Group\"},\"valueString\":\"" + answer() + "\"}");
		assertTrue(fhir, !fhir.contains(answer()) && fhir.contains("\"valueString\":\"" + HIDDEN + "\"") && fhir.contains("Group"));
	}

	@Test public void aListedGroupHidesItsMembers() throws Exception {
		set(SensitiveSettings.RULES + "national", rules("questions", group.getConcept().getUuid()));
		on();
		as("Nurse");
		Obs member = group.getGroupMembers().iterator().next();
		assertFalse(get("/ws/rest/v1/obs/" + member.getUuid(), json(member)).contains(answer()));
		assertTrue(get("/ws/rest/v1/obs/" + coded.getUuid(), json(coded)).contains(answer()));
	}

	@Test public void aListedAnswerIsHiddenWhereverItIsGiven() throws Exception {
		set(SensitiveSettings.RULES + "national", rules("answers", coded.getValueCoded().getUuid()));
		on();
		as("Nurse");
		assertFalse(get(VISIT, "{\"encounters\":[" + json(first) + "]}").contains(answer()));
	}

	@Test public void aListedEncounterTypeHidesTheWholeEncounter() throws Exception {
		set(SensitiveSettings.RULES + "national", rules("encounterTypes", first.getEncounterType().getUuid()));
		on();
		as("Nurse");
		String body = get(VISIT, "{\"encounters\":[" + json(first) + "]}");
		assertFalse(body, body.contains("Sensitive visit") || body.contains(first.getEncounterType().getUuid()) || body.contains("50.0"));
		// One of its observations read alone.
		assertFalse(get("/ws/rest/v1/obs/" + number.getUuid(), json(number)).contains("50.0"));
		assertFalse(get(FHIR, fhir(number)).contains("50.0"));
	}

	@Test public void theFhirReadsHideTheValue() throws Exception {
		on();
		as("Nurse");
		String body = get(FHIR, "{\"resourceType\":\"Bundle\",\"total\":2,\"entry\":[{\"resource\":" + fhir(coded) + "},{\"resource\":" + fhir(number) + "}]}");
		assertFalse(body, body.contains(answer()));
		assertTrue(body, body.contains("\"valueString\":\"" + HIDDEN + "\"") && body.contains("50.0") && body.contains("\"total\":2"));
	}

	/** The results page. A value there has no uuid. */
	@Test public void theResultsTreeHidesValues() throws Exception {
		on();
		as("Nurse");
		String body = tree(coded.getConcept(), answer(), coded.getObsDatetime());
		assertFalse(body, body.contains(answer()));
		assertTrue(body, body.contains("\"value\":\"" + HIDDEN + "\""));
		String plain = tree(number.getConcept(), "50.0", number.getObsDatetime());
		assertTrue(plain, plain.contains("50.0"));
		set(SensitiveSettings.RULES + "national", rules("answers", coded.getValueCoded().getUuid()));
		assertFalse(tree(coded.getConcept(), answer(), coded.getObsDatetime()).contains(answer()));
		assertTrue(tree(number.getConcept(), "50.0", number.getObsDatetime()).contains("50.0"));
	}

	@Test public void theDatabaseAndTheServicesKeepTheValue() throws Exception {
		on();
		as("Nurse");
		get(VISIT, "{\"encounters\":[" + json(first) + "]}");
		Context.flushSession();
		Context.clearSession();
		Obs stored = Context.getObsService().getObsByUuid(coded.getUuid());
		assertEquals(coded.getValueCoded().getUuid(), stored.getValueCoded().getUuid());
		assertNull(stored.getPreviousVersion());
		assertEquals(answer(), stored.getValueCoded().getName().getName());
	}

	/** The type's own view privilege is applied first, and a reveal does not get past it. */
	@Test public void theViewPrivilegeComesFirst() throws Exception {
		Context.authenticate("admin", "test");
		EncounterType type = first.getEncounterType();
		type.setViewPrivilege(privilege(VIEW_TYPE));
		Context.getEncounterService().saveEncounterType(type);
		on();
		as("Clinician", SensitiveSettings.PRIVILEGE);
		String body = "{\"encounters\":[" + json(first) + "]}";
		Filter[] both = { new SensitiveValueFilter(), new ClinicalResponseFilter() };
		assertEquals("{\"encounters\":[]}", send("GET", VISIT, null, bytes(body), both).getContentAsString());
		assertEquals(HttpStatus.CREATED, show(first.getPatient()));
		assertEquals("{\"encounters\":[]}", send("GET", VISIT, null, bytes(body), both).getContentAsString());
	}

	// --- shown ------------------------------------------------------------------------------------

	@Test public void aRevealShowsOnePatientToOneUserInOneSession() throws Exception {
		on();
		String body = "{\"encounters\":[" + json(first) + "]}", elsewhere = "{\"encounters\":[" + json(other) + "]}";
		User user = as("Nurse", SensitiveSettings.PRIVILEGE);
		assertFalse(get(VISIT, body).contains(answer()));
		assertEquals(HttpStatus.CREATED, show(first.getPatient()));
		assertEquals(body, get(VISIT, body));
		assertFalse("another patient", get(VISIT, elsewhere).contains(answer()));
		MockHttpSession mine = session;
		session = new MockHttpSession();
		assertFalse("another session", get(VISIT, body).contains(answer()));
		session = mine;
		as("Midwife", SensitiveSettings.PRIVILEGE);
		assertFalse("another user", get(VISIT, body).contains(answer()));
		Context.authenticate(user.getUsername(), PASSWORD);
		assertEquals(body, get(VISIT, body));
		// The next patient replaces the first.
		assertEquals(HttpStatus.CREATED, show(other.getPatient()));
		assertEquals(elsewhere, get(VISIT, elsewhere));
		assertFalse(get(VISIT, body).contains(answer()));
	}

	@Test public void aRevealEnds() throws Exception {
		on();
		as("Nurse", SensitiveSettings.PRIVILEGE);
		String body = "{\"encounters\":[" + json(first) + "]}";
		show(first.getPatient());
		controller.hide(request("DELETE", "/ws/rest/v1/liberiaemr/sensitivevalues"));
		assertFalse("hidden again", get(VISIT, body).contains(answer()));

		show(first.getPatient());
		session.invalidate();
		session = new MockHttpSession();
		assertFalse("logged out", get(VISIT, body).contains(answer()));

		org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals.start(request("GET", VISIT), first.getPatient().getUuid(),
		    System.currentTimeMillis() + 300);
		assertEquals(body, get(VISIT, body));
		Thread.sleep(350);
		assertFalse("time is up", get(VISIT, body).contains(answer()));
	}

	@Test public void takingThePrivilegeAwayEndsAReveal() throws Exception {
		on();
		User user = as("Nurse", SensitiveSettings.PRIVILEGE);
		String body = "{\"encounters\":[" + json(first) + "]}";
		show(first.getPatient());
		as("Nurse");
		Context.authenticate(user.getUsername(), PASSWORD);
		assertFalse(get(VISIT, body).contains(answer()));
	}

	@Test public void aRevealNeedsThePrivilegeAndIsAudited() throws Exception {
		on();
		as("Nurse");
		assertEquals(HttpStatus.FORBIDDEN, show(first.getPatient()));
		assertTrue(audited.isEmpty());
		assertEquals(false, status().get("permitted"));
		User user = as("Nurse", SensitiveSettings.PRIVILEGE);
		assertEquals(HttpStatus.CREATED, show(first.getPatient()));
		String patient = first.getPatient().getUuid();
		assertEquals(Collections.singletonList(SensitiveValuesController.EVENT + " " + patient + " " + user.getUsername()
		        + " {patient=" + patient + ", minutes=5}"), audited);
		assertTrue(((Long) status().get("secondsLeft")) > 290);
		assertEquals(HttpStatus.NOT_FOUND, controller.show(Collections.<String, Object> singletonMap("patient", "nobody"),
		    request("POST", "/x")).getStatusCode());
	}

	@Test public void withoutAnAuditRecordNothingIsShown() throws Exception {
		on();
		as("Nurse", SensitiveSettings.PRIVILEGE);
		auditFails = true;
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, show(first.getPatient()));
		assertFalse(get(VISIT, "{\"encounters\":[" + json(first) + "]}").contains(answer()));
	}

	@Test public void offTheControlHasNothingToDo() throws Exception {
		as("Nurse", SensitiveSettings.PRIVILEGE);
		assertEquals(Collections.<String, Object> singletonMap("enabled", false), status());
		assertEquals(HttpStatus.CONFLICT, show(first.getPatient()));
	}

	// --- caching ----------------------------------------------------------------------------------

	/** REST's validator describes the real value, so it must not say "not changed" to a kept copy. */
	@Test public void aKeptCopyIsNotConfirmedAfterTheRevealEnds() throws Exception {
		on();
		as("Nurse", SensitiveSettings.PRIVILEGE);
		byte[] body = bytes("{\"encounters\":[" + json(first) + "]}");
		String validator = send("GET", VISIT, null, body, new ShallowEtagHeaderFilter()).getHeader("ETag");
		assertNotNull(validator);
		show(first.getPatient());
		for (boolean ended : new boolean[] { false, true }) {
			if (ended) { controller.hide(request("DELETE", "/x")); }
			MockHttpServletRequest again = request("GET", VISIT);
			again.addHeader("If-None-Match", validator);
			MockHttpServletResponse response = run(again, body, new SensitiveValueFilter(), new ShallowEtagHeaderFilter());
			assertEquals(200, response.getStatus());
			assertNull(response.getHeader("ETag"));
			assertEquals("no-store", response.getHeader("Cache-Control"));
			assertEquals(!ended, response.getContentAsString().contains(answer()));
		}
	}

	// --- fail closed ------------------------------------------------------------------------------

	@Test public void rulesThatCannotBeUsedHideEveryValueAndSayWhy() throws Exception {
		set(SensitiveSettings.RULES + "national", "{\"questions\":[\"${var.concept.x.uuid}\"]}");
		on();
		as("Nurse", SensitiveSettings.PRIVILEGE);
		String body = "{\"encounters\":[" + json(first) + "]}";
		String hidden = get(VISIT, body);
		assertFalse(hidden, hidden.contains(answer()) || hidden.contains("50.0"));
		assertTrue(hidden, hidden.contains(number.getConcept().getName().getName()));
		assertTrue(status().get("problem").toString().contains("unresolved variable"));
		// Signing in and the lists of forms and concepts go on, and a permitted user can still work.
		String login = "{\"authenticated\":true}";
		assertEquals(login, get("/ws/rest/v1/session", login));
		show(first.getPatient());
		assertEquals(body, get(VISIT, body));
	}

	@Test public void whatIsNotJsonIsNotSent() throws Exception {
		on();
		as("Nurse");
		assertEquals(406, send("GET", FHIR, null, bytes("<Observation/>"), new SensitiveValueFilter()).getStatus());
		assertEquals(503, send("GET", VISIT, null, bytes("{\"value\": broken"), new SensitiveValueFilter()).getStatus());
		assertEquals(403, send("GET", "/ws/rest/v1/obs/" + coded.getUuid() + "/value", null, bytes("%PDF"), new SensitiveValueFilter()).getStatus());
		assertEquals(200, send("GET", "/ws/rest/v1/obs/" + number.getUuid() + "/value", null, bytes("%PDF"), new SensitiveValueFilter()).getStatus());
	}

	// --- saves ------------------------------------------------------------------------------------

	@Test public void thePlaceholderIsNeverSaved() throws Exception {
		as("Nurse", SensitiveSettings.PRIVILEGE);
		for (boolean enabled : new boolean[] { false, true }) {
			set(SensitiveSettings.ENABLED, "" + enabled);
			for (String path : new String[] { "/ws/rest/v1/encounter", "/ws/rest/v1/obs", FHIR }) {
				for (String value : new String[] { "hidden-sensitive-value", "note: " + HIDDEN }) {
					assertNull(path, received("POST", path, "{\"obs\":[{\"value\":\"" + value + "\"}]}"));
				}
			}
		}
	}

	/** What the form engine sends when it could not read an answer: it voids it, or records a second one. */
	@Test public void aRecordWithHiddenValuesIsNotChangedUntilTheyAreShown() throws Exception {
		on();
		as("Nurse", SensitiveSettings.PRIVILEGE);
		String[][] changes = { { "POST", ENCOUNTER + first.getUuid(), "{\"obs\":[{\"uuid\":\"" + coded.getUuid() + "\",\"voided\":true}]}" },
		        { "POST", ENCOUNTER + first.getUuid(), "{\"obs\":[{\"concept\":\"" + coded.getConcept().getUuid() + "\",\"value\":\"x\"}]}" },
		        { "DELETE", ENCOUNTER + first.getUuid(), null }, { "DELETE", "/ws/rest/v1/obs/" + coded.getUuid(), null },
		        { "POST", "/ws/rest/v1/obs/" + coded.getUuid(), "{\"value\":\"x\"}" },
		        { "PUT", FHIR + "/" + coded.getUuid(), "{\"resourceType\":\"Observation\"}" },
		        { "POST", "/ws/rest/v1/emrapi/encounter", "{\"encounterUuid\":\"" + first.getUuid() + "\"}" } };
		for (String[] change : changes) { assertNull(change[1], received(change[0], change[1], change[2])); }
		assertEquals(403, send("DELETE", changes[2][1], null, bytes("{}"), new SensitiveValueFilter()).getStatus());
		show(first.getPatient());
		for (String[] change : changes) {
			assertEquals(change[1], change[2] == null ? "" : change[2], received(change[0], change[1], change[2]));
		}
	}

	@Test public void aNewRecordIsSavedWithoutAReveal() throws Exception {
		on();
		as("Nurse");
		String fresh = "{\"patient\":\"p\",\"obs\":[{\"concept\":\"" + coded.getConcept().getUuid() + "\",\"value\":\"v\"}]}";
		assertEquals(fresh, received("POST", "/ws/rest/v1/encounter", fresh));
		String order = "{\"encounter\":\"" + first.getUuid() + "\"}";
		assertEquals(order, received("POST", "/ws/rest/v1/order", order));
	}

	// --- helpers ----------------------------------------------------------------------------------

	/** Another request of the session signs the user out while this one is rendered. */
	@Test public void aResponseForAUserWhoHasLeftIsNotSent() throws Exception {
		on();
		for (Filter[] filters : new Filter[][] { { new SensitiveValueFilter() }, { new SensitiveValueFilter(), new ClinicalResponseFilter() } }) {
			as("Clinician");
			UserContext user = Context.getUserContext();
			MockHttpServletResponse response = new MockHttpServletResponse();
			chain(filters, 0, (req, res) -> {
				res.getOutputStream().write(bytes("{\"uuid\":\"" + first.getUuid() + "\"}"));
				user.logout();
			}).doFilter(request("GET", ENCOUNTER + first.getUuid()), response);
			assertEquals("401 ", response.getStatus() + " " + response.getContentAsString());
			assertSame(user, Context.getUserContext());
		}
	}

	private void on() { set(SensitiveSettings.ENABLED, "true"); }

	private static void set(String name, String value) {
		Context.addProxyPrivilege(PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES);
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(name, value));
		Context.flushSession();
		Context.removeProxyPrivilege(PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES);
		Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
	}

	private static String rules(String list, String uuid) { return "{\"" + list + "\":[\"" + uuid + "\"]}"; }

	private Object show(Patient patient) {
		return controller.show(Collections.<String, Object> singletonMap("patient", patient.getUuid()), request("POST", "/x")).getStatusCode();
	}

	private Map<String, Object> status() { return controller.status(first.getPatient().getUuid(), request("GET", "/x")).getBody(); }

	private String get(String path, String body) throws Exception {
		return send("GET", path, null, bytes(body), new SensitiveValueFilter()).getContentAsString();
	}

	private MockHttpServletResponse send(String method, String path, String sent, byte[] body, Filter... filters) throws Exception {
		MockHttpServletRequest request = request(method, path);
		if (sent != null) { request.setContent(bytes(sent)); }
		return run(request, body, filters);
	}

	private static MockHttpServletResponse run(MockHttpServletRequest request, byte[] body, Filter... filters) throws Exception {
		Context.clearSession();
		MockHttpServletResponse response = new MockHttpServletResponse();
		response.setCharacterEncoding("UTF-8");
		chain(filters, 0, (req, res) -> res.getOutputStream().write(body)).doFilter(request, response);
		return response;
	}

	private static FilterChain chain(Filter[] filters, int at, FilterChain end) {
		return at == filters.length ? end : (req, res) -> filters[at].doFilter(req, res, chain(filters, at + 1, end));
	}

	/** What the resource received, or null when the change was refused. */
	private String received(String method, String path, String sent) throws Exception {
		MockHttpServletRequest request = request(method, path);
		if (sent != null) { request.setContent(bytes(sent)); }
		String[] received = new String[1];
		new SensitiveValueFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			java.io.ByteArrayOutputStream read = new java.io.ByteArrayOutputStream();
			for (int b = req.getInputStream().read(); b >= 0; b = req.getInputStream().read()) { read.write(b); }
			received[0] = new String(read.toByteArray(), StandardCharsets.UTF_8);
		});
		return received[0];
	}

	private MockHttpServletRequest request(String method, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + path);
		request.setServletPath(path);
		request.setContentType("application/json");
		request.setSession(session);
		return request;
	}

	private static byte[] bytes(String text) { return text.getBytes(StandardCharsets.UTF_8); }

	private String answer() { return coded.getValueCoded().getName().getName(); }

	private String tree(Concept concept, String value, Date when) throws Exception {
		MockHttpServletRequest request = request("GET", "/ws/rest/v1/obstree");
		request.setParameter("patient", first.getPatient().getUuid());
		return run(request, bytes("{\"display\":\"Set\",\"subSets\":[{\"display\":\"Test\",\"conceptUuid\":\"" + concept.getUuid()
		        + "\",\"obs\":[{\"value\":\"" + value + "\",\"interpretation\":\"NORMAL\",\"obsDatetime\":\""
		        + new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSZ").format(when) + "\"}]}]}"), new SensitiveValueFilter()).getContentAsString();
	}

	private static String ref(String uuid, Object display) { return "{\"uuid\":\"" + uuid + "\",\"display\":\"" + display + "\"}"; }

	private static String json(Encounter encounter) {
		StringBuilder obs = new StringBuilder();
		for (Obs one : encounter.getObsAtTopLevel(false)) { obs.append(obs.length() > 0 ? "," : "").append(json(one)); }
		return "{\"uuid\":\"" + encounter.getUuid() + "\",\"display\":\"" + encounter.getEncounterType().getName()
		        + " 30/12/2026\",\"encounterType\":" + ref(encounter.getEncounterType().getUuid(), encounter.getEncounterType().getName())
		        + ",\"obs\":[" + obs + "]}";
	}

	private static String json(Obs obs) {
		String members = "null";
		if (obs.hasGroupMembers()) {
			StringBuilder all = new StringBuilder();
			for (Obs member : obs.getGroupMembers()) { all.append(all.length() > 0 ? "," : "").append(json(member)); }
			members = "[" + all + "]";
		}
		String value = obs.getValueCoded() != null ? ref(obs.getValueCoded().getUuid(), obs.getValueCoded().getName())
		        : "" + obs.getValueNumeric();
		return "{\"uuid\":\"" + obs.getUuid() + "\",\"display\":\"" + obs.getConcept().getName() + ": " + obs.getValueAsString(Locale.ENGLISH)
		        + "\",\"concept\":" + ref(obs.getConcept().getUuid(), obs.getConcept().getName()) + ",\"value\":" + value
		        + ",\"groupMembers\":" + members + "}";
	}

	private static String fhir(Obs obs) {
		String value = obs.getValueCoded() != null ? "\"valueCodeableConcept\":{\"coding\":[{\"code\":\"" + obs.getValueCoded().getUuid()
		        + "\"}],\"text\":\"" + obs.getValueCoded().getName() + "\"}" : "\"valueQuantity\":{\"value\":" + obs.getValueNumeric() + "}";
		return "{\"resourceType\":\"Observation\",\"id\":\"" + obs.getUuid() + "\",\"code\":{\"coding\":[{\"code\":\"" + obs.getConcept().getUuid()
		        + "\"}]}," + value + "}";
	}

	private Encounter encounter(int patientId) {
		Patient patient = Context.getPatientService().getPatient(patientId);
		EncounterType type = Context.getEncounterService().getEncounterType("Sensitive visit");
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(type != null ? type
		        : Context.getEncounterService().saveEncounterType(new EncounterType("Sensitive visit", "For this test")));
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		Obs weight = obs(encounter, 5089);
		weight.setValueNumeric(50.0);
		encounter.addObs(weight);
		encounter.addObs(coded(encounter));
		Obs parent = obs(encounter, 23);
		parent.addGroupMember(coded(encounter));
		encounter.addObs(parent);
		return Context.getEncounterService().saveEncounter(encounter);
	}

	private static Obs coded(Encounter encounter) {
		Obs coded = obs(encounter, 21);
		coded.setValueCoded(Context.getConceptService().getConcept(7));
		return coded;
	}

	private static Obs obs(Encounter encounter, int concept) {
		return new Obs(encounter.getPatient(), Context.getConceptService().getConcept(concept), new Date(), encounter.getLocation());
	}

	private User as(String roleName, String... extra) throws Exception {
		Context.authenticate("admin", "test");
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		for (String name : new String[] { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_PATIENTS,
		        PrivilegeConstants.GET_VISITS, PrivilegeConstants.GET_CONCEPTS }) {
			role.addPrivilege(privilege(name));
		}
		for (String name : extra) { role.addPrivilege(privilege(name)); }
		role = Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Sensitive", null, "Value"));
		user.getPerson().setGender("F");
		user.setUsername("sensitive-" + System.nanoTime());
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(user.getUsername(), PASSWORD);
		return user;
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}
