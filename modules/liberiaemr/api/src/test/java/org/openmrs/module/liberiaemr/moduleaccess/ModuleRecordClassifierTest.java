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
import static org.junit.Assert.assertTrue;
import org.junit.Test;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.OrderType;
import org.openmrs.TestOrder;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership;

/** Form, type, order, and observation-group ownership. No database. */
public class ModuleRecordClassifierTest {
	private final ModuleRecordClassifier classifier = new ModuleRecordClassifier();

	private static String uuid(String key) { return ContentUuids.get("var." + key + ".uuid"); }

	private Encounter encounter(String form, String type) {
		Encounter e = new Encounter();
		if (form != null) { Form f = new Form(); f.setUuid(uuid("form." + form)); e.setForm(f); }
		if (type != null) { EncounterType t = new EncounterType(); t.setUuid(uuid(type)); e.setEncounterType(t); }
		return e;
	}

	private Order order(boolean drug) {
		Order o = drug ? new DrugOrder() : new TestOrder();
		OrderType t = new OrderType();
		t.setUuid(drug ? OrderType.DRUG_ORDER_TYPE_UUID : OrderType.TEST_ORDER_TYPE_UUID);
		o.setOrderType(t);
		return o;
	}

	private Obs obs(Encounter encounter, Order order) {
		Obs o = new Obs();
		o.setEncounter(encounter);
		o.setOrder(order);
		return o;
	}

	@Test public void currentFormsRequireTheirEncounterType() {
		String[][] cases = {
		    { "TB_SCREENING", "tb-screening", "tb-screening" },
		    { "GENERAL_CONSULTATION", "opd-consultation", "consultation" },
		    { "GENERAL_CONSULTATION", "nutrition-admission", "nutrition-admission" },
		    { "GENERAL_CONSULTATION", "nutrition-followup", "nutrition-followup" },
		    { "ANC", "anc-initial", "anc-initial" }, { "ANC", "anc-followup", "anc-followup" },
		    { "ANC", "anc-national", "consultation" }, { "PNC", "pnc-visit", "mch-pnc" },
		    { "PNC", "newborn-pnc", "mch-pnc" }, { "PNC", "pnc-national", "consultation" },
		    { "FAMILY_PLANNING", "family-planning", "mch-family-planning" },
		    { "FAMILY_PLANNING", "family-planning-national", "consultation" },
		    { "FAMILY_PLANNING", "cancer-screening", "cancer-screening" },
		    { "IMMUNIZATION", "immunization", "consultation" }, { "IMMUNIZATION", "aefi", "consultation" },
		    { "LABOR_AND_DELIVERY", "first-and-second-stage-of-labor-and-delivery", "labor-delivery" },
		    { "LABOR_AND_DELIVERY", "partograph", "labor-delivery" },
		    { "LABOR_AND_DELIVERY", "third-stage-of-labor-and-delivery", "labor-delivery" },
		    { "LABOR_AND_DELIVERY", "fourth-stage-monitoring-for-woman-and-baby", "labor-delivery" }
		};
		for (String[] c : cases) {
			Ownership match = classifier.assessStoredEncounter(encounter(c[1], "encountertype." + c[2]));
			assertEquals(c[1], ModuleAccess.valueOf(c[0]), match.module);
			assertTrue(c[1], classifier.assessStoredEncounter(encounter(c[1], "encountertype.vitals")).ambiguous);
			assertTrue(c[1], classifier.assessStoredEncounter(encounter(c[1], null)).ambiguous);
		}
	}

	/** It has no form, and is read with the prescription that it names. */
	@Test public void aMedicationDoseIsPharmacy() {
		assertEquals(ModuleAccess.PHARMACY,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.medication-dose")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("referral", "encountertype.medication-dose")).ambiguous);
	}

	@Test public void theConfirmationOfACriticalResultIsLaboratory() {
		assertEquals(ModuleAccess.LABORATORY,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.critical-result-seen")).module);
	}

	@Test public void imagingIsGeneralConsultationAndHasNoForm() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION, classifier.assessStoredEncounter(encounter(null, "encountertype.imaging")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("referral", "encountertype.imaging")).ambiguous);
	}

