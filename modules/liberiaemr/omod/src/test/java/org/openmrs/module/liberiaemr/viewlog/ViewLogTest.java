/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.viewlog;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import javax.servlet.Filter;
import javax.servlet.FilterChain;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Privilege;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.audit.AuditLogQuery;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.controller.ViewLogController;
import org.openmrs.module.liberiaemr.web.moduleaccess.BillingVisitFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.ClinicalResponseFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.NoStoreFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.OrderCareSettingFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilterTest;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveValueFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.module.liberiaemr.web.moduleaccess.ViewLogFilter;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.servlet.DispatcherServlet;

/** Who opened which record: what is written, when, and who may read it (LE-717). */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class ViewLogTest extends BaseModuleContextSensitiveTest {
	private static final String REST = "/ws/rest/v1/";
	private static final String FHIR = "/ws/fhir2/R4/";
	private static final String AUDITOR = "Get Audit Logs";
	private final ViewLogWriter writer = ViewLogWriter.get();
	private ViewLogStore store;
	private DispatcherServlet servlet;
	private Patient patient;
	private Encounter ordinary;
	private final Map<String, Encounter> restricted = new HashMap<>();
	private MockHttpSession browser = new MockHttpSession();

	@Before public void records() throws Exception {
		// Before any data: H2 commits when a table is created. As in liquibase.xml and in the auditlog module.
		sql("CREATE TABLE IF NOT EXISTS liberiaemr_view_log (view_log_id BIGINT AUTO_INCREMENT PRIMARY KEY, uuid CHAR(36) NOT NULL UNIQUE,"
		        + " user_id INT NOT NULL, patient_id INT NOT NULL, encounter_id INT, encounter_type_id INT, roles VARCHAR(500), location_id INT,"
		        + " facility_id INT, ways INT NOT NULL, answers INT NOT NULL, first_seen TIMESTAMP NOT NULL, last_seen TIMESTAMP NOT NULL)");
		sql("CREATE TABLE IF NOT EXISTS auditlog_audit_log (audit_log_id INT AUTO_INCREMENT PRIMARY KEY, type VARCHAR(512), identifier VARCHAR(255),"
		        + " action VARCHAR(50), user_id INT, serialized_data BLOB, date_created TIMESTAMP, openmrs_version VARCHAR(50),"
		        + " module_version VARCHAR(50), uuid CHAR(38), parent_auditlog_id INT)");
		sql("DELETE FROM liberiaemr_view_log");
		sql("DELETE FROM auditlog_audit_log");
		writer.forget();
		store = Context.getRegisteredComponent("liberiaemr.ViewLogStore", ViewLogStore.class);
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		patient = Context.getPatientService().getPatient(8);
		ordinary = encounter(Context.getEncounterService().saveEncounterType(new EncounterType("QA ward", "QA ward")));
		for (String[] type : new String[][] { { "hiv-care-visit", "Manage General Consultation" }, { "srh-visit", "Manage General Consultation" },
		        { "private-consultation", "Manage Private Consultation" } }) {
			EncounterType made = new EncounterType("QA " + type[0], "QA");
			made.setUuid(ContentUuids.get("var.encountertype." + type[0] + ".uuid"));
			Privilege view = Context.getUserService().getPrivilege(type[1]);
			made.setViewPrivilege(view != null ? view : Context.getUserService().savePrivilege(new Privilege(type[1], "QA")));
			restricted.put(type[0], encounter(Context.getEncounterService().saveEncounterType(made)));
		}
		Context.flushSession();
		servlet = PasswordChangeFilterTest.servlet(applicationContext);
	}

	@After public void forget() { writer.forget(); }

	private Encounter encounter(EncounterType type) {
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(type);
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		Obs answer = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
		answer.setValueNumeric(50.0);
		encounter.addObs(answer);
		return Context.getEncounterService().saveEncounter(encounter);
	}

	// --- what is written ---------------------------------------------------------------------------

	@Test public void oneLineForOneUserClientAndSitting() throws Exception {
		clinician();
		Context.getUserContext().setLocationId(1);
		for (String path : new String[] { "patient/" + patient.getUuid(), "visit?patient=" + patient.getUuid(), "encounter/" + ordinary.getUuid(),
		        "obs?patient=" + patient.getUuid(), "patient/" + patient.getUuid() + "/identifier" }) {
			MockHttpServletRequest request = request("GET", REST + path);
			request.addHeader("Disable-WWW-Authenticate", "true");
			MockHttpServletResponse answer = send(request, rest());
			assertEquals(path + answer.getContentAsString(), 200, answer.getStatus());
		}
		writer.write(store, true);
		List<Object[]> lines = lines("encounter_id IS NULL");
		assertEquals(1, lines.size());
		Object[] line = lines.get(0);
		assertEquals(Context.getAuthenticatedUser().getUserId(), line[0]);
		assertEquals(patient.getPatientId(), line[1]);
		assertEquals("Physician Assistant", line[3]);
		assertEquals(1, line[4]);
		assertEquals(ViewEvent.PAGE, line[5]);
		assertEquals(5, line[6]);

		// Later requests of the sitting bring the line up to date. Another client and another user have their own.
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		send(request("GET", REST + "patient/" + Context.getPatientService().getPatient(7).getUuid()), rest());
		clinician();
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		writer.write(store, true);
		lines = lines("encounter_id IS NULL");
		assertEquals(3, lines.size());
		assertEquals(ViewEvent.PAGE + ViewEvent.REST, lines.get(0)[5]);
		assertEquals(6, lines.get(0)[6]);
	}

	/** A change between two writes waits for the next minute, or for the end of the sitting or of the server. */
	@Test public void aLineIsNotWrittenForEachRequest() throws Exception {
		clinician();
		for (int i = 0; i < 2; i++) {
			send(request("GET", REST + "patient/" + patient.getUuid()), rest());
			writer.write(store, false);
			assertEquals(1, lines("1 = 1").get(0)[6]);
		}
		writer.write(store, true);
		assertEquals(2, lines("1 = 1").get(0)[6]);
	}

	@Test public void fhirAnExportAndTheOlderPages() throws Exception {
		clinician();
		send(request("GET", FHIR + "Observation?patient=" + patient.getUuid()), json("{\"resourceType\":\"Bundle\"}"));
		assertEquals(ViewEvent.FHIR, only()[5]);
		send(request("GET", FHIR + "Patient/" + patient.getUuid() + "/$everything"), json("{\"resourceType\":\"Bundle\"}"));
		assertEquals(ViewEvent.FHIR + ViewEvent.EXPORT, only()[5]);
		// Known from the answer only: the next page of a search, and a record of another module.
		writer.forget();
		sql("DELETE FROM liberiaemr_view_log");
		send(request("GET", FHIR + "?_getpages=5"), json("{\"subject\":{\"reference\":\"Patient/" + patient.getUuid() + "\"}}"));
		send(request("GET", REST + "bill/11111111-1111-4111-8111-111111111111"), json("{\"patient\":{\"uuid\":\"" + patient.getUuid() + "\"}}"));
		assertEquals(2, only()[6]);

		writer.forget();
		sql("DELETE FROM liberiaemr_view_log");
		String[] pages = { "/patientDashboard.form?patientId=8", "/admin/encounters/encounter.form?encounterId=" + ordinary.getId(),
		        "/module/htmlformentry/x.form?patient=" + patient.getUuid() };
		for (String page : pages) { send(request("GET", page), (req, res) -> res.getWriter().write("<html>")); }
		Object[] line = only();
		assertEquals(ViewEvent.OLDER, line[5]);
		assertEquals(pages.length, line[6]);
		send(request("GET", "/spa/app.js?patientId=7"), json(""));
		only();
	}

	@Test public void aSearchAWorkingListARefusalAndAVisitorWriteNothing() throws Exception {
		clinician();
		send(request("GET", REST + "patient?q=Oloo"), json("{\"results\":[{\"uuid\":\"" + patient.getUuid() + "\"}]}"));
		send(request("GET", REST + "queue-entry?service=11111111-1111-4111-8111-111111111111"), json("{\"uuid\":\"" + patient.getUuid() + "\"}"));
		send(request("GET", REST + "patient/" + patient.getUuid()), (req, res) -> ((MockHttpServletResponse) unwrapped(res)).setStatus(403));
		send(request("GET", REST + "concept/" + Context.getConceptService().getConcept(5089).getUuid()), rest());
		Context.logout();
		send(request("GET", REST + "patient/" + patient.getUuid()), json("{}"));
		ShippedRoles.signIn("Remote History Service", new HashSet<>(Collections.singleton("Get Patients")));
		send(request("GET", REST + "liberiaemr/remotehistory/" + patient.getUuid()), json("{}"));
		writer.write(store, true);
		assertEquals(0, lines("1 = 1").size());
	}

	/** Only the address that the audit log covers is left out, whatever other roles the account has. */
	@Test public void theAccountOfAFacilityIsLoggedEverywhereElse() throws Exception {
		ShippedRoles.signIn("Remote History Service", new HashSet<>(Collections.singleton("Get Patients")));
		User both = Context.getAuthenticatedUser();
		for (String path : new String[] { "patient/", "liberiaemr/remotehistory/local/" }) { send(request("GET", REST + path + patient.getUuid()), json("{}")); }
		assertEquals(2, only()[6]);
		clinician();
		send(request("GET", REST + "liberiaemr/remotehistory/" + patient.getUuid()), json("{}"));
		writer.write(store, true);
		assertEquals("somebody else, there too", 1, lines("user_id <> " + both.getUserId()).size());
	}

	/** A list of visits that names no client in its address. The reader of the plain lines cannot tell who has a restricted record. */
	@Test public void aListGivesNoPlainLineToAClientWithARestrictedRecord() throws Exception {
		clinician();
		String list = "{\"results\":[{\"patient\":{\"uuid\":\"" + patient.getUuid() + "\"},\"encounters\":[{\"uuid\":\"" + restricted.get("hiv-care-visit").getUuid()
		        + "\"}]},{\"patient\":{\"uuid\":\"" + Context.getPatientService().getPatient(7).getUuid() + "\"},\"encounters\":[{\"uuid\":\""
		        + ordinary.getUuid() + "\"}]}]}";
		send(request("GET", REST + "visit?includeInactive=false"), json(list));
		writer.write(store, true);
		assertEquals(0, lines("encounter_id IS NULL").size());
		assertEquals(1, lines("encounter_id IS NOT NULL").size());
		// Nor does it change the count of a line that is there.
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		send(request("GET", REST + "visit?includeInactive=false"), json(list));
		assertEquals(1, only()[6]);
	}

	/** The answer has concepts and values only. The records that they are from are found by the concepts. */
	@Test public void theResultsPageOpensTheRecordsWithAnAnswerToItsConcepts() throws Exception {
		Encounter hiv = restricted.get("hiv-care-visit");
		Obs other = new Obs(patient, Context.getConceptService().getConcept(5497), new Date(), hiv.getLocation());
		other.setValueNumeric(200.0);
		hiv.addObs(other);
		Context.getEncounterService().saveEncounter(hiv);
		Context.flushSession();
		clinician();
		String[] concepts = { Context.getConceptService().getConcept(5497).getUuid(), Context.getConceptService().getConcept(5089).getUuid(),
		        Context.getConceptService().getConcept(3).getUuid() };
		int[] records = { 1, 2, 0 };
		for (int i = 0; i < concepts.length; i++) {
			writer.forget();
			sql("DELETE FROM liberiaemr_view_log");
			tree(concepts[i], "");
			assertEquals(concepts[i], records[i], lines("encounter_id IS NOT NULL").size());
			assertEquals(1, lines("encounter_id IS NULL").size());
		}
		writer.forget();
		sql("DELETE FROM liberiaemr_view_log");
		tree(concepts[0], "&toDate=2001-01-01");
		tree(concepts[0], "&fromDate=" + java.time.LocalDate.now().plusDays(1));
		assertEquals("no value of those days", 0, lines("encounter_id IS NOT NULL").size());
		tree(concepts[0], "&fromDate=2001-01-01");
		assertEquals(1, lines("encounter_id = " + hiv.getId()).size());
		// Without the view privilege its values are not in the answer.
		ShippedRoles.signIn("QA laboratory", new HashSet<>(Arrays.asList("Get Patients", "Get Observations")));
		tree(concepts[0], "");
		assertEquals(0, lines("encounter_id IS NOT NULL AND user_id = " + Context.getAuthenticatedUser().getUserId()).size());
	}

	/** The resource itself, which needs the reference ranges of core 2.7, and the same answer with a set around it. */
	private void tree(String concept, String more) throws Exception {
		String address = REST + "obstree?patient=" + patient.getUuid() + "&concept=" + concept + more;
		if (Arrays.stream(Obs.class.getMethods()).anyMatch(method -> "getReferenceRange".equals(method.getName()))) {
			MockHttpServletResponse answer = send(request("GET", address), rest());
			assertEquals(answer.getContentAsString(), 200, answer.getStatus());
			assertTrue(answer.getContentAsString(), answer.getContentAsString().contains("\"conceptUuid\":\"" + concept + "\""));
		}
		send(request("GET", address), json("{\"display\":\"A set\",\"subSets\":[{\"conceptUuid\":\"" + concept + "\",\"obs\":[{\"value\":\"1\"}]}]}"));
		writer.write(store, true);
	}

	@Test public void anAnswerThatIsTooLongIsNotHeldAndIsCounted() throws Exception {
		clinician();
		byte[] part = new byte[1024 * 1024];
		Arrays.fill(part, (byte) ' ');
		long[] sent = { 0 };
		send(request("GET", REST + "patient/" + patient.getUuid()), (req, res) -> {
			for (int i = 0; i < 21; i++) { res.getOutputStream().write(part); }
			sent[0] = ((MockHttpServletResponse) unwrapped(res)).getContentAsByteArray().length;
		});
		assertFalse(writer.isWriting());
		List<String> told = new ArrayList<>();
		writer.write(failing(line -> false, told), true);
		assertEquals(Collections.singletonList("1"), told);
		assertEquals("the client is known from the address", 1, lines("1 = 1").size());
	}

	/** The user is the one the answer was made for, also when the request itself signed in, or signed out again. */
	@Test public void aUserWhoSignsInWithTheRequest() throws Exception {
		String name = clinician();
		Integer id = Context.getAuthenticatedUser().getUserId();
		Context.logout();
		MockHttpServletRequest request = request("GET", REST + "patient/" + patient.getUuid());
		request.addHeader("Authorization", "Basic "
		        + Base64.getEncoder().encodeToString((name + ":" + ShippedRoles.PASSWORD).getBytes(StandardCharsets.UTF_8)));
		FilterChain handled = rest();
		assertEquals(200, send(request, (req, res) -> new AuthorizationFilter().doFilter(req, res, (q, s) -> {
			handled.doFilter(q, s);
			Context.logout();
		})).getStatus());
		assertEquals(id, only()[0]);
	}

	// --- records of a module with its own view privilege --------------------------------------------

	@Test public void oneLineForEachRestrictedRecordThatARoleOpens() throws Exception {
		Visit visit = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		visit = Context.getVisitService().saveVisit(visit);
		for (Encounter encounter : restricted.values()) {
			visit.addEncounter(encounter);
			Context.getEncounterService().saveEncounter(encounter);
		}
		Context.flushSession();
		int opened = 0;
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			if ("Remote History Service".equals(role.getKey())) { continue; }
			ShippedRoles.signIn(role.getKey(), role.getValue());
			Set<Integer> may = new HashSet<>();
			for (Encounter encounter : restricted.values()) {
				if (Context.hasPrivilege(encounter.getEncounterType().getViewPrivilege().getPrivilege())) { may.add(encounter.getId()); }
				send(request("GET", REST + "encounter/" + encounter.getUuid()), rest());
				send(request("GET", FHIR + "Encounter/" + encounter.getUuid()), json("{\"id\":\"" + encounter.getUuid() + "\"}"));
			}
			send(request("GET", REST + "visit?patient=" + patient.getUuid() + "&v=custom:(uuid,encounters:(uuid,obs:(uuid,value)))"), rest());
			writer.write(store, true);
			Set<Integer> logged = new HashSet<>();
			for (Object[] line : lines("encounter_id IS NOT NULL AND user_id = " + Context.getAuthenticatedUser().getUserId())) {
				assertTrue("one line each", logged.add((Integer) line[2]));
			}
			assertEquals(role.getKey(), may, logged);
			opened += logged.size();
		}
		assertTrue(opened > 0);
	}

	@Test public void aRestrictedRecordIsFoundInEveryKindOfAnswer() throws Exception {
		Encounter hiv = restricted.get("hiv-care-visit");
		String obs = hiv.getAllObs().iterator().next().getUuid();
		String[] asked = { "encounter/" + hiv.getUuid() + "?v=custom:(obs:(value))", "obs/" + obs, "obs?patient=" + patient.getUuid() + "&v=full",
		        "encounter?patient=" + patient.getUuid() + "&v=custom:(encounterDatetime,obs:(value))" };
		for (String path : asked) {
			clinician();
			MockHttpServletResponse answer = send(request("GET", REST + path), rest());
			assertEquals(path + answer.getContentAsString(), 200, answer.getStatus());
			writer.write(store, true);
			assertEquals(path, 1, lines("encounter_id = " + hiv.getId() + " AND user_id = " + Context.getAuthenticatedUser().getUserId()).size());
		}
		clinician();
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream out = new GZIPOutputStream(packed)) { out.write(("{\"x\":\"Observation/" + obs + "\"}").getBytes(StandardCharsets.UTF_8)); }
		send(request("GET", REST + "somethingelse"), (req, res) -> res.getOutputStream().write(packed.toByteArray()));
		writer.write(store, true);
		assertEquals(1, lines("encounter_id = " + hiv.getId() + " AND user_id = " + Context.getAuthenticatedUser().getUserId()).size());
	}

	@Test public void aRepresentationWithoutUuids() {
		assertTrue(RecordNames.leavesOutUuid("(obs:(value))", true));
		assertTrue(RecordNames.leavesOutUuid("(uuid,encounters:(encounterDatetime,obs:(value)))", false));
		assertFalse(RecordNames.leavesOutUuid("(uuid,encounters:(uuid,obs:(value)))", false));
		assertFalse(RecordNames.leavesOutUuid("(encounterDatetime,encounterType:(display),uuid)", true));
		assertFalse(RecordNames.leavesOutUuid("(uuid,visitType:(display))", false));
		assertFalse(RecordNames.leavesOutUuid("ref", true));
	}

	// --- time, load and failures --------------------------------------------------------------------

	@Test public void aNewLineAfterAPauseAClockChangeOrAnotherRole() throws Exception {
		User user = Context.getAuthenticatedUser();
		long minute = TimeUnit.MINUTES.toNanos(1);
		ViewEvent start = event(user, 0, 0);
		at(start, start.nanos + 14 * minute, start.time + 14 * 60000);
		assertEquals(1, lines("1 = 1").size());
		at(start, start.nanos + 30 * minute, start.time + 30 * 60000);
		assertEquals("after a pause", 2, lines("1 = 1").size());
		at(start, start.nanos + 31 * minute, start.time - 3600000);
		assertEquals("the clock went back", 3, lines("1 = 1").size());
		at(start, start.nanos + 32 * minute, start.time + 86400000);
		assertEquals("the clock went ahead", 4, lines("1 = 1").size());
		ViewEvent elsewhere = new ViewEvent(user, 2, ViewEvent.REST).asked(Collections.singleton(patient.getUuid()));
		elsewhere.nanos = start.nanos + 33 * minute;
		elsewhere.time = start.time + 86400000 + 60000;
		writer.add(elsewhere);
		writer.write(store, true);
		assertEquals("another place", 5, lines("1 = 1").size());
		assertEquals(0, lines("last_seen < first_seen").size());
		set(ViewLogWriter.GP_SITTING_MINUTES, "60");
		at(elsewhere, elsewhere.nanos + 50 * minute, elsewhere.time + 50 * 60000);
		assertEquals("a longer setting, in the first place again", 6, lines("1 = 1").size());
		at(elsewhere, elsewhere.nanos + 100 * minute, elsewhere.time + 100 * 60000);
		assertEquals(6, lines("1 = 1").size());
		set(ViewLogWriter.GP_SITTING_MINUTES, "99999");
		at(elsewhere, elsewhere.nanos + 341 * minute, elsewhere.time + 341 * 60000);
		assertEquals("four hours at most", 7, lines("1 = 1").size());
	}

	private ViewEvent event(User user, long nanos, long time) {
		ViewEvent event = new ViewEvent(user, 1, ViewEvent.REST).asked(Collections.singleton(patient.getUuid()));
		if (nanos != 0) {
			event.nanos = nanos;
			event.time = time;
		}
		writer.add(event);
		writer.write(store, true);
		return event;
	}

	private void at(ViewEvent start, long nanos, long time) { event(start.user, nanos, time); }

	@Test public void manyRequestsAtOnceMakeOneLine() throws Exception {
		clinician();
		User user = Context.getAuthenticatedUser();
		CountDownLatch go = new CountDownLatch(1);
		List<Thread> threads = new ArrayList<>();
		for (int i = 0; i < 20; i++) {
			Thread thread = new Thread(() -> {
				try { go.await(); }
				catch (InterruptedException e) { return; }
				for (int j = 0; j < 50; j++) { writer.add(new ViewEvent(user, 1, ViewEvent.REST).asked(Collections.singleton(patient.getUuid()))); }
			});
			threads.add(thread);
			thread.start();
		}
		go.countDown();
		for (Thread thread : threads) { thread.join(); }
		assertEquals(1000, only()[6]);
	}

	/** The thread itself, with its own session: it writes soon, and what is left when the server stops. */
	@Test public void theThreadWritesAndStops() throws Exception {
		User admin = Context.getAuthenticatedUser();
		writer.start();
		try {
			writer.add(new ViewEvent(admin, null, ViewEvent.REST).asked(Collections.singleton(patient.getUuid())));
			for (int i = 0; i < 50 && lines("1 = 1").isEmpty(); i++) { Thread.sleep(100); }
			assertEquals(1, lines("1 = 1").size());
			writer.add(new ViewEvent(admin, null, ViewEvent.FHIR).asked(Collections.singleton(patient.getUuid())));
		}
		finally { writer.stop(); }
		assertEquals(2, lines("1 = 1").get(0)[6]);
		assertEquals(ViewEvent.REST + ViewEvent.FHIR, lines("1 = 1").get(0)[5]);
		assertTrue(writer.isWriting());
	}

	@Test public void aFailureLosesNothingAndIsTold() throws Exception {
		clinician();
		int[] refused = { 3 };
		List<String> told = new ArrayList<>();
		ViewLogStore failing = failing(line -> refused[0]-- > 0, told);
		MockHttpServletResponse answer = send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		assertEquals("the answer does not depend on the log", 200, answer.getStatus());
		for (int i = 0; i < 3; i++) {
			writer.write(failing, false);
			assertFalse(writer.isWriting());
			assertEquals(0, lines("1 = 1").size());
		}
		assertEquals("said once while it fails", Collections.singletonList("0"), told);
		writer.write(failing, false);
		assertTrue(writer.isWriting());
		assertEquals(1, lines("1 = 1").size());
		assertEquals(1, told.size());
	}

	@Test public void oneLineThatCannotBeWrittenDoesNotHoldUpTheOthers() throws Exception {
		clinician();
		List<String> told = new ArrayList<>();
		ViewLogStore failing = failing(line -> line.patient == 7, told);
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		send(request("GET", REST + "patient/" + Context.getPatientService().getPatient(7).getUuid()), rest());
		for (int i = 0; i < 4; i++) { writer.write(failing, false); }
		assertEquals(1, lines("patient_id = 8").size());
		assertEquals("what is missing is counted", Arrays.asList("0", "1"), told);
		assertTrue(writer.isWriting());
	}

	@Test public void oneAnswerThatCannotBeReadDoesNotHoldUpTheOthers() throws Exception {
		clinician();
		User user = Context.getAuthenticatedUser();
		List<String> told = new ArrayList<>();
		ViewLogStore failing = new ViewLogStore() {
			@Override public List<Opened> find(List<ViewEvent> events) {
				if (events.stream().anyMatch(event -> event.way == ViewEvent.FHIR)) { throw new IllegalStateException("QA"); }
				return super.find(events);
			}
			@Override public void tell(long count, Date since) { told.add(String.valueOf(count)); }
		};
		applicationContext.getAutowireCapableBeanFactory().autowireBean(failing);
		for (int way : new int[] { ViewEvent.REST, ViewEvent.FHIR, ViewEvent.PAGE }) {
			writer.add(new ViewEvent(user, 1, way).asked(Collections.singleton(patient.getUuid())));
		}
		for (int i = 0; i < 4; i++) { writer.write(failing, false); }
		List<Object[]> lines = lines("1 = 1");
		assertEquals(1, lines.size());
		assertEquals(2, lines.get(0)[6]);
		assertEquals(Arrays.asList("0", "1"), told);
		assertTrue(writer.isWriting());
	}

	/** The real message, to each super user and without a name of a client. */
	@Test public void theAdministratorsAreTold() {
		store.tell(3, new Date());
		Context.flushSession();
		Object[] alert = (Object[]) session().createNativeQuery("select text, (select count(*) from notification_alert_recipient r where r.alert_id = a.alert_id) "
		        + "from notification_alert a order by alert_id desc limit 1").list().get(0);
		assertTrue(alert[0].toString(), alert[0].toString().startsWith("The log of opened records misses 3 answers since"));
		assertTrue(((Number) alert[1]).intValue() > 0);
	}

	private ViewLogStore failing(java.util.function.Predicate<ViewLine> refuses, List<String> told) {
		ViewLogStore failing = new ViewLogStore() {
			@Override public void save(List<ViewLine> lines) {
				if (lines.stream().anyMatch(refuses)) { throw new IllegalStateException("QA"); }
				super.save(lines);
			}
			@Override public void tell(long count, Date since) { told.add(String.valueOf(count)); }
		};
		applicationContext.getAutowireCapableBeanFactory().autowireBean(failing);
		return failing;
	}

	// --- who reads it -------------------------------------------------------------------------------

	@Test public void aReaderSeesOnlyTheLinesThatTheirPrivilegesAllow() throws Exception {
		Context.authenticate("admin", "test");
		String all = request("GET", REST + "obs").getRequestURI();
		send(request("GET", REST + "obs?patient=" + patient.getUuid() + "&v=full"), rest());
		writer.write(store, true);
		assertEquals(all, 4, lines("1 = 1").size());

		ShippedRoles.signIn("QA auditor", new HashSet<>(Arrays.asList(AUDITOR)));
		Map<String, Object> page = search("{\"client\":\"" + patient.getUuid() + "\",\"limit\":1}");
		assertEquals("nothing tells of the others", false, page.get("hasMore"));
		List<?> results = (List<?>) page.get("results");
		assertEquals(1, results.size());
		Map<?, ?> line = (Map<?, ?>) results.get(0);
		assertNull(line.get("encounterUuid"));
		assertEquals(patient.getUuid(), line.get("patientUuid"));
		assertFalse("no total", page.containsKey("totalCount"));

		ShippedRoles.signIn("QA general auditor", new HashSet<>(Arrays.asList(AUDITOR, "Manage General Consultation")));
		assertEquals(3, ((List<?>) search("{}").get("results")).size());
		assertFalse(search("{}").toString().contains(restricted.get("private-consultation").getUuid()));
		ShippedRoles.signIn("QA private auditor", new HashSet<>(Arrays.asList(AUDITOR, "Manage Private Consultation")));
		String shown = search("{}").toString();
		assertTrue(shown, shown.contains(restricted.get("private-consultation").getUuid()) && shown.contains("module=PRIVATE_CONSULTATION"));
		assertFalse(shown.contains("hiv") || shown.contains("srh"));
		Context.authenticate("admin", "test");
		assertEquals(4, ((List<?>) search("{}").get("results")).size());
	}

	@Test public void theSearchByClientUserAndDay() throws Exception {
		clinician();
		String user = Context.getAuthenticatedUser().getUsername();
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		writer.write(store, true);
		Context.authenticate("admin", "test");
		String identifier = patient.getPatientIdentifier().getIdentifier();
		String today = java.time.LocalDate.now().toString();
		for (String found : new String[] { "{\"client\":\"" + identifier + "\"}", "{\"user\":\"" + user + "\"}",
		        "{\"from\":\"" + today + "\",\"to\":\"" + today + "\"}" }) {
			assertEquals(found, 1, ((List<?>) search(found).get("results")).size());
		}
		for (String none : new String[] { "{\"client\":\"nobody-such\"}", "{\"user\":\"nobody-such\"}", "{\"to\":\"2001-01-01\"}",
		        "{\"from\":\"" + java.time.LocalDate.now().plusDays(1) + "\"}", "{\"startIndex\":1}" }) {
			assertEquals(none, 0, ((List<?>) search(none).get("results")).size());
		}
		for (String wrong : new String[] { "{\"from\":\"yesterday\"}", "{\"limit\":\"x\"}" }) {
			assertEquals(wrong, 400, answer(wrong).getStatusCodeValue());
		}
		// Each look is in the audit log, with uuids in place of what was typed.
		List<?> looks = session().createNativeQuery("select identifier, serialized_data, user_id from auditlog_audit_log where type = '"
		        + ViewLogStore.READ_EVENT + "' order by audit_log_id").list();
		assertEquals(8, looks.size());
		Object[] first = (Object[]) looks.get(0);
		assertEquals(patient.getUuid(), first[0]);
		assertEquals(Context.getAuthenticatedUser().getUserId(), first[2]);
		for (Object look : looks) {
			String details = text(((Object[]) look)[1]);
			assertFalse(details, details.contains(identifier) || details.contains("nobody-such") || details.contains(user));
		}
	}

	/** What was opened before a merge is found under the client who is left, by uuid and by either number. */
	@Test public void theLinesOfAMergedRecordAreFound() throws Exception {
		Context.authenticate("admin", "test");
		Patient kept = Context.getPatientService().getPatient(7);
		Patient first = Context.getPatientService().getPatient(6);
		String old = patient.getPatientIdentifier().getIdentifier();
		send(request("GET", REST + "obs?patient=" + patient.getUuid() + "&v=full"), rest());
		writer.write(store, true);
		assertEquals(4, lines("patient_id = 8").size());
		Context.getPatientService().mergePatients(first, patient);
		Context.flushSession();
		Context.getPatientService().mergePatients(kept, first);
		Context.flushSession();
		sql("UPDATE patient_identifier SET voided = TRUE WHERE identifier = '" + old + "'");
		for (String client : new String[] { kept.getUuid(), old, patient.getUuid() }) {
			assertEquals(client, 4, ((List<?>) search("{\"client\":\"" + client + "\"}").get("results")).size());
		}
		assertEquals("not the other way round", 0, ((List<?>) search("{\"client\":\"" + Context.getPatientService().getPatient(2).getUuid() + "\"}").get("results")).size());
		ShippedRoles.signIn("QA auditor", new HashSet<>(Arrays.asList(AUDITOR)));
		assertEquals("without the restricted ones", 1, ((List<?>) search("{\"client\":\"" + kept.getUuid() + "\"}").get("results")).size());
	}

	@Test public void onlyAReaderOfTheAuditLogAndNobodyChangesIt() throws Exception {
		int refused = 0;
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			if (role.getValue().contains(AUDITOR)) { continue; }
			ShippedRoles.signIn(role.getKey(), role.getValue());
			assertEquals(role.getKey(), 403, answer("{}").getStatusCodeValue());
			refused++;
		}
		assertTrue(refused > 5);
		try {
			store.list(AuditLogQuery.parse(null, null, null, null, null, null, null, null), null);
			org.junit.Assert.fail("refused below the page as well");
		}
		catch (APIAuthenticationException expected) { }
		Context.authenticate("admin", "test");
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		String uuid = String.valueOf(lineUuid());
		for (String method : new String[] { "PUT", "DELETE", "POST", "PATCH", "GET" }) {
			for (String path : new String[] { "liberiaemr/viewlog", "liberiaemr/viewlog/" + uuid, "viewlog/" + uuid }) {
				MockHttpServletResponse answer = send(request(method, REST + path), rest());
				assertTrue(method + " " + path + " " + answer.getStatus() + answer.getContentAsString(), answer.getStatus() >= 400
				        || answer.getContentAsString().contains("an error page"));
			}
		}
		assertEquals(1, lines("1 = 1").size());
	}

	@Test public void whenTheAuditLogCannotBeWrittenNothingIsShown() throws Exception {
		Context.authenticate("admin", "test");
		ViewLogStore silent = new ViewLogStore();
		ReflectionTestUtils.setField(silent, "sessionFactory", ReflectionTestUtils.getField(target(store), "sessionFactory"));
		ReflectionTestUtils.setField(silent, "audit", new org.openmrs.module.liberiaemr.audit.AuditLogWriter() {
			@Override public void record(String type, String identifier, User user, Map<String, Object> details, Date when) {
				throw new IllegalStateException("QA");
			}
		});
		ViewLogController controller = new ViewLogController();
		ReflectionTestUtils.setField(controller, "store", silent);
		assertEquals(503, controller.search(new HashMap<>()).getStatusCodeValue());
	}

	// --- clean-up -----------------------------------------------------------------------------------

	@Test public void theCleanUpIsOffUntilItIsSetAndIsLogged() throws Exception {
		clinician();
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		writer.write(store, true);
		sql("UPDATE liberiaemr_view_log SET first_seen = '2020-01-01 10:00:00', last_seen = '2020-01-01 10:05:00'");
		writer.forget();
		send(request("GET", REST + "patient/" + patient.getUuid()), rest());
		writer.write(store, true);
		for (String off : new String[] { "", "0", "-3", "x" }) {
			set(ViewLogStore.GP_RETENTION_DAYS, off);
			assertEquals(off, 0, ViewLogCleanupTask.run(store, new Date()));
			assertEquals(2, lines("1 = 1").size());
		}
		for (String days : new String[] { "1", "89" }) {
			set(ViewLogStore.GP_RETENTION_DAYS, days);
			assertEquals(days, 0, ViewLogCleanupTask.run(store, new Date()));
			assertEquals("three months at least", 2, lines("1 = 1").size());
		}
		set(ViewLogStore.GP_RETENTION_DAYS, "365");
		assertEquals("a clock that is years ahead removes nothing", 0, ViewLogCleanupTask.run(store, new Date(System.currentTimeMillis() + 3650L * 86400000)));
		assertEquals(1, ViewLogCleanupTask.run(store, new Date()));
		assertEquals(1, lines("1 = 1").size());
		Object details = session().createNativeQuery("select serialized_data from auditlog_audit_log where type = '" + ViewLogStore.CLEANUP_EVENT
		        + "' order by audit_log_id desc limit 1").list().get(0);
		assertTrue(text(details), text(details).contains("\"retentionDays\":365"));
	}

	// ---------------------------------------------------------------------------------------------------

	private static String text(Object blob) throws Exception {
		if (blob instanceof byte[]) { return new String((byte[]) blob, StandardCharsets.UTF_8); }
		java.sql.Blob data = (java.sql.Blob) blob;
		return new String(data.getBytes(1, (int) data.length()), StandardCharsets.UTF_8);
	}

	private static Object target(Object bean) throws Exception {
		return bean instanceof org.springframework.aop.framework.Advised ? ((org.springframework.aop.framework.Advised) bean).getTargetSource().getTarget() : bean;
	}

	private static String clinician() throws Exception {
		Set<String> privileges = new HashSet<>(ShippedRoles.all().get("Physician Assistant"));
		privileges.addAll(Arrays.asList("Get Patients", "Get Encounters", "Get Observations", "Get Visits", "Get People", "Get Patient Identifiers"));
		return ShippedRoles.signIn("Physician Assistant", privileges);
	}

	private Object lineUuid() {
		writer.write(store, true);
		return session().createNativeQuery("select uuid from liberiaemr_view_log").list().get(0);
	}

	/** user, client, encounter, roles, location, ways, answers */
	private static List<Object[]> lines(String where) {
		@SuppressWarnings("unchecked")
		List<Object[]> lines = session().createNativeQuery("select user_id, patient_id, encounter_id, roles, location_id, ways, answers from liberiaemr_view_log where "
		        + where + " order by view_log_id").list();
		return lines;
	}

	private Object[] only() {
		writer.write(store, true);
		List<Object[]> lines = lines("encounter_id IS NULL");
		assertEquals(1, lines.size());
		return lines.get(0);
	}

	private ResponseEntity<Map<String, Object>> answer(String body) throws Exception {
		ViewLogController controller = new ViewLogController();
		ReflectionTestUtils.setField(controller, "store", store);
		@SuppressWarnings("unchecked")
		Map<String, Object> sent = new com.fasterxml.jackson.databind.ObjectMapper().readValue(body, Map.class);
		return controller.search(sent);
	}

	private Map<String, Object> search(String body) throws Exception {
		ResponseEntity<Map<String, Object>> answer = answer(body);
		assertEquals(String.valueOf(answer.getBody()), 200, answer.getStatusCodeValue());
		return answer.getBody();
	}

	private static void set(String property, String value) {
		Context.addProxyPrivilege("Manage Global Properties");
		Context.addProxyPrivilege("Get Global Properties");
		try {
			Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
			Context.flushSession();
		}
		finally {
			Context.removeProxyPrivilege("Manage Global Properties");
			Context.removeProxyPrivilege("Get Global Properties");
		}
	}

	private static org.hibernate.Session session() {
		return Context.getRegisteredComponents(org.hibernate.SessionFactory.class).get(0).getCurrentSession();
	}

	private static void sql(String sql) { session().createNativeQuery(sql).executeUpdate(); }

	private FilterChain rest() { return (req, res) -> servlet.service(req, res); }

	private static FilterChain json(String body) {
		return (req, res) -> {
			res.setContentType("application/json");
			res.getWriter().write(body);
		};
	}

	private static Object unwrapped(Object response) {
		Object found = response;
		while (found instanceof javax.servlet.http.HttpServletResponseWrapper) { found = ((javax.servlet.http.HttpServletResponseWrapper) found).getResponse(); }
		return found;
	}

	private MockHttpServletRequest request(String method, String pathAndQuery) throws Exception {
		String[] parts = pathAndQuery.split("\\?", 2);
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + parts[0]);
		request.setContextPath("/openmrs");
		request.setServletPath(parts[0]);
		if (parts[0].startsWith("/ws/")) {
			request.setServletPath("/ws");
			request.setPathInfo(parts[0].substring(3));
		}
		request.setSession(browser);
		request.setRequestedSessionId(browser.getId());
		request.setRequestedSessionIdValid(true);
		if (parts.length > 1) {
			request.setQueryString(parts[1]);
			for (String parameter : parts[1].split("&")) {
				String[] pair = parameter.split("=", 2);
				request.addParameter(pair[0], pair[1]);
			}
		}
		return request;
	}

	/** Through the filters of this module, in the order of config.xml. */
	private static MockHttpServletResponse send(MockHttpServletRequest request, FilterChain handled) throws Exception {
		FilterChain chain = handled;
		Filter[] filters = { new NoStoreFilter(), new PasswordChangeFilter(), new ViewLogFilter(), new SensitiveValueFilter(), new ClinicalResponseFilter(),
		        new OrderCareSettingFilter(), new BillingVisitFilter() };
		for (int i = filters.length - 1; i >= 0; i--) {
			Filter filter = filters[i];
			filter.init(new MockFilterConfig());
			FilterChain next = chain;
			chain = (req, res) -> filter.doFilter(req, res, next);
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		chain.doFilter(request, response);
		return response;
	}
}
