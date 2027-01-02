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
import static org.junit.Assert.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergy;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.Condition;
import org.openmrs.ConditionClinicalStatus;
import org.openmrs.ConditionVerificationStatus;
import org.openmrs.Diagnosis;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.MedicationDispense;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.controller.LiberiaEMRFormsController;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.module.webservices.rest.web.v1_0.resource.openmrs1_8.ObsResource1_8;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** A private consultation for every shipped role, at the service and over REST (LE-351). */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class PrivateConsultationRolesTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String ROLE = "Private Consultation Provider";
	private static final String PRIVILEGE = "Manage Private Consultation";
	private static final String NAME = "Private Consultation";
	private static final List<String> CLINICAL = Arrays.asList("Nurse", "Midwife", "Physician Assistant", "Clinician");
	private Patient patient;
	private EncounterType type;
	private Form form;
	private Encounter stored;
	private String visit;
	private String condition;
	private String obs;
	private String diagnosis;

	@Before public void record() {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		patient = Context.getPatientService().getPatient(8);
		Privilege privilege = Context.getUserService().savePrivilege(new Privilege(PRIVILEGE, PRIVILEGE));
		type = new EncounterType(NAME, NAME);
		type.setUuid(ContentUuids.get("var.encountertype.private-consultation.uuid"));
		type.setViewPrivilege(privilege);
		type.setEditPrivilege(privilege);
		type = Context.getEncounterService().saveEncounterType(type);
		form = new Form();
		form.setName(NAME);
		form.setVersion("1.0");
		form.setPublished(true);
		form.setEncounterType(type);
		form.setUuid(ContentUuids.get("var.form.private-consultation.uuid"));
		form = Context.getFormService().saveForm(form);
		Visit open = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		open.setLocation(Context.getLocationService().getLocation(1));
		open = Context.getVisitService().saveVisit(open);
		visit = open.getUuid();
		Encounter encounter = fresh();
		encounter.setVisit(open);
		Diagnosis finding = new Diagnosis(encounter, new CodedOrFreeText(null, null, "private finding"),
		        ConditionVerificationStatus.CONFIRMED, 1, patient);
		encounter.setDiagnoses(new HashSet<>(Collections.singleton(finding)));
		stored = Context.getEncounterService().saveEncounter(encounter);
		open.addEncounter(stored);
		obs = stored.getAllObs().iterator().next().getUuid();
		diagnosis = finding.getUuid();
		Condition problem = new Condition();
		problem.setPatient(patient);
		problem.setCondition(new CodedOrFreeText(null, null, "a problem"));
		problem.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
		problem.setEncounter(stored);
		condition = Context.getConditionService().saveCondition(problem).getUuid();
		Context.flushSession();
	}

	private Encounter fresh() {
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(type);
		encounter.setForm(form);
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		Obs answer = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
		// Inside the range that the test data of core gives a man in some cases.
		answer.setValueNumeric(70.0);
		encounter.addObs(answer);
		return encounter;
	}

	/** Also with every general privilege, which a site could add to a role. */
	@Test public void noShippedRoleReadsOrWritesOne() throws Exception {
		Set<String> general = new HashSet<>(Arrays.asList(PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.ADD_ENCOUNTERS,
		    PrivilegeConstants.EDIT_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.ADD_OBS, PrivilegeConstants.EDIT_OBS,
		    PrivilegeConstants.GET_DIAGNOSES, PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_VISITS, PrivilegeConstants.GET_CONDITIONS));
		int asked = 0;
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			if (ROLE.equals(role.getKey())) { continue; }
			Set<String> privileges = new HashSet<>(role.getValue());
			for (boolean more : new boolean[] { false, true }) {
				if (more) { privileges.addAll(general); }
				Context.authenticate("admin", "test");
				Encounter fresh = fresh();
				ShippedRoles.signIn(role.getKey(), privileges);
				String label = role.getKey() + (more ? " with every general privilege" : "");
				assertNull(label, read(() -> Context.getEncounterService().getEncounter(stored.getEncounterId())));
				assertNull(label, read(() -> Context.getEncounterService().getEncounterByUuid(stored.getUuid())));
				assertNull(label, read(() -> Context.getObsService().getObsByUuid(obs)));
				assertNull(label, read(() -> Context.getDiagnosisService().getDiagnosisByUuid(diagnosis)));
				assertNull(label, read(() -> Context.getEncounterService().saveEncounter(fresh)));
				asked += sees(label, false);
			}
		}
		assertTrue("the pages answered", asked > 50);
	}

	@Test public void aClinicalRoleWithTheAdditionalRoleReadsAndWrites() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		for (String name : CLINICAL) {
			Context.authenticate("admin", "test");
			Encounter fresh = fresh();
			both(name, roles);
			assertNotNull(name, read(() -> Context.getEncounterService().getEncounter(stored.getEncounterId())));
			assertNotNull(name, read(() -> Context.getObsService().getObsByUuid(obs)));
			assertNotNull(name, Context.getEncounterService().saveEncounter(fresh).getEncounterId());
			assertTrue(name, sees(name, true) > 0);
		}
	}

	/** The additional role opens nothing on its own, not even the patient. */
	@Test public void theAdditionalRoleAloneOpensNoPatient() throws Exception {
		ShippedRoles.signIn(ROLE, ShippedRoles.all().get(ROLE));
		assertNull(read(() -> Context.getPatientService().getPatient(8)));
		assertNull(read(() -> Context.getEncounterService().getEncounter(stored.getEncounterId())));
	}

	/** The forms menu lists it only for a user who may save one, inside the matrix and outside it. */
	@Test public void theFormsMenuListsItForTheAdditionalRoleOnly() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		for (Map.Entry<String, Set<String>> role : roles.entrySet()) {
			if (ROLE.equals(role.getKey())) { continue; }
			Set<String> privileges = new HashSet<>(role.getValue());
			privileges.addAll(Arrays.asList(PrivilegeConstants.GET_FORMS, PrivilegeConstants.GET_PATIENTS));
			ShippedRoles.signIn(role.getKey(), privileges);
			assertFalse(role.getKey(), menu().contains(NAME));
		}
		for (String name : CLINICAL) {
			both(name, roles);
			assertTrue(name, menu().contains(NAME));
		}
	}

	private String menu() {
		org.springframework.http.ResponseEntity<Map<String, Object>> answer = new LiberiaEMRFormsController().getForms(patient.getUuid());
		assertEquals(200, answer.getStatusCode().value());
		return String.valueOf(answer.getBody());
	}

	/** A merge by a user who may not read the record takes it along. The user is told nothing and still sees nothing. */
	@Test public void aMergeMovesItForAUserWhoMayNotReadIt() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		Set<String> full = new HashSet<>(roles.get("Privilege Level: Full"));
		Set<String> withAJob = new HashSet<>(full);
		withAJob.addAll(roles.get("Registrar"));
		// The record of another type with a view privilege, as the HIV and SRH types have one.
		Context.authenticate("admin", "test");
		Map<String, EncounterType> types = new java.util.LinkedHashMap<>();
		types.put("Manage Private Consultation", type);
		Privilege view = Context.getUserService().savePrivilege(new Privilege("Manage General Consultation", "QA"));
		for (String name : new String[] { "hiv-care-visit", "srh-visit" }) {
			EncounterType other = new EncounterType(name, name);
			other.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid"));
			other.setViewPrivilege(view);
			other.setEditPrivilege(view);
			types.put(name, Context.getEncounterService().saveEncounterType(other));
		}
		int[][] clients = { { 7, 8 }, { 6, 7 } };
		int run = 0;
		for (Map.Entry<String, Set<String>> role : new java.util.LinkedHashMap<String, Set<String>>() {{
			put("Privilege Level: Full", full);
			put("Registrar", withAJob);
		}}.entrySet()) {
			Context.authenticate("admin", "test");
			Patient kept = Context.getPatientService().getPatient(clients[run][0]);
			Patient away = Context.getPatientService().getPatient(clients[run++][1]);
			java.util.List<String> moved = new java.util.ArrayList<>();
			for (EncounterType each : types.values()) {
				Encounter encounter = fresh();
				encounter.setPatient(away);
				encounter.setEncounterType(each);
				encounter.setForm(null);
				for (Obs answer : encounter.getAllObs()) { answer.setPerson(away); }
				moved.add(Context.getEncounterService().saveEncounter(encounter).getUuid());
			}
			Map<String, String> others = others(away, moved.get(0), 3 + run);
			Context.flushSession();
			String label = role.getKey();
			ShippedRoles.signIn(label, role.getValue());
			Context.flushSession();
			// As in a new request.
			Context.clearSession();
			Context.getPatientService().mergePatients(Context.getPatientService().getPatient(kept.getPatientId()),
			    Context.getPatientService().getPatient(away.getPatientId()));
			Context.flushSession();
			assertFalse(label, Context.hasPrivilege(PRIVILEGE));
			for (String privilege : Arrays.asList(PrivilegeConstants.GET_MEDICATION_DISPENSE, PrivilegeConstants.EDIT_MEDICATION_DISPENSE,
			    PrivilegeConstants.EDIT_CONDITIONS, PrivilegeConstants.EDIT_ALLERGIES)) {
				assertEquals(label + ", after the merge: " + privilege, role.getValue().contains(privilege), Context.hasPrivilege(privilege));
			}
			for (String uuid : moved) { assertNull(label, read(() -> Context.getEncounterService().getEncounterByUuid(uuid))); }
			Context.clearSession();
			for (String uuid : moved) {
				Object[] row = (Object[]) session().createNativeQuery("select e.patient_id, e.voided, (select count(*) from obs o where "
				        + "o.encounter_id = e.encounter_id and o.voided = false and o.person_id = e.patient_id) from encounter e where e.uuid = :uuid")
				        .setParameter("uuid", uuid).uniqueResult();
				assertEquals(label, kept.getPatientId(), row[0]);
				assertEquals(label + " stays", false, row[1]);
				assertEquals(label + " with its answer", 1, ((Number) row[2]).intValue());
			}
			for (Map.Entry<String, String> other : others.entrySet()) {
				// Core replaces a condition that changes with a new version.
				String version = "conditions".equals(other.getValue())
				        ? " or previous_version = (select condition_id from conditions where uuid = :uuid)" : "";
				assertEquals(label + ": " + other.getValue(), coreMovesThese() ? kept.getPatientId() : away.getPatientId(),
				    session().createNativeQuery("select patient_id from " + other.getValue() + " where voided = false and (uuid = :uuid" + version + ")")
				            .setParameter("uuid", other.getKey()).uniqueResult());
			}
			// The types keep their privileges.
			assertEquals(3L, session().createQuery("select count(t) from EncounterType t where t.viewPrivilege is not null and t.editPrivilege is not null")
			        .uniqueResult());
		}
	}

	/** What a merge also moves since OpenMRS 2.8.9: two conditions, one of them of the encounter, an allergy and a dispense. */
	private static Map<String, String> others(Patient client, String encounter, int allergen) {
		Map<String, String> others = new java.util.LinkedHashMap<>();
		for (Encounter of : new Encounter[] { null, Context.getEncounterService().getEncounterByUuid(encounter) }) {
			Condition problem = new Condition();
			problem.setPatient(client);
			problem.setCondition(new CodedOrFreeText(null, null, "a problem " + others.size()));
			problem.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
			problem.setEncounter(of);
			others.put(Context.getConditionService().saveCondition(problem).getUuid(), "conditions");
		}
		Allergy allergy = new Allergy();
		allergy.setPatient(client);
		allergy.setAllergen(new Allergen(AllergenType.DRUG, Context.getConceptService().getConcept(allergen), null));
		Context.getPatientService().saveAllergy(allergy);
		others.put(allergy.getUuid(), "allergy");
		MedicationDispense dispense = new MedicationDispense();
		dispense.setPatient(client);
		dispense.setConcept(Context.getConceptService().getConcept(3));
		dispense.setStatus(Context.getConceptService().getConcept(4));
		others.put(Context.getMedicationDispenseService().saveMedicationDispense(dispense).getUuid(), "medication_dispense");
		return others;
	}

	private static boolean coreMovesThese() {
		return Arrays.stream(org.openmrs.person.PersonMergeLogData.class.getMethods()).anyMatch(method -> "addMovedCondition".equals(method.getName()));
	}

	/** As the documentation says: who does not hold the privilege cannot give the role, nor save the account of somebody who has it. */
	@Test public void onlySomebodyWhoHoldsThePrivilegeGivesTheRole() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		ShippedRoles.signIn(ROLE, roles.get(ROLE));
		String nurse = ShippedRoles.signIn("Nurse", roles.get("Nurse"));
		Set<String> administrator = new HashSet<>(roles.get("Privilege Level: Full"));
		administrator.addAll(roles.get("Nurse"));
		administrator.addAll(Arrays.asList(PrivilegeConstants.GET_USERS, PrivilegeConstants.EDIT_USERS, PrivilegeConstants.GET_ROLES));
		ShippedRoles.signIn("QA administrator", administrator);
		User user = Context.getUserService().getUserByUsername(nurse);
		user.addRole(Context.getUserService().getRole(ROLE));
		try {
			Context.getUserService().saveUser(user);
			org.junit.Assert.fail("should have been refused");
		}
		catch (APIException refused) {
			assertTrue(refused.getMessage(), refused.getMessage().contains(PRIVILEGE) || refused.getMessage().contains("you.must.have.privilege"));
		}
	}

	private static org.hibernate.Session session() {
		return Context.getRegisteredComponents(org.hibernate.SessionFactory.class).get(0).getCurrentSession();
	}

	/** The same answer for a visit that holds a hidden encounter and for one that holds a visible one. */
	@Test public void aVisitThatHoldsAnEncounterIsNotVoided() throws Exception {
		Context.authenticate("admin", "test");
		EncounterType ward = Context.getEncounterService().saveEncounterType(new EncounterType("QA ward", "QA ward"));
		String visible = visitWith(ward).getUuid();
		String empty = visitWith(null).getUuid();
		Visit last = visitWith(ward);
		Context.getEncounterService().voidEncounter(last.getEncounters().iterator().next(), "QA");
		Context.flushSession();
		Set<String> full = ShippedRoles.all().get("Privilege Level: Full");
		ShippedRoles.signIn("Privilege Level: Full", full);
		Context.clearSession();
		MockHttpServletResponse hidden = delete("visit", visit);
		// REST 3.5.0 answers 400 to a refusal of this kind. Older versions have no handler for it.
		assertTrue(hidden.getStatus() >= 400);
		assertTrue(hidden.getContentAsString().contains("This visit cannot be deleted. Ask a system administrator."));
		MockHttpServletResponse other = delete("visit", visible);
		assertEquals(hidden.getStatus(), other.getStatus());
		assertEquals(message(hidden), message(other));
		assertTrue(delete("visit", empty).getStatus() < 300);
		assertTrue(delete("visit", last.getUuid()).getStatus() < 300);
		Context.flushSession();
		Context.clearSession();
		assertEquals("nothing was voided", 2L, session().createQuery("select count(e) from Encounter e where e.voided = false and e.visit.voided = false "
		        + "and e.visit.uuid in (:uuids)").setParameterList("uuids", Arrays.asList(visit, visible)).uniqueResult());
		// A role without Delete Visits is told that, whatever the visit holds.
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		assertEquals(403, delete("visit", visit).getStatus());
		Context.authenticate("admin", "test");
		assertTrue(delete("visit", visible).getStatus() < 300);
	}

	/** The encounters, and then the visits, of this client that are not voided; and whether the client is. */
	private static String left(Patient client) {
		Context.flushSession();
		Context.clearSession();
		return session().createNativeQuery("select count(*) from encounter where voided = false and patient_id = :id").setParameter("id", client.getId()).uniqueResult()
		        + " encounters, " + session().createNativeQuery("select count(*) from visit where voided = false and patient_id = :id").setParameter("id", client.getId()).uniqueResult()
		        + " visits, client " + (Boolean.TRUE.equals(session().createNativeQuery("select voided from patient where patient_id = :id").setParameter("id", client.getId()).uniqueResult()) ? "deleted" : "kept");
	}

	private EncounterType withPrivilege(String name) {
		EncounterType other = new EncounterType(name, name);
		other.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid"));
		Privilege view = Context.getUserService().getPrivilege("Manage General Consultation");
		if (view == null) { view = Context.getUserService().savePrivilege(new Privilege("Manage General Consultation", "QA")); }
		other.setViewPrivilege(view);
		other.setEditPrivilege(view);
		return Context.getEncounterService().saveEncounterType(other);
	}

	private static void undelete(String resource, String uuid) throws Exception {
		org.openmrs.module.webservices.rest.SimpleObject body = new org.openmrs.module.webservices.rest.SimpleObject();
		body.add("deleted", "false");
		Context.getRegisteredComponents(MainResourceController.class).get(0).update(resource, uuid, body,
		    new MockHttpServletRequest("POST", "/openmrs/ws/rest/v1/" + resource + "/" + uuid), new MockHttpServletResponse());
	}

	/** An ordinary and an HIV encounter in a visit each, and one without a visit, next to the private one. */
	private void moreRecords() {
		EncounterType ward = Context.getEncounterService().saveEncounterType(new EncounterType("QA ward", "QA ward"));
		visitWith(ward);
		visitWith(withPrivilege("hiv-care-visit"));
		Encounter loose = fresh();
		loose.setEncounterType(ward);
		loose.setForm(null);
		Context.getEncounterService().saveEncounter(loose);
	}

	/** DELETE of the patient resource, which voids the visits one by one before the client. */
	@Test public void aSuperUserDeletesAClientWithRecordsAndRestoresThem() throws Exception {
		moreRecords();
		// The dataset has no preferred identifier, and core does not restore a client without one.
		patient.getActiveIdentifiers().get(0).setPreferred(true);
		Context.getPatientService().savePatient(patient);
		String before = left(patient);
		assertEquals("4 encounters, 3 visits, client kept", before);
		assertTrue(delete("patient", patient.getUuid()).getStatus() < 300);
		assertEquals("0 encounters, 0 visits, client deleted", left(patient));
		undelete("patient", patient.getUuid());
		assertTrue(left(patient).endsWith("0 visits, client kept"));
		// OpenMRS restores a client without the visits. Each visit brings back what was voided with it.
		for (Object uuid : session().createNativeQuery("select uuid from visit where void_reason = 'Patient deleted' and patient_id = :id")
		        .setParameter("id", patient.getId()).list()) { undelete("visit", (String) uuid); }
		assertEquals(before, left(patient));
	}

	/** Nothing is voided, and the answer does not tell a hidden record from a visible one. */
	@Test public void aClientWithRecordsIsNotDeletedByOthersAndNotInPart() throws Exception {
		Patient hidden = patient;
		Patient visible = Context.getPatientService().getPatient(7);
		// The first visit of each client is empty, and would be voided before the one that is refused.
		patient = visible;
		visitWith(null);
		patient = hidden;
		Visit empty = visitWith(null);
		empty.setStartDatetime(new Date(System.currentTimeMillis() - 3600000));
		Context.getVisitService().saveVisit(empty);
		String[] before = { left(hidden), left(visible) };
		Set<String> full = ShippedRoles.all().get("Privilege Level: Full");
		ShippedRoles.signIn("Privilege Level: Full", full);
		MockHttpServletResponse first = delete("patient", hidden.getUuid());
		MockHttpServletResponse second = delete("patient", visible.getUuid());
		assertTrue(first.getContentAsString(), first.getContentAsString().contains("This client cannot be deleted. Ask a system administrator."));
		assertTrue(first.getStatus() >= 400 && first.getStatus() != 403);
		assertEquals(first.getStatus(), second.getStatus());
		assertEquals(message(first), message(second));
		assertEquals(before[0], left(hidden));
		assertEquals(before[1], left(visible));

		// A user who may delete visits but no client is told so before a visit is gone.
		Set<String> visitsOnly = new HashSet<>(full);
		visitsOnly.remove(PrivilegeConstants.DELETE_PATIENTS);
		ShippedRoles.signIn("QA visits only", visitsOnly);
		assertEquals(403, delete("patient", hidden.getUuid()).getStatus());
		assertEquals(before[0], left(hidden));
	}

	/** Without visits REST voids the client at once. */
	@Test public void aRecordOutsideAVisitCountsAsWell() throws Exception {
		Patient none = Context.getPatientService().getPatient(6);
		patient = none;
		Encounter loose = Context.getEncounterService().saveEncounter(fresh());
		for (Visit each : Context.getVisitService().getVisitsByPatient(none)) { Context.getVisitService().voidVisit(each, "QA"); }
		if (loose.getVoided()) { Context.getEncounterService().unvoidEncounter(loose); }
		String before = left(none);
		ShippedRoles.signIn("Privilege Level: Full", ShippedRoles.all().get("Privilege Level: Full"));
		assertTrue(delete("patient", none.getUuid()).getStatus() >= 400);
		assertEquals(before, left(none));
	}

	@Test public void aClientWithoutRecordsIsDeletedAsBefore() throws Exception {
		Context.authenticate("admin", "test");
		for (int visits = 0; visits < 3; visits += 2) {
			Patient made = Context.getPatientService().getPatient(visits == 0 ? 6 : 2);
			for (Encounter each : Context.getEncounterService().getEncountersByPatient(made)) { Context.getEncounterService().voidEncounter(each, "QA"); }
			for (Visit each : Context.getVisitService().getVisitsByPatient(made)) { Context.getVisitService().voidVisit(each, "QA"); }
			patient = made;
			for (int i = 0; i < visits; i++) { visitWith(null); }
			assertEquals("0 encounters, " + visits + " visits, client kept", left(made));
			ShippedRoles.signIn("Privilege Level: Full", ShippedRoles.all().get("Privilege Level: Full"));
			MockHttpServletResponse answer = delete("patient", made.getUuid());
			assertTrue(answer.getContentAsString(), answer.getStatus() < 300);
			assertEquals("0 encounters, 0 visits, client deleted", left(made));
			Context.authenticate("admin", "test");
		}
	}

	/** As the merge of two visits does: the encounters are moved, and the visit that is left empty is voided. */
	@Test public void aVisitWhoseEncountersWereMovedIsVoided() throws Exception {
		Context.authenticate("admin", "test");
		EncounterType ward = Context.getEncounterService().saveEncounterType(new EncounterType("QA ward", "QA ward"));
		Visit from = visitWith(ward);
		Visit to = visitWith(null);
		Context.flushSession();
		ShippedRoles.signIn("Privilege Level: Full", ShippedRoles.all().get("Privilege Level: Full"));
		for (Encounter encounter : new java.util.ArrayList<>(from.getEncounters())) {
			to.addEncounter(encounter);
			Context.getEncounterService().saveEncounter(encounter);
		}
		from.setEncounters(null);
		assertTrue(Context.getVisitService().voidVisit(from, "QA").getVoided());
	}

	/** Without the stack that an older REST adds. */
	private static String message(MockHttpServletResponse response) throws Exception {
		com.fasterxml.jackson.databind.JsonNode error = MAPPER.readTree(response.getContentAsString()).get("error");
		return error.get("message") + " " + error.get("code") + " " + error.get("globalErrors");
	}

	private Visit visitWith(EncounterType holds) {
		Visit made = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		made.setLocation(Context.getLocationService().getLocation(1));
		made = Context.getVisitService().saveVisit(made);
		if (holds != null) {
			Encounter encounter = fresh();
			encounter.setEncounterType(holds);
			encounter.setForm(null);
			encounter.setVisit(made);
			made.addEncounter(Context.getEncounterService().saveEncounter(encounter));
		}
		return made;
	}

	private static MockHttpServletResponse delete(String resource, String uuid) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/openmrs/ws/rest/v1/" + resource + "/" + uuid);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		Object rendered = null;
		try { rest.delete(resource, uuid, "QA", request, response); }
		catch (Exception e) {
			// As Spring does: the handler of this exception where REST has one, which answers 400, or the general one.
			java.lang.reflect.Method handler = null;
			for (java.lang.reflect.Method method : rest.getClass().getMethods()) {
				if ("validationExceptionHandler".equals(method.getName()) && method.getParameterTypes()[0].isInstance(e)) { handler = method; }
			}
			rendered = handler == null ? rest.handleException(e, request, response) : handler.invoke(rest, e, request, response);
		}
		if (rendered != null) { response.getWriter().write(MAPPER.writeValueAsString(rendered)); }
		return response;
	}

	/** The form sends the time of the event to the minute. Reports work out the time since the event from it. */
	@Test public void theTimeOfTheEventIsStoredToTheMinute() throws Exception {
		Concept question = new Concept();
		question.addName(new ConceptName("time of the event", Locale.ENGLISH));
		question.addDescription(new ConceptDescription("time of the event", Locale.ENGLISH));
		question.setDatatype(Context.getConceptService().getConceptDatatypeByName("Datetime"));
		question.setConceptClass(Context.getConceptService().getConceptClass(1));
		Obs answer = new Obs(patient, Context.getConceptService().saveConcept(question), new Date(), null);
		ObsResource1_8.setValue(answer, "2026-12-25 21:30");
		assertEquals("2026-12-25 21:30:00", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(answer.getValueDatetime()));
	}

	/** Two roles of one account, as an administrator assigns them. */
	private void both(String job, Map<String, Set<String>> roles) throws Exception {
		ShippedRoles.signIn(ROLE, roles.get(ROLE));
		String username = ShippedRoles.signIn(job, roles.get(job));
		Context.authenticate("admin", "test");
		User user = Context.getUserService().getUserByUsername(username);
		Role additional = Context.getUserService().getRole(ROLE);
		user.addRole(additional);
		Context.getUserService().saveUser(user);
		Context.flushSession();
		Context.authenticate(username, ShippedRoles.PASSWORD);
	}

	private interface Read { Object run(); }

	private static Object read(Read read) {
		try { return read.run(); }
		catch (APIException refused) { return null; }
	}

	/** Asks for everything that could show the record. Gives the number of answers that were not an error. */
	private int sees(String label, boolean expected) throws Exception {
		Context.clearSession();
		int answered = 0;
		boolean shown = false;
		String[][] requests = { { "encounter", stored.getUuid(), "full" }, { "obs", obs, "full" }, { "patientdiagnoses", diagnosis, "full" },
		        { "visit", visit, null }, { "visit", visit, "full" }, { "condition", condition, "full" },
		        { "visit", visit, "custom:(uuid,encounters:(uuid,display,encounterType,form,obs:(uuid,display,value)))" },
		        { "condition", condition, "custom:(uuid,encounter:(uuid,display,encounterType,form,location,obs:(uuid,value)))" },
		        { "encounter", null, "full" }, { "encounter", null, null }, { "obs", null, "full" } };
		for (String[] request : requests) {
			MockHttpServletResponse response = get(request[0], request[1], request[2]);
			String body = response.getContentAsString();
			boolean found = body.contains(NAME) || body.contains(obs) || body.contains("private finding");
			if (!expected) { assertFalse(label + " " + Arrays.toString(request) + " " + body, found); }
			shown |= found;
			if (response.getStatus() == 200) { answered++; }
		}
		assertEquals(label, expected, shown);
		return answered;
	}

	/** One record, or without a uuid the list of this patient. */
	private MockHttpServletResponse get(String resource, String uuid, String representation) throws Exception {
		String path = "/rest/v1/" + resource + (uuid == null ? "" : "/" + uuid);
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(path);
		if (representation != null) { request.addParameter("v", representation); }
		if (uuid == null) { request.addParameter("patient", patient.getUuid()); }
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try { rendered = uuid == null ? rest.get(resource, request, response) : rest.retrieve(resource, uuid, request, response); }
			catch (Exception e) {
				try { rendered = rest.handleException(e, request, response); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
		return response;
	}
}