	@Test public void referralIsGeneralConsultationWithAndWithoutItsForm() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter("referral", "encountertype.referral")).module);
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.referral")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("referral", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("referral", "encountertype.vitals")).ambiguous);
	}

	@Test public void frozenOpdConsultationStaysGeneralConsultation() {
		for (String form : new String[] { "opd-consultation-form.v2-0", "opd-consultation-form.v2-1", "opd-consultation-form.v2-2",
		        "opd-consultation-form.v2-3" }) {
			Ownership frozen = classifier.assessStoredEncounter(encounter(form, "encountertype.consultation"));
			assertEquals(form, ModuleAccess.GENERAL_CONSULTATION, frozen.module);
			assertFalse(form, frozen.isUnrelated());
		}
	}

	@Test public void inpatientFormsAreGeneralConsultationOnInpatientNoteOnly() {
		for (String form : new String[] { "inpatient-admission", "ward-round-note", "discharge-summary",
		        "discharge-summary.v1-0" }) {
			assertEquals(form, ModuleAccess.GENERAL_CONSULTATION,
			    classifier.assessStoredEncounter(encounter(form, "encountertypes.inpatient-note")).module);
			assertTrue(form, classifier.assessStoredEncounter(encounter(form, "encountertype.consultation")).ambiguous);
		}
	}

	@Test public void ncdVisitIsGeneralConsultationWithAndWithoutItsForm() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter("ncd-visit", "encountertype.ncd-visit")).module);
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.ncd-visit")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("ncd-visit", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("ncd-visit", "encountertype.vitals")).ambiguous);
	}

	@Test public void hivFormsAreGeneralConsultationOnTheirOwnTypeOnly() {
		for (String name : new String[] { "hiv-testing", "hiv-care-visit" }) {
			assertEquals(name, ModuleAccess.GENERAL_CONSULTATION,
			    classifier.assessStoredEncounter(encounter(name, "encountertype." + name)).module);
			assertEquals(name, ModuleAccess.GENERAL_CONSULTATION,
			    classifier.assessStoredEncounter(encounter(null, "encountertype." + name)).module);
			assertTrue(name, classifier.assessStoredEncounter(encounter(name, "encountertype.consultation")).ambiguous);
			assertTrue(name, classifier.assessStoredEncounter(encounter(name, "encountertype.vitals")).ambiguous);
		}
		assertTrue(classifier.assessStoredEncounter(encounter("hiv-testing", "encountertype.hiv-care-visit")).ambiguous);
	}

	@Test public void srhVisitIsGeneralConsultationOnItsOwnTypeOnly() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter("srh-visit", "encountertype.srh-visit")).module);
		assertEquals(ModuleAccess.GENERAL_CONSULTATION,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.srh-visit")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("srh-visit", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("srh-visit", "encountertype.vitals")).ambiguous);
	}

	@Test public void antenatalFollowupAttemptIsAncOnItsOwnTypeOnly() {
		assertEquals(ModuleAccess.ANC,
		    classifier.assessStoredEncounter(encounter("anc-followup-attempt", "encountertype.anc-followup-attempt")).module);
		assertEquals(ModuleAccess.ANC,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.anc-followup-attempt")).module);
		for (String type : new String[] { "anc-followup", "consultation", "vitals" }) {
			assertTrue(type, classifier.assessStoredEncounter(encounter("anc-followup-attempt", "encountertype." + type)).ambiguous);
		}
	}

	@Test public void aPrivateConsultationIsAModuleOfItsOwn() {
		String type = "encountertype.private-consultation";
		assertEquals(ModuleAccess.PRIVATE_CONSULTATION, classifier.assessStoredEncounter(encounter("private-consultation", type)).module);
		assertEquals(ModuleAccess.PRIVATE_CONSULTATION, classifier.assessStoredEncounter(encounter(null, type)).module);
		assertTrue(classifier.assessStoredEncounter(encounter("private-consultation", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("private-consultation", "encountertype.vitals")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("opd-consultation", type)).ambiguous);
		assertEquals(java.util.Collections.singleton(org.openmrs.module.liberiaemr.ContentUuids.get("var." + type + ".uuid")),
		    classifier.encounterTypes(ModuleAccess.PRIVATE_CONSULTATION));
	}

	@Test public void frozenAncVersionsStayAnc() {
		String[][] frozen = { { "anc-initial-visit.v1-0", "anc-initial" }, { "anc-initial-visit.v1-1", "anc-initial" },
		        { "anc-initial-visit.v1-2", "anc-initial" }, { "anc-initial-visit.v1-3", "anc-initial" },
		        { "anc-initial-visit.v1-4", "anc-initial" }, { "anc-follow-up-visit.v1-3", "anc-followup" },
		        { "anc-initial-visit.v1-5", "anc-initial" }, { "anc-follow-up-visit.v1-4", "anc-followup" },
		        { "anc-follow-up-visit.v1-0", "anc-followup" }, { "anc-follow-up-visit.v1-1", "anc-followup" },
		        { "anc-follow-up-visit.v1-2", "anc-followup" }, { "1-anc-form.v1-1", "consultation" },
		        { "anc-form.v1-0", "consultation" }, { "anc-form.v1-1", "consultation" } };
		for (String[] f : frozen) {
			assertEquals(f[0], ModuleAccess.ANC, classifier.assessStoredEncounter(encounter(f[0], "encountertype." + f[1])).module);
		}
	}

	@Test public void frozenImmunizationVersionsStayImmunization() {
		for (int minor = 0; minor <= 18; minor++) {
			String form = "immunization.v1-" + minor;
			assertEquals(form, ModuleAccess.IMMUNIZATION,
			    classifier.assessStoredEncounter(encounter(form, "encountertype.consultation")).module);
		}
	}

	@Test public void frozenFamilyPlanningStaysFamilyPlanning() {
		Ownership frozen = classifier.assessStoredEncounter(
		    encounter("3-family-planning.v2-2", "encountertype.mch-family-planning"));
		assertEquals(ModuleAccess.FAMILY_PLANNING, frozen.module);
		assertFalse(frozen.ambiguous);
	}

	@Test public void emergencyAssessmentIsGeneralConsultationWithAndWithoutItsForm() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION, classifier.assessStoredEncounter(
		    encounter("emergency-assessment", "encountertype.emergency-assessment")).module);
		assertEquals(ModuleAccess.GENERAL_CONSULTATION, classifier.assessStoredEncounter(
		    encounter(null, "encountertype.emergency-assessment")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("emergency-assessment", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("emergency-assessment", "encountertype.triage")).ambiguous);
	}

	@Test public void sickChildAssessmentIsGeneralConsultationWithAndWithoutItsForm() {
		assertEquals(ModuleAccess.GENERAL_CONSULTATION, classifier.assessStoredEncounter(
		    encounter("sick-child-assessment", "encountertype.sick-child-assessment")).module);
		assertEquals(ModuleAccess.GENERAL_CONSULTATION, classifier.assessStoredEncounter(
		    encounter(null, "encountertype.sick-child-assessment")).module);
		assertTrue(classifier.assessStoredEncounter(encounter("sick-child-assessment", "encountertype.consultation")).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("sick-child-assessment", "encountertype.triage")).ambiguous);
	}

	@Test public void frozenPncVersionsStayPnc() {
		for (String form : new String[] { "mother-pnc.v1-0", "mother-pnc.v1-1", "newborn-pnc.v1-0", "newborn-pnc.v1-1" }) {
			Ownership frozen = classifier.assessStoredEncounter(encounter(form, "encountertype.mch-pnc"));
			assertEquals(form, ModuleAccess.PNC, frozen.module);
			assertFalse(form, frozen.ambiguous);
		}
	}

	@Test public void kangarooMotherCareIsPncWithAndWithoutItsForm() {
		assertEquals(ModuleAccess.PNC,
		    classifier.assessStoredEncounter(encounter(null, "encountertype.kmc")).module);
		for (String form : new String[] { "kmc-enrolment", "kmc-daily", "kmc-end" }) {
			assertEquals(form, ModuleAccess.PNC,
			    classifier.assessStoredEncounter(encounter(form, "encountertype.kmc")).module);
			assertTrue(form, classifier.assessStoredEncounter(encounter(form, "encountertype.mch-pnc")).ambiguous);
			assertTrue(form, classifier.assessStoredEncounter(encounter(form, "encountertype.vitals")).ambiguous);
		}
	}

	@Test public void birthRecordIsPncAndDeathNotificationIsGeneralConsultation() {
		Object[][] cases = { { ModuleAccess.PNC, "birth-record" }, { ModuleAccess.GENERAL_CONSULTATION, "death-notification" } };
		for (Object[] c : cases) {
			String name = (String) c[1];
			assertEquals(name, c[0], classifier.assessStoredEncounter(encounter(name, "encountertype." + name)).module);
			assertEquals(name, c[0], classifier.assessStoredEncounter(encounter(null, "encountertype." + name)).module);
			assertTrue(name, classifier.assessStoredEncounter(encounter(name, "encountertype.mch-pnc")).ambiguous);
			assertTrue(name, classifier.assessStoredEncounter(encounter(name, "encountertype.vitals")).ambiguous);
		}
	}

	@Test public void frozenLabourFormVersionsStayLaborAndDelivery() {
		for (String form : new String[] { "1-first-and-second-stage-of-labor-and-delivery.v1-2",
		        "1-first-and-second-stage-of-labor-and-delivery.v1-3",
		        "3-third-stage-of-labor-and-delivery.v1-0", "3-third-stage-of-labor-and-delivery.v1-1",
		        "3-third-stage-of-labor-and-delivery.v1-2", "3-third-stage-of-labor-and-delivery.v1-3",
		        "4-fourth-stage-monitoring-for-woman-and-baby.v1-1", "4-fourth-stage-monitoring-for-woman-and-baby.v1-2",
		        "4-fourth-stage-monitoring-for-woman-and-baby.v1-3" }) {
			Ownership frozen = classifier.assessStoredEncounter(encounter(form, "encountertype.labor-delivery"));
			assertEquals(form, ModuleAccess.LABOR_AND_DELIVERY, frozen.module);
			assertFalse(form, frozen.ambiguous);
		}
	}

	@Test public void dedicatedTypesClassifyFormlessEncountersAndConsultationAloneDoesNot() {
		String[][] cases = { { "TB_SCREENING", "tb-screening" }, { "ANC", "anc" }, { "ANC", "anc-initial" },
		    { "ANC", "anc-followup" }, { "PNC", "pnc" }, { "PNC", "mch-pnc" },
		    { "FAMILY_PLANNING", "family-planning" }, { "FAMILY_PLANNING", "mch-family-planning" },
		    { "FAMILY_PLANNING", "cancer-screening" },
		    { "LABOR_AND_DELIVERY", "labor-delivery" }, { "LABOR_AND_DELIVERY", "labour-admission" },
		    { "LABOR_AND_DELIVERY", "delivery" }, { "LABOR_AND_DELIVERY", "partograph" },
		    { "GENERAL_CONSULTATION", "nutrition-admission" }, { "GENERAL_CONSULTATION", "nutrition-followup" } };
		for (String[] c : cases) {
			assertEquals(ModuleAccess.valueOf(c[0]), classifier.assessStoredEncounter(encounter(null, "encountertype." + c[1])).module);
		}
		assertEquals(ModuleAccess.LABORATORY, classifier.assessStoredEncounter(encounter(null, "encountertypes.lab-results")).module);
		assertEquals(ModuleAccess.IMMUNIZATION, classifier.assessStoredEncounter(encounter(null, "encountertypes.immunizations")).module);
		assertTrue(classifier.assessStoredEncounter(encounter(null, "encountertype.consultation")).isUnrelated());
		Encounter unknownForm = encounter(null, "encountertype.anc-initial");
		Form unrecognised = new Form();
		unrecognised.setUuid("unrecognised-historical-form");
		unknownForm.setForm(unrecognised);
		assertTrue(classifier.assessStoredEncounter(unknownForm).ambiguous);
		assertTrue(classifier.assessStoredEncounter(encounter("immunization", "encountertype.anc-initial")).ambiguous);
	}

	@Test public void triageVitalsAndAppointmentsStayExcluded() {
		assertTrue(classifier.assessStoredEncounter(encounter("triage", "encountertype.triage")).excluded);
		assertTrue(classifier.assessStoredEncounter(encounter(null, "encountertype.vitals")).excluded);
		assertTrue(classifier.assessObservation(obs(encounter(null, "encountertype.vitals"), null)).excluded);
		assertTrue(classifier.appointment().excluded);
	}

	@Test public void conceptTextIsNotOwnership() {
		Obs obs = new Obs();
		obs.setValueText("ANC TB Screening");
		assertTrue(classifier.assessObservation(obs).isUnrelated());
		assertEquals("ANC TB Screening", obs.getValueText());
	}

	@Test public void standaloneOrdersSeparateLaboratoryAndPharmacy() {
		assertEquals(ModuleAccess.LABORATORY, classifier.assessOrder(order(false)).module);
		assertEquals(ModuleAccess.PHARMACY, classifier.assessOrder(order(true)).module);
		assertEquals(ModuleAccess.LABORATORY, classifier.assessOrder(new TestOrder()).module);
		assertEquals(ModuleAccess.PHARMACY, classifier.assessOrder(new DrugOrder()).module);
		Order lab = order(false);
		OrderType child = new OrderType();
		child.setUuid("persisted-test-subtype");
		child.setParent(lab.getOrderType());
		lab.setOrderType(child);
		assertEquals(ModuleAccess.LABORATORY, classifier.assessOrder(lab).module);
		child.setParent(child);
		assertTrue(classifier.assessOrder(lab).ambiguous);
		Order unsupported = new Order();
		assertTrue(classifier.assessOrder(unsupported).ambiguous);
		Order conflict = order(true);
		conflict.setOrderType(order(false).getOrderType());
		assertTrue(classifier.assessOrder(conflict).ambiguous);
	}

	@Test public void ancObservationWithALaboratoryOrderIsLaboratory() {
		Obs result = obs(encounter("anc-initial", "encountertype.anc-initial"), order(false));
		assertEquals(ModuleAccess.LABORATORY, classifier.assessObservation(result).module);
		Obs medication = obs(encounter("anc-initial", "encountertype.anc-initial"), order(true));
		assertEquals(ModuleAccess.PHARMACY, classifier.assessObservation(medication).module);
	}

	@Test public void ordersCannotReclassifyVitalsOrTriage() {
		Encounter[] excluded = { encounter(null, "encountertype.vitals"), encounter("triage", "encountertype.triage") };
		for (Encounter e : excluded) {
			assertTrue(classifier.assessObservation(obs(e, null)).excluded);
			assertTrue(classifier.assessObservation(obs(e, order(true))).excluded);
			assertTrue(classifier.assessObservation(obs(e, order(false))).excluded);
		}
	}

	@Test public void selfAndMutualCyclesStayAmbiguousEvenWithOrders() {
		for (boolean drug : new boolean[] { true, false }) {
			Obs self = obs(null, order(drug));
			self.setObsGroup(self);
			assertTrue(classifier.assessObservation(self).ambiguous);
			Obs child = obs(null, order(drug));
			Obs parent = obs(null, order(drug));
			child.setObsGroup(parent);
			parent.setObsGroup(child);
			assertTrue(classifier.assessObservation(child).ambiguous);
		}
	}

	@Test public void conflictingParentAndChildOrdersFailClosedInBothDirections() {
		for (boolean drug : new boolean[] { true, false }) {
			Obs parent = obs(null, order(drug));
			Obs child = obs(null, order(!drug));
			child.setObsGroup(parent);
			assertTrue(classifier.assessObservation(child).ambiguous);
		}
	}

	@Test public void matchingOrdersCannotHideConflictingEncounters() {
		Obs parent = obs(encounter("immunization", "encountertype.consultation"), order(true));
		Obs child = obs(encounter("anc-initial", "encountertype.anc-initial"), order(true));
		child.setObsGroup(parent);
		assertTrue(classifier.assessObservation(child).ambiguous);
		Obs labOnPharmacy = obs(encounter(null, "encountertypes.lab-results"), order(true));
		assertTrue(classifier.assessObservation(labOnPharmacy).ambiguous);
	}

	@Test public void excludedGroupProvenanceWinsOverAChildOrder() {
		Obs parent = obs(encounter(null, "encountertype.vitals"), null);
		Obs child = obs(null, order(false));
		child.setObsGroup(parent);
		assertTrue(classifier.assessObservation(child).excluded);
		parent.setObsGroup(child);
		assertTrue(classifier.assessObservation(child).ambiguous);
	}

	@Test public void aChildWithoutItsOwnEvidenceInheritsTheParentModule() {
		Obs parent = obs(encounter("immunization", "encountertype.consultation"), null);
		Obs child = new Obs();
		child.setObsGroup(parent);
		assertEquals(ModuleAccess.IMMUNIZATION, classifier.assessObservation(child).module);
		child.setEncounter(encounter("anc-initial", "encountertype.anc-initial"));
		assertTrue(classifier.assessObservation(child).ambiguous);
	}

	@Test public void dispenseRequiresAPharmacyOrder() {
		assertEquals(ModuleAccess.PHARMACY, classifier.assessDispense(order(true)).module);
		assertTrue(classifier.assessDispense(order(false)).ambiguous);
		assertTrue(classifier.assessDispense(null).ambiguous);
	}
}
