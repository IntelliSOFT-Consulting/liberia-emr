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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.SessionFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptAnswer;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Visit;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.imaging.Imaging;
import org.openmrs.module.liberiaemr.imaging.ImagingRefused;
import org.openmrs.module.liberiaemr.imaging.ImagingRefused.Kind;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** Imaging requests and reports (LE-716). Patient 7 is a woman with an open visit. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class ImagingTest extends BaseModuleContextSensitiveTest {
	private static final long HOUR = 3600000L;
	private static final Set<String> WRITE = new HashSet<>(Arrays.asList("Clinician", "Physician Assistant"));
	private static final Set<String> READ = new HashSet<>(Arrays.asList("Nurse", "Facility in-charge", "Systems Administrator"));
	private static final String GENERAL = "(Privilege Level|Application|Organizational): .*";

	private final Date now = new Date(System.currentTimeMillis() / 1000 * 1000);
	private final MockHttpServletRequest http = new MockHttpServletRequest();
	private final Map<String, String> made = new HashMap<>();
	private ImagingController controller;
	private InstanceRole instance = InstanceRole.FACILITY;
	private Patient patient;
	private Visit visit;

	@Before public void client() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		ownTransaction(false);
		controller = new ImagingController() {
			@Override
			protected InstanceRole instanceRole() { return instance; }
		};
		controller.setImaging(Context.getRegisteredComponents(Imaging.class).get(0));
		EncounterType type = new EncounterType("imaging", "imaging");
		type.setUuid(ContentUuids.get("var.encountertype.imaging.uuid"));
		Context.getEncounterService().saveEncounterType(type);
		for (String text : new String[] { "clinical-question", "reason", "findings", "conclusion", "limits", "reporter", "film-place" }) {
			concept("imaging." + text, "Text");
		}
		Concept wrist = concept("wrist", "N/A");
		Concept chest = concept("chest", "N/A");
		Concept scan = concept("scan", "N/A");
		Concept other = concept("imaging.x-ray-other", "N/A");
		concept("imaging.examination", "Coded", chest, wrist, scan, other, concept("imaging.ultrasound-other", "N/A"));
		concept("imaging.x-ray-set", "N/A").addSetMember(chest);
		Context.getConceptService().getConceptByUuid(made.get("imaging.x-ray-set")).addSetMember(wrist);
		Context.getConceptService().getConceptByUuid(made.get("imaging.x-ray-set")).addSetMember(other);
		concept("imaging.sided-set", "N/A").addSetMember(wrist);
		concept("imaging.side", "Coded", concept("left", "N/A"), concept("right", "N/A"), concept("imaging.both-sides", "N/A"));
		concept("imaging.urgency", "Coded", concept("ciel.queue-emergency", "N/A"), concept("national.queue-routine", "N/A"));
		concept("imaging.pregnancy", "Coded", concept("possible", "N/A"), concept("no", "N/A"));
		concept("imaging.outcome", "Coded", concept("imaging.done", "N/A"), concept("imaging.not-done", "N/A"), concept("imaging.cancelled", "N/A"));
		concept("imaging.result", "N/A");
		patient = Context.getPatientService().getPatient(7);
		patient.setGender("F");
		visit = visit(patient);
		Context.flushSession();
	}

	@After public void asOnAServer() throws Exception { ownTransaction(true); }

	// --- requests ---------------------------------------------------------------------------------

	@Test public void aRequestHoldsWhatWasAskedAndNothingIsWorkedOut() throws Exception {
		signIn("Physician Assistant");
		Map<String, Object> row = requested(ask("chest"));
		assertEquals("REQUESTED", row.get("status"));
		assertEquals("ROUTINE", row.get("urgency"));
		assertEquals("QA chest", display(row.get("examination")));
		assertEquals("Is there a fracture?", row.get("question"));
		assertEquals("QA possible", display(row.get("pregnancy")));
		assertEquals("Shipped Role", row.get("requestedBy"));
		assertEquals(Collections.singletonList(row), page().get("requests"));
		assertNull(row.get("result"));
	}

	@Test public void theSideThePregnancyQuestionAndTheRestAreRequiredWhereTheyBelong() throws Exception {
		signIn("Clinician");
		for (String part : new String[] { "examination", "question", "urgency", "pregnancy", "side" }) {
			Map<String, Object> ask = ask("wrist");
			ask.put("side", made.get("left"));
			ask.put(part, " ");
			refused(Kind.INVALID, () -> requested(ask));
		}
		Map<String, Object> long1 = ask("chest");
		long1.put("question", String.join("", Collections.nCopies(5001, "x")));
		refused(Kind.INVALID, () -> requested(long1));
		// An ultrasound asks neither, and keeps neither.
		Map<String, Object> scan = ask("scan");
		scan.put("side", made.get("left"));
		Map<String, Object> row = requested(scan);
		assertNull(row.get("pregnancy"));
		assertNull(row.get("side"));
		asAdmin();
		Patient man = Context.getPatientService().getPatient(2);
		man.setGender("M");
		visit(man);
		signIn("Clinician");
		Map<String, Object> ask = ask("chest");
		ask.remove("pregnancy");
		assertNull(controller.request(man.getUuid(), ask, http).getBody().get("pregnancy"));
		assertEquals(false, controller.ofClient(man.getUuid(), http).get("asksPregnancy"));
	}

	@Test public void theSameExaminationIsNotRequestedTwiceWhileItWaits() throws Exception {
		signIn("Clinician");
		Map<String, Object> left = ask("wrist");
		left.put("side", made.get("left"));
		String first = (String) requested(left).get("uuid");
		refused(Kind.CLOSED, () -> requested(left));
		Map<String, Object> right = new HashMap<>(left);
		right.put("side", made.get("right"));
		requested(right);
		result(first, outcome("CANCELLED", null, "reason", "Wrong client"));
		requested(left);
	}

	@Test public void anotherPartIsTheSameOnlyWithTheSameQuestion() throws Exception {
		signIn("Clinician");
		for (String other : new String[] { "imaging.x-ray-other", "imaging.ultrasound-other" }) {
			Map<String, Object> jaw = ask(other);
			jaw.put("question", "Jaw: fracture?");
			requested(jaw);
			Map<String, Object> rib = ask(other);
			rib.put("question", "Ribs: fracture?");
			requested(rib);
			jaw.put("question", "  Jaw: fracture? ");
			refused(Kind.CLOSED, () -> requested(jaw));
		}
		// Elsewhere another question does not make it another examination.
		requested(ask("chest"));
		Map<String, Object> again = ask("chest");
		again.put("question", "Other words");
		refused(Kind.CLOSED, () -> requested(again));
	}

	@Test public void bothSidesIncludeEachSide() throws Exception {
		signIn("Clinician");
		for (String[] pair : new String[][] { { "left", "imaging.both-sides" }, { "imaging.both-sides", "right" } }) {
			Map<String, Object> first = ask("wrist");
			first.put("side", made.get(pair[0]));
			Map<String, Object> second = ask("wrist");
			second.put("side", made.get(pair[1]));
			String uuid = (String) requested(first).get("uuid");
			refused(Kind.CLOSED, () -> requested(second));
			result(uuid, outcome("CANCELLED", null, "reason", "Other side"));
		}
	}

	@Test public void aHiddenRequestInTheWayIsSaidAndNotNamed() throws Exception {
		signIn("Clinician");
		requested(ask("chest"));
		asAdmin();
		hide("{\"questions\":[],\"answers\":[\"" + made.get("chest") + "\"]}");
		signIn("Clinician");
		try { requested(ask("chest")); fail("twice"); }
		catch (ImagingRefused e) {
			assertEquals(Kind.CLOSED, e.getKind());
			assertTrue(e.getMessage(), e.getMessage().contains("Show the hidden values first"));
			assertFalse(e.getMessage().contains("chest"));
		}
	}

	@Test public void aRequestNeedsAVisit() throws Exception {
		for (Visit open : Context.getVisitService().getActiveVisitsByPatient(patient)) { Context.getVisitService().endVisit(open, new Date()); }
		signIn("Clinician");
		assertEquals(false, page().get("hasVisit"));
		refused(Kind.CLOSED, () -> requested(ask("chest")));
	}

	// --- results ----------------------------------------------------------------------------------

	@Test public void doneThenReportedThenCorrectedKeepsEachVersion() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		Map<String, Object> done = result(uuid, outcome("DONE", null, "time", iso(ago(HOUR)), "filmPlace", "Shelf 2"));
		assertEquals("DONE", done.get("status"));
		Map<String, Object> reported = result(uuid, report(done));
		assertEquals("REPORTED", reported.get("status"));
		Map<?, ?> said = (Map<?, ?>) reported.get("result");
		assertEquals("Clear", said.get("findings"));
		assertEquals("No fracture", said.get("conclusion"));
		assertEquals("Rotated", said.get("limits"));
		assertEquals("QA Reader", said.get("reporter"));
		assertEquals(iso(ago(HOUR)), said.get("time"));
		assertEquals(iso(ago(HOUR / 2)), said.get("reportedAt"));

		signIn("Physician Assistant");
		Map<String, Object> fixed = report(reported);
		fixed.put("conclusion", "Fracture of the third rib");
		refused(Kind.INVALID, () -> result(uuid, fixed));
		fixed.put("why", "Read again");
		result(uuid, fixed);
		Context.flushSession();
		Context.clearSession();
		Map<String, Object> row = only();
		assertEquals("Fracture of the third rib", ((Map<?, ?>) row.get("result")).get("conclusion"));
		List<?> earlier = (List<?>) row.get("earlier");
		assertEquals(2, earlier.size());
		assertEquals("No fracture", ((Map<?, ?>) earlier.get(0)).get("conclusion"));
		assertEquals("Read again", ((Map<?, ?>) earlier.get(0)).get("why"));
		assertNotNull(((Map<?, ?>) earlier.get(0)).get("changedAt"));
		assertEquals("Shelf 2", ((Map<?, ?>) earlier.get(1)).get("filmPlace"));
		// A report written for the wrong client is taken back, and stays among the earlier versions.
		Map<String, Object> back = outcome("NOT_DONE", row, "reason", "The report was of another client");
		back.put("why", "Wrong client");
		assertEquals("NOT_DONE", result(uuid, back).get("status"));
		assertEquals(3, ((List<?>) only().get("earlier")).size());
	}

	@Test public void theFirstReportNeedsAReasonOnlyWhenItChangesTheTimeOfTheExamination() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		Map<String, Object> done = result(uuid, outcome("DONE", null, "time", iso(ago(2 * HOUR))));
		Map<String, Object> report = report(done);
		refused(Kind.INVALID, () -> result(uuid, report));
		report.put("why", "The clock was wrong");
		Map<?, ?> earlier = (Map<?, ?>) ((List<?>) result(uuid, report).get("earlier")).get(0);
		assertEquals("The clock was wrong", earlier.get("why"));
		assertEquals(iso(ago(2 * HOUR)), earlier.get("time"));
	}

	@Test public void aReportIsWholeAndItsTimesAreInOrder() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		for (String part : new String[] { "time", "findings", "conclusion", "reporter", "reportedAt" }) {
			Map<String, Object> report = report(null);
			report.remove(part);
			refused(Kind.INVALID, () -> result(uuid, report));
		}
		String[][] wrong = { { "time", iso(ago(-HOUR)) }, { "time", iso(ago(100 * HOUR)) }, { "reportedAt", iso(ago(2 * HOUR)) },
		        { "reportedAt", iso(ago(-HOUR)) }, { "outcome", "READ" } };
		for (String[] one : wrong) {
			Map<String, Object> report = report(null);
			report.put(one[0], one[1]);
			refused(Kind.INVALID, () -> result(uuid, report));
		}
		refused(Kind.INVALID, () -> result(uuid, outcome("NOT_DONE", null)));
		refused(Kind.INVALID, () -> result(uuid, outcome("CANCELLED", null)));
		refused(Kind.UNKNOWN, () -> result("nothing", report(null)));
		Map<String, Object> limits = report(null);
		limits.remove("limits");
		assertEquals("REPORTED", result(uuid, limits).get("status"));
	}

	@Test public void whoeverDidNotSeeTheLastResultReplacesNothing() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		Map<String, Object> first = result(uuid, report(null));
		refused(Kind.CLOSED, () -> result(uuid, report(null)));
		refused(Kind.CLOSED, () -> result(uuid, outcome("CANCELLED", first, "reason", "Late")));
		String other = (String) requested(ask("scan")).get("uuid");
		Map<String, Object> cancelled = result(other, outcome("CANCELLED", null, "reason", "Not needed"));
		refused(Kind.CLOSED, () -> result(other, report(cancelled)));
	}

	// --- the work list ----------------------------------------------------------------------------

	@Test public void theWorkListHasEveryOpenRequestEmergenciesFirstThenTheOldest() throws Exception {
		signIn("Clinician");
		String old = (String) requested(ask("chest")).get("uuid");
		String done = (String) requested(ask("scan")).get("uuid");
		Map<String, Object> urgent = ask("wrist");
		urgent.put("side", made.get("left"));
		urgent.put("urgency", made.get("ciel.queue-emergency"));
		String emergency = (String) requested(urgent).get("uuid");
		Map<String, Object> waits = result(done, outcome("DONE", null, "time", iso(ago(HOUR))));
		assertEquals(Arrays.asList(emergency, old, done), open());
		Map<?, ?> row = (Map<?, ?>) ((List<?>) controller.open(http).get("results")).get(0);
		assertEquals("EMERGENCY", row.get("urgency"));
		assertEquals("QA possible", display(row.get("pregnancy")));
		assertEquals(patient.getUuid(), row.get("patientUuid"));
		assertEquals(patient.getPatientIdentifier().getIdentifier(), row.get("identifier"));
		assertFalse(row.containsKey("question") || row.containsKey("result"));
		result(done, report(waits));
		result(old, outcome("NOT_DONE", null, "reason", "The machine is broken"));
		result(emergency, outcome("CANCELLED", null, "reason", "Referred"));
		assertEquals(old + " " + done + " " + emergency, Collections.emptyList(), open());
	}

	// --- who, other ways in, hidden values --------------------------------------------------------

	@Test public void eachShippedRoleWritesReadsOrIsRefused() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		Map<String, Set<String>> roles = ShippedRoles.all();
		assertTrue(roles.keySet().containsAll(WRITE) && roles.keySet().containsAll(READ));
		for (Map.Entry<String, Set<String>> role : roles.entrySet()) {
			String name = role.getKey();
			boolean writes = WRITE.contains(name);
			ShippedRoles.signIn(name, role.getValue());
			if (writes || READ.contains(name) || name.matches(GENERAL)) {
				try {
					assertEquals(name, writes, page().get("mayRequest"));
					assertEquals(name, writes, page().get("mayReport"));
				}
				catch (ImagingRefused e) { assertTrue(name, name.matches(GENERAL)); }
			} else {
				refused(Kind.FORBIDDEN, this::page);
				refused(Kind.FORBIDDEN, () -> controller.open(http));
			}
			if (writes) {
				Map<String, Object> mine = requested(ask("scan"));
				result((String) mine.get("uuid"), correction(result((String) mine.get("uuid"), report(null))));
			} else {
				refused(Kind.FORBIDDEN, () -> requested(ask("scan")));
				refused(Kind.FORBIDDEN, () -> result(uuid, report(null)));
				refused(Kind.FORBIDDEN, () -> result(uuid, outcome("CANCELLED", null, "reason", "No")));
			}
		}
	}

	@Test public void requestingAndReportingAreTwoPrivileges() throws Exception {
		Set<String> asks = new HashSet<>(ShippedRoles.all().get("Nurse"));
		Set<String> reports = new HashSet<>(asks);
		asks.add("Request Imaging");
		reports.add("Report Imaging");
		ShippedRoles.signIn("Nurse", asks);
		String uuid = (String) requested(ask("chest")).get("uuid");
		refused(Kind.FORBIDDEN, () -> result(uuid, report(null)));
		ShippedRoles.signIn("Nurse", reports);
		refused(Kind.FORBIDDEN, () -> requested(ask("scan")));
		refused(Kind.FORBIDDEN, () -> result(uuid, outcome("CANCELLED", null, "reason", "No")));
		assertEquals("REPORTED", result(uuid, correction(result(uuid, report(null)))).get("status"));
	}

	@Test public void nothingElseWritesARequestOrAReport() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		result(uuid, report(null));
		asAdmin();
		Encounter saved = Context.getEncounterService().getEncounterByUuid(uuid);
		Obs answer = saved.getAllObs().iterator().next();
		for (Runnable way : Arrays.<Runnable> asList(() -> Context.getEncounterService().saveEncounter(saved),
		    () -> Context.getEncounterService().voidEncounter(saved, "test"), () -> Context.getObsService().saveObs(answer, "test"),
		    () -> Context.getObsService().voidObs(answer, "test"))) {
			try { way.run(); fail("written"); }
			catch (ContextAuthenticationException e) { assertTrue(e.getMessage().contains("Imaging page only")); }
		}
	}

	@Test public void mergingTwoRecordsOfAClientKeepsTheReportAndItsVersions() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		result(uuid, correction(result(uuid, report(null))));
		asAdmin();
		Patient kept = Context.getPatientService().getPatient(8);
		Map<String, Object> before = only();
		Context.getPatientService().mergePatients(kept, patient);
		Context.flushSession();
		Context.clearSession();
		Map<?, ?> after = (Map<?, ?>) ((List<?>) controller.ofClient(kept.getUuid(), http).get("requests")).get(0);
		for (String part : new String[] { "uuid", "status", "question", "pregnancy", "earlier", "requestedBy" }) {
			assertEquals(part, before.get(part), after.get(part));
		}
		Map<?, ?> was = (Map<?, ?>) before.get("result");
		Map<?, ?> is = (Map<?, ?>) after.get("result");
		for (Object part : was.keySet()) { if (!"uuid".equals(part)) { assertEquals(part + "", was.get(part), is.get(part)); } }
	}

	/** The list of clients is read by whoever works in the merge. The clients are held before anyone but the lock reads it. */
	@Test public void aMergeHoldsTheClientsBeforeItReadsAnything() throws Exception {
		asAdmin();
		List<Boolean> held = new ArrayList<>();
		List<Patient> away = new ArrayList<Patient>(Collections.singletonList(patient)) {
			@Override
			public Iterator<Patient> iterator() {
				held.add(isHeld(7) && isHeld(8));
				return super.iterator();
			}
		};
		Context.getPatientService().mergePatients(Context.getPatientService().getPatient(8), away);
		assertTrue(held.size() > 2);
		assertEquals(Collections.nCopies(held.size() - 1, true), held.subList(1, held.size()));
	}

	/** REST deletes the visits of the client first, and then the client. */
	@Test public void onlyASuperUserDeletesAClientWithRequestsOverRestAndCanBringThemBack() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		result(uuid, report(null));
		asAdmin();
		Map<String, Object> before = only();
		signIn("Privilege Level: Full");
		assertEquals(400, delete());
		Context.clearSession();
		assertFalse(Context.getPatientService().getPatient(7).getVoided());
		assertFalse(Context.getEncounterService().getEncounterByUuid(uuid).getVoided());
		asAdmin();
		assertEquals(before, only());
		assertEquals(204, delete());
		Context.clearSession();
		assertTrue(Context.getPatientService().getPatient(7).getVoided());
		assertTrue(Context.getEncounterService().getEncounterByUuid(uuid).getVoided());
		assertEquals(Collections.emptyList(), open());
		Context.getPatientService().unvoidPatient(Context.getPatientService().getPatient(7));
		Visit deleted = Context.getVisitService().getVisitByUuid(visit.getUuid());
		if (deleted.getVoided()) { Context.getVisitService().unvoidVisit(deleted); }
		Context.flushSession();
		Context.clearSession();
		assertEquals(before, only());
	}

	@Test public void hiddenValuesShowNothingAndTakeNoResult() throws Exception {
		signIn("Clinician");
		String uuid = (String) requested(ask("chest")).get("uuid");
		asAdmin();
		hide("{\"questions\":[],\"answers\":[\"" + made.get("scan") + "\"]}");
		signIn("Clinician");
		assertNull(only().get("hidden"));
		asAdmin();
		hide("{\"questions\":[],\"answers\":[\"" + made.get("chest") + "\"]}");
		signIn("Clinician");
		assertEquals(new HashSet<>(Arrays.asList("uuid", "requestedAt", "requestedBy", "status", "urgency", "hidden")), only().keySet());
		assertEquals(Collections.singletonList(uuid), open());
		refused(Kind.FORBIDDEN, () -> result(uuid, report(null)));
	}

	@Test public void centralReadsAndRecordsNothing() throws Exception {
		signIn("Clinician");
		instance = InstanceRole.CENTRAL;
		assertEquals(false, page().get("mayRequest"));
		assertEquals(Collections.singletonMap("available", false), controller.open(http));
		assertEquals(403, controller.request(patient.getUuid(), ask("chest"), http).getStatusCodeValue());
		assertEquals(403, controller.result(patient.getUuid(), "x", report(null), http).getStatusCodeValue());
	}

	@Test public void itIsSavedInATransactionOfItsOwn() throws Exception {
		signIn("Clinician");
		ownTransaction(true);
		try { requested(ask("chest")); fail("inside the transaction of the test"); }
		catch (IllegalStateException e) { assertTrue(e.getMessage().contains("transaction")); }
	}

	// --- helpers ----------------------------------------------------------------------------------

	private Map<String, Object> ask(String examination) {
		Map<String, Object> ask = new HashMap<>();
		ask.put("examination", made.get(examination));
		ask.put("question", " Is there a fracture? ");
		ask.put("urgency", made.get("national.queue-routine"));
		ask.put("pregnancy", made.get("possible"));
		return ask;
	}

	/** {@code seen} is the request as the page showed it last. */
	private static Map<String, Object> outcome(String outcome, Map<String, Object> seen, String... parts) {
		Map<String, Object> body = new HashMap<>();
		body.put("outcome", outcome);
		if (seen != null) { body.put("seen", ((Map<?, ?>) seen.get("result")).get("uuid")); }
		for (int i = 0; i < parts.length; i += 2) { body.put(parts[i], parts[i + 1]); }
		return body;
	}

	private Map<String, Object> report(Map<String, Object> seen) {
		return outcome("DONE", seen, "time", iso(ago(HOUR)), "findings", "Clear", "conclusion", "No fracture", "limits", "Rotated",
		    "reporter", "QA Reader", "reportedAt", iso(ago(HOUR / 2)));
	}

	private Map<String, Object> correction(Map<String, Object> seen) {
		Map<String, Object> report = report(seen);
		report.put("why", "Read again");
		return report;
	}

	private Map<String, Object> requested(Map<String, Object> ask) { return controller.request(patient.getUuid(), ask, http).getBody(); }

	private Map<String, Object> result(String request, Map<String, Object> body) {
		return controller.result(patient.getUuid(), request, body, http).getBody();
	}

	private Map<String, Object> page() { return controller.ofClient(patient.getUuid(), http); }

	@SuppressWarnings("unchecked")
	private Map<String, Object> only() {
		List<?> requests = (List<?>) page().get("requests");
		assertEquals(1, requests.size());
		return (Map<String, Object>) requests.get(0);
	}

	private List<Object> open() {
		List<Object> uuids = new ArrayList<>();
		for (Object row : (List<?>) controller.open(http).get("results")) { uuids.add(((Map<?, ?>) row).get("uuid")); }
		return uuids;
	}

	private static void refused(Kind kind, Runnable action) {
		try { action.run(); }
		catch (ImagingRefused e) {
			assertEquals(e.getMessage(), kind, e.getKind());
			return;
		}
		throw new AssertionError("Expected " + kind);
	}

	/** Through the resource of the REST module, and its answer to an error. */
	private int delete() throws Exception {
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		MockHttpServletRequest asked = new MockHttpServletRequest("DELETE", "/openmrs/ws/rest/v1/patient/" + patient.getUuid());
		MockHttpServletResponse response = new MockHttpServletResponse();
		try { rest.delete("patient", patient.getUuid(), "test", asked, response); }
		// The pinned REST module answers this exception with 400. The older one that the tests can run with has no such rule.
		catch (ValidationException e) { return 400; }
		catch (Exception e) { rest.handleException(e, asked, response); }
		Context.flushSession();
		return response.getStatus();
	}

	/** Whether another connection would have to wait for this client. */
	private static boolean isHeld(int person) {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().doReturningWork(mine -> {
			try (Connection other = DriverManager.getConnection(mine.getMetaData().getURL(), "sa", "");
			        Statement statement = other.createStatement()) {
				other.setAutoCommit(false);
				statement.execute("set lock_timeout 50");
				try { statement.executeQuery("select person_id from person where person_id = " + person + " for update"); }
				catch (SQLException e) { return true; }
				finally { other.rollback(); }
				return false;
			}
		});
	}

	private static Object display(Object ref) { return ((Map<?, ?>) ref).get("display"); }

	private Date ago(long millis) { return new Date(now.getTime() - millis); }

	private static String iso(Date date) { return date.toInstant().toString(); }

	private void signIn(String role) throws Exception { ShippedRoles.signIn(role, ShippedRoles.all().get(role)); }

	private static void asAdmin() { Context.authenticate("admin", "test"); }

	private Visit visit(Patient of) {
		return Context.getVisitService().saveVisit(new Visit(of, Context.getVisitService().getVisitType(1), ago(48 * HOUR)));
	}

	private static void hide(String rules) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.sensitiveValues.enabled", "true"));
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.sensitiveValues.rules.national", rules));
		Context.flushSession();
	}

	/** The tests run inside one transaction, which is undone at the end. */
	private static void ownTransaction(boolean required) throws Exception {
		Field field = Imaging.class.getDeclaredField("ownTransaction");
		field.setAccessible(true);
		field.set(null, required);
	}

	/** A name with a dot is one of the content package. */
	private Concept concept(String name, String datatype, Concept... answers) {
		Concept concept = new Concept();
		if (name.contains(".")) { concept.setUuid(ContentUuids.get("var.concept." + name + ".uuid")); }
		concept.addName(new ConceptName("QA " + name, Context.getLocale()));
		concept.addDescription(new ConceptDescription("QA", Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName(datatype));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		for (Concept answer : answers) { concept.addAnswer(new ConceptAnswer(answer)); }
		made.put(name, concept.getUuid());
		return Context.getConceptService().saveConcept(concept);
	}
}
