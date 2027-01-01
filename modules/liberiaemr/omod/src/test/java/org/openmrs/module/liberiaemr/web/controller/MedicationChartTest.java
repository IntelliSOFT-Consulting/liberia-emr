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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.hibernate.SessionFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergies;
import org.openmrs.Allergy;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.ConceptNumeric;
import org.openmrs.DrugOrder;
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
import org.openmrs.module.liberiaemr.medicationchart.DoseRefused;
import org.openmrs.module.liberiaemr.medicationchart.MedicationChart;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * The medication chart (LE-710). Patient 7 has been on the ward for two days. Concept 88 is aspirin, of which the test
 * data has two products (drugs 3 and, added here, another); concept 792 is another medicine.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class MedicationChartTest extends BaseModuleContextSensitiveTest {
	private static final long MINUTE = 60000L;
	private static final long HOUR = 60 * MINUTE;
	private static final long DAY = 24 * HOUR;
	private static final Set<String> RECORD = new HashSet<>(Arrays.asList("Nurse", "Midwife"));
	private static final Set<String> READ = new HashSet<>(Arrays.asList("Clinician", "Physician Assistant", "Pharmacist",
	    "Facility in-charge"));
	private static final String GENERAL = "(Privilege Level|Application|Organizational): .*";

	private final Date now = new Date(System.currentTimeMillis() / 1000 * 1000);
	private final MockHttpServletRequest request = new MockHttpServletRequest();
	private MedicationChartController controller;
	private InstanceRole instance = InstanceRole.FACILITY;
	private Patient patient;
	private Visit visit;
	private int nextOrder = 7100;
	private String regular;
	private String route;

	@Before public void client() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		ownTransaction(false);
		controller = new MedicationChartController() {
			@Override
			protected InstanceRole instanceRole() { return instance; }
		};
		controller.setChart(Context.getRegisteredComponents(MedicationChart.class).get(0));
		for (String type : new String[] { "encountertype.medication-dose", "encountertypes.admission", "encountertypes.transfer",
		        "encountertypes.discharge" }) {
			EncounterType saved = new EncounterType(type, type);
			saved.setUuid(ContentUuids.get("var." + type + ".uuid"));
			Context.getEncounterService().saveEncounterType(saved);
		}
		for (String answer : new String[] { "ciel.yes", "ciel.no", "ciel.refused", "ciel.medications-unavailable",
		        "ciel.patient-unavailable", "ciel.on-hold", "ciel.5622" }) {
			concept(answer, "N/A");
		}
		for (String coded : new String[] { "dose-given", "dose-unit", "dose-route", "dose-not-given-reason" }) { concept("ipd." + coded, "Coded"); }
		concept("ipd.dose-amount", "Numeric");
		concept("ipd.dose-amount-text", "Text");
		concept("ipd.dose-not-given-text", "Text");
		patient = Context.getPatientService().getPatient(7);
		visit = new Visit(patient, Context.getVisitService().getVisitType(1), ago(3 * DAY));
		Context.getVisitService().saveVisit(visit);
		moved("admission", ago(2 * DAY));
		regular = prescribe(88, 3, ago(DAY), "");
		Context.flushSession();
	}

	@After public void asOnAServer() throws Exception { ownTransaction(true); }

	// --- recording --------------------------------------------------------------------------------

	@Test public void aDoseIsSavedWithTimeAmountRouteAndNurseAndChangesNothingElse() throws Exception {
		signIn("Nurse");
		Map<String, Object> dose = saved(given(regular, ago(HOUR)));
		assertEquals(iso(ago(HOUR)), dose.get("time"));
		assertEquals(325.0, dose.get("amount"));
		assertEquals(Context.getConceptService().getConcept(50).getUuid(), uuidOf(dose.get("unit")));
		assertEquals(Context.getConceptService().getConcept(22).getUuid(), uuidOf(dose.get("route")));
		assertNull(dose.get("prescribed"));
		assertEquals("Shipped Role", dose.get("by"));
		assertEquals(regular, dose.get("order"));
		assertEquals(Collections.singletonList(dose), chart().get("doses"));

		asAdmin();
		Encounter kept = Context.getEncounterService().getEncounterByUuid((String) dose.get("uuid"));
		assertEquals(visit, kept.getVisit());
		assertEquals(ago(HOUR).getTime(), kept.getEncounterDatetime().getTime());
		for (Obs answer : kept.getAllObs()) { assertEquals(regular, answer.getOrder().getUuid()); }
		DrugOrder order = (DrugOrder) Context.getOrderService().getOrderByUuid(regular);
		assertNull(order.getDateStopped());
		assertNull(order.getFulfillerStatus());
		assertEquals(0L, count("from MedicationDispense where drugOrder.uuid = '" + regular + "'"));
	}

	@Test public void theMedicinesAreShownAsOrderedAndApart() throws Exception {
		String asNeeded = prescribe(792, 2, ago(DAY), "as_needed = true, as_needed_condition = 'pain'");
		String once = prescribe(792, 2, ago(3 * DAY + HOUR), "frequency = " + once());
		String words = prescribe(792, 2, ago(DAY), "dose = null, dose_units = null, frequency = null, route = null,"
		        + " dosing_type = 'org.openmrs.FreeTextDosingInstructions', dosing_instructions = 'Two now'");
		signIn("Nurse");
		Map<String, Object> first = medicine(regular);
		assertEquals("REGULAR", first.get("kind"));
		assertEquals(325.0, first.get("dose"));
		assertEquals(iso(ago(DAY)), first.get("start"));
		assertEquals(false, first.get("beforeAdmission"));
		assertEquals(true, first.get("canRecord"));
		assertEquals("AS_NEEDED", medicine(asNeeded).get("kind"));
		assertEquals("pain", medicine(asNeeded).get("asNeededFor"));
		assertEquals("ONCE", medicine(once).get("kind"));
		assertEquals(true, medicine(once).get("beforeAdmission"));
		assertEquals("OUTPATIENT", medicine(once).get("careSetting"));
		assertEquals(java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60000, chart().get("utcOffset"));
		assertEquals("IN_WORDS", medicine(words).get("kind"));
		assertEquals("Two now", medicine(words).get("instructions"));
		// Without a dose unit there is nothing to put a number on.
		refused(DoseRefused.Kind.INVALID, given(words, ago(HOUR)));
		Map<String, Object> inWords = given(words, ago(HOUR));
		inWords.put("amountText", "2 tablets");
		assertEquals("2 tablets", saved(inWords).get("amountText"));
	}

	@Test public void aDoseNotGivenNeedsACodedReason() throws Exception {
		signIn("Midwife");
		int minutes = 600;
		for (String reason : new String[] { "refused", "medications-unavailable", "patient-unavailable", "on-hold" }) {
			Map<String, Object> dose = saved(confirmingAll(notGiven(regular, ago(minutes -= 100), "ciel." + reason)));
			assertEquals(false, dose.get("given"));
			assertEquals(ContentUuids.get("var.concept.ciel." + reason + ".uuid"), uuidOf(dose.get("reason")));
			assertNull(dose.get("amount"));
		}
		Map<String, Object> other = confirmingAll(notGiven(regular, ago(MINUTE), "ciel.5622"));
		refused(DoseRefused.Kind.INVALID, other);
		other.put("reasonText", "Vomited twice");
		assertEquals("Vomited twice", saved(other).get("reasonText"));
		other.put("reason", ContentUuids.get("var.concept.ciel.yes.uuid"));
		refused(DoseRefused.Kind.INVALID, other);
		other.put("given", null);
		refused(DoseRefused.Kind.INVALID, other);
	}

	@Test public void theTimeIsInsideTheStayAndThePrescriptionAndNeverLaterThanNow() throws Exception {
		signIn("Nurse");
		refused(DoseRefused.Kind.INVALID, given(regular, ago(-2 * MINUTE)));
		refused(DoseRefused.Kind.INVALID, given(regular, ago(DAY + HOUR)));
		Map<String, Object> bad = given(regular, now);
		bad.put("time", "yesterday");
		refused(DoseRefused.Kind.INVALID, bad);
		asAdmin();
		String old = prescribe(792, 2, ago(3 * DAY), "");
		signIn("Nurse");
		refused(DoseRefused.Kind.INVALID, given(old, ago(2 * DAY + HOUR)));
		assertNotNull(saved(given(old, ago(2 * DAY))));
		assertNotNull(saved(given(regular, now)));
	}

	@Test public void theAmountAndTheRouteAreRequired() throws Exception {
		signIn("Nurse");
		for (Object amount : new Object[] { null, 0, -1, "325" }) {
			Map<String, Object> entry = given(regular, now);
			entry.put("amount", amount);
			refused(DoseRefused.Kind.INVALID, entry);
		}
		Map<String, Object> entry = given(regular, now);
		entry.put("route", Context.getConceptService().getConcept(5497).getUuid());
		refused(DoseRefused.Kind.INVALID, entry);
		assertEquals(Collections.emptyList(), chart().get("doses"));
	}

	@Test public void aStoppedEndedOrFuturePrescriptionOffersNoDose() throws Exception {
		Map<String, String> closed = new HashMap<>();
		closed.put(prescribe(792, 2, ago(DAY), "stopped"), "STOPPED");
		closed.put(prescribe(792, 2, ago(DAY), "expired"), "ENDED");
		closed.put(prescribe(792, 2, ago(-DAY), ""), "NOT_STARTED");
		signIn("Nurse");
		for (Map.Entry<String, String> order : closed.entrySet()) {
			assertEquals(order.getValue(), medicine(order.getKey()).get("state"));
			assertEquals(false, medicine(order.getKey()).get("canRecord"));
			refused(DoseRefused.Kind.CLOSED, given(order.getKey(), ago(12 * HOUR)));
		}
		asAdmin();
		sql("update orders set voided = true where uuid = '" + regular + "'");
		// As in a new request.
		Context.clearSession();
		signIn("Nurse");
		refused(DoseRefused.Kind.UNKNOWN, given(regular, now));
		// An order of somebody else.
		refused(DoseRefused.Kind.UNKNOWN, given(Context.getOrderService().getOrder(3).getUuid(), now));
	}

	@Test public void aMedicinePrescribedOnceIsFinishedWhenItIsGiven() throws Exception {
		String once = prescribe(792, 2, ago(DAY), "frequency = " + once());
		signIn("Nurse");
		saved(notGiven(once, ago(5 * HOUR), "ciel.medications-unavailable"));
		assertEquals("ACTIVE", medicine(once).get("state"));
		Map<String, Object> dose = saved(confirmingAll(given(once, ago(3 * HOUR))));
		assertEquals("FINISHED", medicine(once).get("state"));
		refused(DoseRefused.Kind.CLOSED, confirmingAll(given(once, now)));
		// The record of that one dose can still be corrected.
		Map<String, Object> fixed = confirmingAll(given(once, ago(2 * HOUR)));
		fixed.put("why", "Wrong time");
		assertEquals(201, controller.correct(patient.getUuid(), (String) dose.get("uuid"), fixed, request).getStatusCodeValue());
	}

	@Test public void onlyAnAdmittedClientHasDosesRecorded() throws Exception {
		signIn("Nurse");
		Map<String, Object> dose = saved(given(regular, ago(HOUR)));
		asAdmin();
		moved("transfer", ago(30 * MINUTE));
		assertEquals(true, chart().get("admitted"));
		moved("discharge", ago(10 * MINUTE));
		signIn("Nurse");
		assertEquals(false, chart().get("admitted"));
		assertEquals(false, medicine(regular).get("canRecord"));
		refused(DoseRefused.Kind.CLOSED, given(regular, ago(20 * MINUTE)));
		Map<String, Object> fixed = given(regular, ago(2 * HOUR));
		fixed.put("why", "Wrong time");
		assertEquals(201, controller.correct(patient.getUuid(), (String) dose.get("uuid"), fixed, request).getStatusCodeValue());
		asAdmin();
		// A new stay starts with an empty chart.
		moved("admission", ago(5 * MINUTE));
		assertEquals(true, chart().get("admitted"));
		assertEquals(Collections.emptyList(), chart().get("doses"));
		visit.setStopDatetime(new Date());
		Context.getVisitService().saveVisit(visit);
		Context.flushSession();
		assertEquals(false, chart().get("admitted"));
	}

	// --- the same medicine again ------------------------------------------------------------------

	@Test public void theSameMedicineShortlyBeforeOrAfterIsConfirmed() throws Exception {
		String otherOrder = prescribe(88, 3, ago(DAY), "dose = 100");
		String other = prescribe(792, 2, ago(DAY), "");
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(5 * HOUR))).get("uuid");
		for (long time : new long[] { 5 * HOUR - 50 * MINUTE, 5 * HOUR + 50 * MINUTE }) {
			for (String order : new String[] { regular, otherOrder }) {
				Map<String, Object> again = given(order, ago(time));
				again.put("seen", Collections.singletonList(first));
				DoseRefused asked = refused(DoseRefused.Kind.EARLIER, again);
				List<?> earlier = (List<?>) asked.getDetails().get("earlier");
				assertEquals(1, earlier.size());
				assertEquals(first, uuidOf(earlier.get(0)));
				assertEquals("Shipped Role", ((Map<?, ?>) earlier.get(0)).get("by"));
			}
		}
		Map<String, Object> later = given(regular, ago(2 * HOUR));
		later.put("seen", Collections.singletonList(first));
		String second = (String) saved(later).get("uuid");
		assertNotNull(saved(given(other, ago(5 * HOUR))));
		Map<String, Object> confirmed = given(regular, ago(4 * HOUR + 30 * MINUTE));
		confirmed.put("seen", Arrays.asList(first, second));
		confirmed.put("confirmed", Collections.singletonList(first));
		assertNotNull(saved(confirmed));
	}

	/** The second nurse's page was loaded before the first nurse saved, so it cannot have shown that dose. */
	@Test public void aDoseThatThePageDidNotShowIsAskedAboutWheneverItWas() throws Exception {
		signIn("Nurse");
		saved(given(regular, ago(20 * HOUR)));
		signIn("Nurse");
		Map<String, Object> second = given(regular, now);
		refused(DoseRefused.Kind.EARLIER, second);
		assertNotNull(saved(confirmingAll(second)));
	}

	@Test public void theMinutesAreASetting() throws Exception {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(MedicationChart.GP_ASK_AGAIN_MINUTES, "180"));
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(5 * HOUR))).get("uuid");
		Map<String, Object> again = given(regular, ago(3 * HOUR));
		again.put("seen", Collections.singletonList(first));
		refused(DoseRefused.Kind.EARLIER, again);
		asAdmin();
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(MedicationChart.GP_ASK_AGAIN_MINUTES, "none"));
		signIn("Nurse");
		assertNotNull(saved(again));
	}

	/** The page lists the doses of this stay only, so it cannot have shown an earlier one. */
	@Test public void aDoseOfAnEarlierStayIsAskedAboutOnlyWhenItWasShortlyBefore() throws Exception {
		signIn("Nurse");
		saved(given(regular, ago(5 * HOUR)));
		asAdmin();
		moved("discharge", ago(4 * HOUR));
		moved("admission", ago(3 * HOUR));
		signIn("Nurse");
		assertEquals(Collections.emptyList(), chart().get("doses"));
		assertNotNull(saved(given(regular, ago(HOUR))));
	}

	@Test public void aDoseShortlyBeforeIsAskedAboutAcrossTwoStays() throws Exception {
		signIn("Nurse");
		saved(given(regular, ago(40 * MINUTE)));
		asAdmin();
		moved("discharge", ago(30 * MINUTE));
		moved("admission", ago(20 * MINUTE));
		signIn("Nurse");
		refused(DoseRefused.Kind.EARLIER, given(regular, ago(10 * MINUTE)));
	}

	@Test public void aMedicinePrescribedOnceStaysFinishedWhenThePrescriptionIsRevised() throws Exception {
		String once = prescribe(792, 2, ago(DAY), "frequency = " + once());
		signIn("Nurse");
		saved(given(once, ago(3 * HOUR)));
		asAdmin();
		String revised = revise(once, 2, "frequency = " + once());
		String again = revise(revised, 2, "frequency = " + once());
		signIn("Nurse");
		assertEquals("FINISHED", medicine(again).get("state"));
		refused(DoseRefused.Kind.CLOSED, confirmingAll(given(again, now)));
		// Revised to a regular prescription and back: still the same one dose.
		asAdmin();
		String back = revise(revise(again, 2, ""), 2, "frequency = " + once());
		signIn("Nurse");
		assertEquals("FINISHED", medicine(back).get("state"));
		refused(DoseRefused.Kind.CLOSED, confirmingAll(given(back, now)));
		// Prescribed once for the first time, after a regular prescription: that one dose is still to be given.
		asAdmin();
		saved2(regular);
		String onceNow = revise(regular, 3, "frequency = " + once());
		signIn("Nurse");
		assertEquals("ACTIVE", medicine(onceNow).get("state"));
	}

	// --- corrections ------------------------------------------------------------------------------

	@Test public void aCorrectionKeepsTheFirstRecordWithWhoAndWhy() throws Exception {
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(HOUR))).get("uuid");
		signIn("Midwife");
		Map<String, Object> fixed = given(regular, ago(2 * HOUR));
		fixed.put("amount", 300);
		try { controller.correct(patient.getUuid(), first, fixed, request); fail("no reason"); }
		catch (DoseRefused e) { assertEquals(DoseRefused.Kind.INVALID, e.getKind()); }
		fixed.put("why", "Half was spat out");
		Map<String, Object> second = controller.correct(patient.getUuid(), first, fixed, request).getBody();
		assertEquals(first, second.get("replaces"));
		assertEquals(300.0, second.get("amount"));
		assertEquals("what was prescribed is named", 325.0, ((Map<?, ?>) second.get("prescribed")).get("amount"));
		Context.clearSession();
		List<?> doses = (List<?>) chart().get("doses");
		assertEquals(2, doses.size());
		Map<?, ?> kept = (Map<?, ?>) doses.get(1);
		assertEquals(first, kept.get("uuid"));
		assertEquals(true, kept.get("corrected"));
		assertEquals("Half was spat out", kept.get("why"));
		assertEquals("Shipped Role", kept.get("correctedBy"));
		assertNotNull(kept.get("correctedAt"));
		assertEquals(325.0, kept.get("amount"));
		// Two nurses correct the same record: the second one is told.
		try { controller.correct(patient.getUuid(), first, fixed, request); fail("corrected already"); }
		catch (DoseRefused e) { assertEquals(DoseRefused.Kind.CLOSED, e.getKind()); }
	}

	@Test public void aRecordMadeByMistakeIsRemovedWithAReason() throws Exception {
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(HOUR))).get("uuid");
		Map<String, Object> remove = new HashMap<>();
		remove.put("remove", true);
		remove.put("why", "Recorded for the wrong client");
		controller.correct(patient.getUuid(), first, remove, request);
		Context.clearSession();
		Map<?, ?> kept = (Map<?, ?>) ((List<?>) chart().get("doses")).get(0);
		assertEquals("Recorded for the wrong client", kept.get("why"));
		// It no longer counts as an earlier dose.
		assertNotNull(saved(given(regular, ago(HOUR))));
	}

	@Test public void aCorrectionKeepsToTheStayOfTheRecord() throws Exception {
		signIn("Nurse");
		String old = prescribeAs(792, 2, ago(3 * DAY));
		String first = (String) saved(given(old, ago(5 * HOUR))).get("uuid");
		asAdmin();
		moved("discharge", ago(4 * HOUR));
		signIn("Nurse");
		for (Date outside : new Date[] { ago(2 * DAY + HOUR), ago(3 * HOUR) }) {
			Map<String, Object> fixed = given(old, outside);
			fixed.put("why", "Wrong time");
			try { controller.correct(patient.getUuid(), first, fixed, request); fail("outside the stay"); }
			catch (DoseRefused e) { assertEquals(DoseRefused.Kind.INVALID, e.getKind()); }
		}
		Map<String, Object> inside = given(old, ago(6 * HOUR));
		inside.put("why", "Wrong time");
		assertEquals(201, controller.correct(patient.getUuid(), first, inside, request).getStatusCodeValue());
	}

	@Test public void aLateEntryHasTheWardAtTheTimeOfTheDose() throws Exception {
		moved("transfer", ago(2 * HOUR), 2);
		signIn("Nurse");
		String before = (String) saved(given(regular, ago(4 * HOUR))).get("uuid");
		String after = (String) saved(confirmingAll(given(regular, ago(HOUR)))).get("uuid");
		asAdmin();
		assertEquals(Integer.valueOf(1), ward(before));
		assertEquals(Integer.valueOf(2), ward(after));
		Map<String, Object> fixed = confirmingAll(given(regular, ago(3 * HOUR)));
		fixed.put("why", "Wrong time");
		signIn("Nurse");
		String moved = (String) controller.correct(patient.getUuid(), after, fixed, request).getBody().get("uuid");
		asAdmin();
		assertEquals(Integer.valueOf(1), ward(moved));
	}

	/** The Visits page shows the encounters of a visit by their type alone. */
	@Test public void aRemovedOrCorrectedDoseIsNotAmongTheEncountersOfTheVisit() throws Exception {
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(HOUR))).get("uuid");
		Map<String, Object> fixed = given(regular, ago(2 * HOUR));
		fixed.put("why", "Wrong time");
		String second = (String) controller.correct(patient.getUuid(), first, fixed, request).getBody().get("uuid");
		String visitUuid = visit.getUuid();
		Context.clearSession();
		String shown = visitAsShown(visitUuid);
		assertTrue(shown, shown.contains(second) && !shown.contains(first));
		Map<String, Object> remove = new HashMap<>();
		remove.put("remove", true);
		remove.put("why", "Wrong client");
		controller.correct(patient.getUuid(), second, remove, request);
		Context.clearSession();
		assertFalse(visitAsShown(visitUuid).contains(second));
	}

	// --- other ways in ----------------------------------------------------------------------------

	@Test public void nothingElseWritesADose() throws Exception {
		signIn("Nurse");
		String uuid = (String) saved(given(regular, ago(HOUR))).get("uuid");
		asAdmin();
		Encounter dose = Context.getEncounterService().getEncounterByUuid(uuid);
		Obs answer = dose.getAllObs().iterator().next();
		Encounter other = Context.getEncounterService().getEncounter(4);
		EncounterType type = dose.getEncounterType();
		List<Runnable> ways = new ArrayList<>();
		ways.add(() -> Context.getEncounterService().saveEncounter(dose));
		ways.add(() -> Context.getEncounterService().voidEncounter(dose, "test"));
		ways.add(() -> Context.getEncounterService().purgeEncounter(dose));
		ways.add(() -> Context.getObsService().saveObs(answer, "test"));
		ways.add(() -> Context.getObsService().voidObs(answer, "test"));
		ways.add(() -> {
			Encounter made = new Encounter();
			made.setPatient(patient);
			made.setEncounterType(type);
			made.setEncounterDatetime(new Date());
			Context.getEncounterService().saveEncounter(made);
		});
		ways.add(() -> {
			EncounterType was = other.getEncounterType();
			other.setEncounterType(type);
			try { Context.getEncounterService().saveEncounter(other); }
			finally { other.setEncounterType(was); }
		});
		ways.add(() -> {
			EncounterType was = dose.getEncounterType();
			dose.setEncounterType(other.getEncounterType());
			try { Context.getEncounterService().saveEncounter(dose); }
			finally { dose.setEncounterType(was); }
		});
		for (int i = 0; i < ways.size(); i++) {
			try {
				ways.get(i).run();
				fail("way " + i);
			}
			catch (ContextAuthenticationException e) { assertTrue(e.getMessage(), e.getMessage().contains("Medication chart page only")); }
		}
		// Other records are saved as before.
		Context.getEncounterService().saveEncounter(other);
	}

	@Test public void aSuperUserDeletesAVisitWithItsDosesAndBringsItBack() throws Exception {
		List<?> before = correctedAndCurrent();
		String uuid = visit.getUuid();
		Context.getVisitService().voidVisit(visit, "Made by mistake");
		Context.flushSession();
		Context.clearSession();
		assertEquals(0L, count("from Encounter e where e.voided = false and e.visit.uuid = '" + uuid + "'"));
		Context.getVisitService().unvoidVisit(Context.getVisitService().getVisitByUuid(uuid));
		Context.flushSession();
		Context.clearSession();
		assertEquals("the corrected record stays corrected", before, chart().get("doses"));
		// A dose by itself is still refused.
		try { Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounterByUuid((String) uuidOf(before.get(0))), "test"); fail("one dose"); }
		catch (ContextAuthenticationException e) { assertTrue(e.getMessage().contains("Medication chart page only")); }
	}

	/** REST deletes the visits of the client first, and then the client. */
	@Test public void aSuperUserDeletesAClientOverRestAndBringsTheDosesBack() throws Exception {
		List<?> before = correctedAndCurrent();
		String uuid = visit.getUuid();
		assertEquals(204, delete("patient", patient.getUuid()));
		Context.clearSession();
		assertTrue(Context.getPatientService().getPatient(7).getVoided());
		assertEquals(0L, count("from Encounter e where e.voided = false and e.visit.uuid = '" + uuid + "'"));
		Context.getPatientService().unvoidPatient(Context.getPatientService().getPatient(7));
		Visit deleted = Context.getVisitService().getVisitByUuid(uuid);
		if (deleted.getVoided()) { Context.getVisitService().unvoidVisit(deleted); }
		Context.flushSession();
		Context.clearSession();
		assertEquals(before, chart().get("doses"));
	}

	@Test public void anyoneElseIsRefusedBeforeAnythingInTheVisitChanges() throws Exception {
		correctedAndCurrent();
		String uuid = visit.getUuid();
		String live = "from Encounter e where e.voided = false and e.visit.uuid = '" + uuid + "'";
		long held = count(live);
		signIn("Privilege Level: Full");
		for (String[] named : new String[][] { { "visit", uuid }, { "patient", patient.getUuid() } }) {
			assertEquals(named[0], 400, delete(named[0], named[1]));
			Context.flushSession();
			Context.clearSession();
			assertEquals(named[0], held, count(live));
			assertFalse(Context.getVisitService().getVisitByUuid(uuid).getVoided());
			assertFalse(Context.getPatientService().getPatient(7).getVoided());
		}
		asAdmin();
		Context.getVisitService().voidVisit(Context.getVisitService().getVisitByUuid(uuid), "Made by mistake");
		Context.flushSession();
		Context.clearSession();
		signIn("Privilege Level: Full");
		try { Context.getVisitService().unvoidVisit(Context.getVisitService().getVisitByUuid(uuid)); fail("brings doses back"); }
		catch (ValidationException e) { assertEquals(0L, count(live)); }
	}

	@Test public void mergingTwoRecordsOfAClientKeepsTheDoses() throws Exception {
		signIn("Nurse");
		String uuid = (String) saved(given(regular, ago(HOUR))).get("uuid");
		asAdmin();
		Patient preferred = Context.getPatientService().getPatient(8);
		Context.getPatientService().mergePatients(preferred, Context.getPatientService().getPatient(7));
		Context.flushSession();
		Context.clearSession();
		List<?> doses = (List<?>) controller.chart(preferred.getUuid(), request).get("doses");
		assertEquals(1, doses.size());
		Map<?, ?> moved = (Map<?, ?>) doses.get(0);
		assertEquals(uuid, moved.get("uuid"));
		assertEquals(325.0, moved.get("amount"));
		assertNull(moved.get("corrected"));
		assertNull(moved.get("replaces"));
	}

	/** Inside another transaction, what the database showed it before the lock would count. */
	@Test public void aDoseIsSavedInATransactionOfItsOwn() throws Exception {
		signIn("Nurse");
		ownTransaction(true);
		try { controller.record(patient.getUuid(), given(regular, now), request); fail("inside the transaction of the test"); }
		catch (IllegalStateException e) { assertTrue(e.getMessage().contains("transaction")); }
	}

	// --- who --------------------------------------------------------------------------------------

	@Test public void eachShippedRoleRecordsReadsOrIsRefused() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		assertTrue(roles.keySet().containsAll(RECORD) && roles.keySet().containsAll(READ));
		for (Map.Entry<String, Set<String>> role : roles.entrySet()) {
			String name = role.getKey();
			boolean records = RECORD.contains(name);
			boolean reads = records || READ.contains(name) || name.matches(GENERAL);
			ShippedRoles.signIn(name, role.getValue());
			try {
				Map<String, Object> chart = chart();
				assertTrue(name + " reads", reads);
				assertEquals(name, records, chart.get("mayRecord"));
				assertEquals(name, records, medicine(regular).get("canRecord"));
				assertTrue(name + " sees the allergies", !"NOT_READ".equals(((Map<?, ?>) chart.get("allergies")).get("status")));
			}
			catch (DoseRefused e) {
				assertFalse(name + ": " + e.getMessage(), reads);
				assertEquals(name, DoseRefused.Kind.FORBIDDEN, e.getKind());
			}
			Map<String, Object> entry = given(regular, ago(HOUR));
			if (!records) {
				refused(DoseRefused.Kind.FORBIDDEN, entry);
				continue;
			}
			String uuid = (String) saved(entry).get("uuid");
			Map<String, Object> remove = new HashMap<>();
			remove.put("remove", true);
			remove.put("why", "test");
			assertEquals(name, 201, controller.correct(patient.getUuid(), uuid, remove, request).getStatusCodeValue());
		}
	}

	@Test public void aRoleThatOnlyReadsCannotCorrect() throws Exception {
		signIn("Nurse");
		String uuid = (String) saved(given(regular, ago(HOUR))).get("uuid");
		Map<String, Object> remove = new HashMap<>();
		remove.put("remove", true);
		remove.put("why", "test");
		for (String name : READ) {
			signIn(name);
			try { controller.correct(patient.getUuid(), uuid, remove, request); fail(name); }
			catch (DoseRefused e) { assertEquals(name, DoseRefused.Kind.FORBIDDEN, e.getKind()); }
		}
	}

	@Test public void centralShowsTheChartAndRecordsNothing() throws Exception {
		signIn("Nurse");
		instance = InstanceRole.CENTRAL;
		assertEquals(false, chart().get("mayRecord"));
		assertEquals(403, controller.record(patient.getUuid(), given(regular, now), request).getStatusCodeValue());
		assertEquals(403, controller.correct(patient.getUuid(), "x", given(regular, now), request).getStatusCodeValue());
	}

	// --- allergies and sensitive values -----------------------------------------------------------

	@Test public void theAllergiesSayWhatIsKnown() throws Exception {
		assertEquals("NOT_RECORDED", allergies().get("status"));
		Allergies none = new Allergies();
		none.confirmNoKnownAllergies();
		Context.getPatientService().setAllergies(patient, none);
		assertEquals("NONE", allergies().get("status"));
		Context.getPatientService().saveAllergy(new Allergy(patient, new Allergen(AllergenType.DRUG,
		        Context.getConceptService().getConcept(792), null), null, null, null));
		Context.flushSession();
		Context.clearSession();
		assertEquals("LISTED", allergies().get("status"));
		assertEquals(1, ((List<?>) allergies().get("names")).size());
		Set<String> without = new HashSet<>(ShippedRoles.all().get("Nurse"));
		without.remove("Get Allergies");
		ShippedRoles.signIn("Nurse", without);
		assertEquals("NOT_READ", allergies().get("status"));
		assertNull(allergies().get("names"));
	}

	@Test public void aHiddenMedicineShowsNothingAndTakesNoDose() throws Exception {
		signIn("Nurse");
		saved(given(regular, ago(HOUR)));
		asAdmin();
		hide("{\"questions\":[],\"answers\":[\"" + Context.getConceptService().getConcept(88).getUuid() + "\"]}");
		signIn("Nurse");
		Map<String, Object> medicine = medicine(regular);
		assertEquals(new HashSet<>(Arrays.asList("uuid", "state", "hidden", "canRecord", "beforeAdmission")), medicine.keySet());
		Map<?, ?> dose = (Map<?, ?>) ((List<?>) chart().get("doses")).get(0);
		assertEquals(new HashSet<>(Arrays.asList("uuid", "time", "hidden")), dose.keySet());
		refused(DoseRefused.Kind.FORBIDDEN, given(regular, now));
		// Rules that cannot be used hide everything.
		asAdmin();
		hide("not json");
		signIn("Nurse");
		assertEquals(true, medicine(regular).get("hidden"));
	}

	// --- helpers ----------------------------------------------------------------------------------

	private static void hide(String rules) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.sensitiveValues.enabled", "true"));
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("liberiaemr.sensitiveValues.rules.national", rules));
		Context.flushSession();
	}

	private Date ago(long millis) { return new Date(now.getTime() - millis); }

	private static String iso(Date date) { return date.toInstant().toString(); }

	private Map<String, Object> chart() { return controller.chart(patient.getUuid(), request); }

	private Map<?, ?> allergies() { return (Map<?, ?>) chart().get("allergies"); }

	@SuppressWarnings("unchecked")
	private Map<String, Object> medicine(String order) {
		for (Object row : (List<?>) chart().get("medicines")) { if (order.equals(uuidOf(row))) { return (Map<String, Object>) row; } }
		throw new AssertionError("The chart does not show " + order);
	}

	private static Object uuidOf(Object row) { return ((Map<?, ?>) row).get("uuid"); }

	private Map<String, Object> given(String order, Date time) {
		Map<String, Object> entry = new HashMap<>();
		entry.put("order", order);
		entry.put("time", iso(time));
		entry.put("given", true);
		entry.put("amount", 325);
		entry.put("route", route);
		return entry;
	}

	private Map<String, Object> notGiven(String order, Date time, String reason) {
		Map<String, Object> entry = new HashMap<>();
		entry.put("order", order);
		entry.put("time", iso(time));
		entry.put("given", false);
		entry.put("reason", ContentUuids.get("var.concept." + reason + ".uuid"));
		return entry;
	}

	private Map<String, Object> confirmingAll(Map<String, Object> entry) {
		List<Object> all = new ArrayList<>();
		for (Object dose : (List<?>) chart().get("doses")) { all.add(uuidOf(dose)); }
		entry.put("confirmed", all);
		return entry;
	}

	private Map<String, Object> saved(Map<String, Object> entry) {
		ResponseEntity<Map<String, Object>> answer = controller.record(patient.getUuid(), entry, request);
		assertEquals(201, answer.getStatusCodeValue());
		return answer.getBody();
	}

	private DoseRefused refused(DoseRefused.Kind kind, Map<String, Object> entry) {
		try { controller.record(patient.getUuid(), entry, request); }
		catch (DoseRefused e) {
			assertEquals(e.getMessage(), kind, e.getKind());
			return e;
		}
		throw new AssertionError("Expected " + kind);
	}

	private void signIn(String role) throws Exception { ShippedRoles.signIn(role, ShippedRoles.all().get(role)); }

	private static void asAdmin() { Context.authenticate("admin", "test"); }

	/** One dose that was corrected and the one in its place, as the chart shows them. Goes on as an administrator. */
	private List<?> correctedAndCurrent() throws Exception {
		signIn("Nurse");
		String first = (String) saved(given(regular, ago(HOUR))).get("uuid");
		Map<String, Object> fixed = given(regular, ago(2 * HOUR));
		fixed.put("why", "Wrong time");
		controller.correct(patient.getUuid(), first, fixed, request);
		asAdmin();
		// OpenMRS restores what was voided in the same second as the visit, so the correction is made a minute earlier.
		String earlier = new java.sql.Timestamp(ago(MINUTE).getTime()).toString();
		String corrected = " = (select encounter_id from encounter where uuid = '" + first + "')";
		sql("update obs set date_voided = '" + earlier + "' where encounter_id" + corrected);
		sql("update encounter set date_voided = '" + earlier + "' where uuid = '" + first + "'");
		Context.clearSession();
		visit = Context.getVisitService().getVisitByUuid(visit.getUuid());
		List<?> doses = (List<?>) chart().get("doses");
		assertEquals(2, doses.size());
		return doses;
	}

	/** Through the resource of the REST module, and its answer to an error. */
	private static int delete(String resource, String uuid) throws Exception {
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		MockHttpServletRequest asked = new MockHttpServletRequest("DELETE", "/openmrs/ws/rest/v1/" + resource + "/" + uuid);
		MockHttpServletResponse response = new MockHttpServletResponse();
		try { rest.delete(resource, uuid, "e2e-cleanup", asked, response); }
		// The pinned REST module answers this exception with 400. The older one that the tests can run with has no such rule.
		catch (ValidationException e) { return 400; }
		catch (Exception e) { rest.handleException(e, asked, response); }
		return response.getStatus();
	}

	/** A dose of a regular prescription, as an administrator. */
	private void saved2(String order) throws Exception {
		signIn("Nurse");
		saved(given(order, ago(5 * HOUR)));
		asAdmin();
	}

	private String prescribeAs(int concept, int drug, Date start) throws Exception {
		asAdmin();
		String uuid = prescribe(concept, drug, start, "");
		signIn("Nurse");
		return uuid;
	}

	/** As OpenMRS does: the old prescription stops and the new one names it. */
	private String revise(String order, int drug, String change) {
		int concept = ((Number) query("select concept_id from orders where uuid = '" + order + "'").get(0)).intValue();
		String uuid = prescribe(concept, drug, ago(HOUR), change);
		sql("update orders set order_action = 'REVISE', previous_order_id = " + query("select order_id from orders where uuid = '"
		        + order + "'").get(0) + " where uuid = '" + uuid + "'");
		sql("update orders set date_stopped = '" + new java.sql.Timestamp(ago(HOUR).getTime()) + "' where uuid = '" + order + "'");
		Context.clearSession();
		return uuid;
	}

	private static Integer ward(String dose) {
		return Context.getEncounterService().getEncounterByUuid(dose).getLocation().getLocationId();
	}

	private static String visitAsShown(String uuid) throws Exception {
		MockHttpServletRequest asked = new MockHttpServletRequest("GET", "/openmrs/ws/rest/v1/visit/" + uuid);
		asked.addParameter("v", "custom:(uuid,encounters:(uuid,encounterType:(uuid)))");
		return new ObjectMapper().writeValueAsString(Context.getRegisteredComponents(MainResourceController.class).get(0)
		        .retrieve("visit", uuid, asked, new MockHttpServletResponse()));
	}

	/** The tests run inside one transaction, which is undone at the end. */
	private static void ownTransaction(boolean required) throws Exception {
		Field field = MedicationChart.class.getDeclaredField("ownTransaction");
		field.setAccessible(true);
		field.set(null, required);
	}

	private void moved(String type, Date when) { moved(type, when, 1); }

	private void moved(String type, Date when, int ward) {
		Encounter move = new Encounter();
		move.setEncounterType(Context.getEncounterService().getEncounterTypeByUuid(ContentUuids.get("var.encountertypes." + type + ".uuid")));
		move.setPatient(patient);
		move.setVisit(visit);
		move.setLocation(Context.getLocationService().getLocation(ward));
		move.setEncounterDatetime(when);
		Context.getEncounterService().saveEncounter(move);
		Context.flushSession();
	}

	private int once() {
		List<?> ids = query("select order_frequency_id from order_frequency where uuid = '" + ContentUuids.get("var.orderfrequency.stat.uuid") + "'");
		if (ids.isEmpty()) {
			sql("insert into order_frequency (concept_id, creator, date_created, retired, uuid) values (5497, 1, '2008-01-01', false, '"
			        + ContentUuids.get("var.orderfrequency.stat.uuid") + "')");
			return once();
		}
		return ((Number) ids.get(0)).intValue();
	}

	/** A prescription of 325 mg as the test data has it, with {@code change} applied. */
	private String prescribe(int concept, int drug, Date start, String change) {
		int id = nextOrder++;
		String uuid = UUID.randomUUID().toString();
		String started = new java.sql.Timestamp(start.getTime()).toString();
		sql("insert into orders (order_id, order_type_id, order_number, urgency, order_action, concept_id, orderer, date_activated,"
		        + " creator, date_created, voided, patient_id, uuid, care_setting, encounter_id) values (" + id + ", 1, 'Q" + id
		        + "', 'ROUTINE', 'NEW', " + concept + ", 1, '" + started + "', 1, '" + started + "', false, 7, '" + uuid + "', 1, 3)");
		sql("insert into drug_order (order_id, drug_inventory_id, dose, dose_units, as_needed, frequency, dosing_type, route, quantity,"
		        + " quantity_units, num_refills, dispense_as_written) values (" + id + ", " + drug + ", 325, 50, false, 1,"
		        + " 'org.openmrs.SimpleDosingInstructions', 22, 1, 51, 0, false)");
		String end = new java.sql.Timestamp(ago(HOUR).getTime()).toString();
		if ("stopped".equals(change)) { sql("update orders set date_stopped = '" + end + "' where order_id = " + id); }
		else if ("expired".equals(change)) { sql("update orders set auto_expire_date = '" + end + "' where order_id = " + id); }
		else if (!change.isEmpty()) { sql("update drug_order set " + change + " where order_id = " + id); }
		route = Context.getConceptService().getConcept(22).getUuid();
		Concept routes = Context.getConceptService().getConcept(23);
		if (!routes.getSetMembers().contains(Context.getConceptService().getConcept(22))) { routes.addSetMember(Context.getConceptService().getConcept(22)); }
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("order.drugRoutesConceptUuid", routes.getUuid()));
		Context.flushSession();
		return uuid;
	}

	private static void concept(String name, String datatype) {
		String uuid = ContentUuids.get("var.concept." + name + ".uuid");
		if (Context.getConceptService().getConceptByUuid(uuid) != null) { return; }
		Concept concept = "Numeric".equals(datatype) ? new ConceptNumeric() : new Concept();
		if (concept instanceof ConceptNumeric) { ((ConceptNumeric) concept).setAllowDecimal(true); }
		concept.setUuid(uuid);
		concept.addName(new ConceptName("QA " + name, Context.getLocale()));
		concept.addDescription(new ConceptDescription("QA", Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName(datatype));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		Context.getConceptService().saveConcept(concept);
	}

	private static long count(String from) {
		return (Long) Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createQuery("select count(*) " + from).uniqueResult();
	}

	private static List<?> query(String sql) {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createNativeQuery(sql).list();
	}

	private static void sql(String sql) {
		Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createNativeQuery(sql).executeUpdate();
	}
}
