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
		answer.setValueNumeric(50.0);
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
