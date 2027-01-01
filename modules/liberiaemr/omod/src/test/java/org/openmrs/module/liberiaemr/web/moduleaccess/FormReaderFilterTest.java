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
import static org.junit.Assert.assertTrue;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * Visits, encounters, and FHIR searches for the two roles that open forms without Get Encounters (LE-662, LE-645).
 * The body stands for what REST or FHIR rendered, and holds every record. The filter leaves the readable ones.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class FormReaderFilterTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String CONSULTATION = "Manage General Consultation";
	private static final String[] TYPES = { "anc-initial", "hiv-care-visit", "srh-visit", "mch-family-planning", "vitals", "ward" };
	private static final String VISIT = "/ws/rest/v1/visit/uuid";
	private static final String ENCOUNTER = "/ws/rest/v1/encounter";
	private static final String FHIR = "/ws/fhir2/R4/";
	private final Map<String, Encounter> stored = new LinkedHashMap<>();
	/** What the renderer was allowed to see, as REST asks before it renders a nested record. */
	private boolean rendersAnswers;

	@Before public void records() {
		ModuleAccessInstaller.install();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		Patient patient = Context.getPatientService().getPatient(2);
		for (String name : TYPES) {
			EncounterType type = new EncounterType("filter " + name, name);
			if (!"ward".equals(name)) { type.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid")); }
			if (name.startsWith("hiv") || name.startsWith("srh")) { type.setViewPrivilege(privilege(CONSULTATION)); }
			Encounter encounter = new Encounter();
			encounter.setPatient(patient);
			encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
			encounter.setEncounterDatetime(new Date());
			encounter.setLocation(Context.getLocationService().getLocation(1));
			Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
			obs.setValueNumeric(50.0);
			encounter.addObs(obs);
			stored.put(name, Context.getEncounterService().saveEncounter(encounter));
		}
		Context.flushSession();
	}

	@Test public void aVisitAndAnEncounterListKeepTheEncountersOfTheModulesWithTheirAnswers() throws Exception {
		physicianAssistant(true);
		for (String path : new String[] { VISIT, ENCOUNTER }) {
			for (String list : new String[] { "encounters", "nonVoidedEncounters" }) {
				String filtered = get(path, encounters(list, "obs"));
				assertEquals(path + list, "[anc-initial, hiv-care-visit, srh-visit]", with(filtered, false));
				assertEquals(path + list, "[anc-initial, hiv-care-visit, srh-visit]", with(filtered, true));
				assertTrue("the renderer writes the answers", rendersAnswers);
			}
		}
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
		facilityInCharge();
		String filtered = get(VISIT, encounters("encounters", "obs"));
		assertEquals("[anc-initial, hiv-care-visit, mch-family-planning, srh-visit]", with(filtered, true));
		assertTrue(rendersAnswers);
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
	}

	@Test public void hivAndSrhStayHiddenOnEveryPathFromAReaderOfObservationsWhoMayNotSeeThem() throws Exception {
		physicianAssistant(false);
		assertTrue(Context.hasPrivilege(PrivilegeConstants.GET_OBS));
		for (String path : new String[] { VISIT, "/ws/rest/v1/visit", ENCOUNTER, ENCOUNTER + "/uuid", "/ws/rest/v1/obs" }) {
			for (String answers : new String[] { "obs", "allObs" }) {
				String filtered = get(path, encounters("encounters", answers));
				assertEquals(path, "[anc-initial]", with(filtered, false));
				assertEquals(path, "[anc-initial]", with(filtered, true));
			}
		}
		assertEquals("[anc-initial, vitals]", with(get("/ws/rest/v1/obs", observations("obs")), true));
		assertEquals("[anc-initial, vitals]", with(get(FHIR + "Observation", fhir("Observation")), true));
		assertEquals("[anc-initial]", with(get(FHIR + "Encounter", fhir("Encounter")), false));
	}

	/** The national forms share the Consultation type, so the type alone does not name the module. */
	@Test public void anEncounterRenderedWithoutItsFormIsDecidedFromTheStoredOne() throws Exception {
		EncounterType consultation = new EncounterType("filter consultation", "Shared by several forms");
		consultation.setUuid(ContentUuids.get("var.encountertype.consultation.uuid"));
		consultation = Context.getEncounterService().saveEncounterType(consultation);
		String[] uuids = new String[2];
		for (int i = 0; i < 2; i++) {
			Form form = new Form();
			form.setName("filter form " + i);
			form.setVersion("1.0");
			form.setEncounterType(consultation);
			form.setUuid(ContentUuids.get("var.form." + (i == 0 ? "immunization" : "pnc-national") + ".uuid"));
			Encounter encounter = new Encounter();
			encounter.setPatient(Context.getPatientService().getPatient(2));
			encounter.setEncounterType(consultation);
			encounter.setForm(Context.getFormService().saveForm(form));
			encounter.setEncounterDatetime(new Date());
			encounter.setLocation(Context.getLocationService().getLocation(1));
			uuids[i] = Context.getEncounterService().saveEncounter(encounter).getUuid();
		}
		Context.flushSession();
		physicianAssistant(true);
		String type = ",\"encounterType\":{\"uuid\":\"" + consultation.getUuid() + "\"}}";
		assertEquals("{\"encounters\":[{\"uuid\":\"" + uuids[0] + "\"" + type + "]}",
		    get(VISIT, "{\"encounters\":[{\"uuid\":\"" + uuids[0] + "\"" + type + ",{\"uuid\":\"" + uuids[1] + "\"" + type + "]}"));
	}

	/** An answer may name the order it belongs to, and that order an encounter of another module. */
	@Test public void anEncounterThatAReadableRecordNamesIsDecidedOnItsOwn() throws Exception {
		physicianAssistant(true);
		String body = "{\"uuid\":\"" + stored.get("anc-initial").getUuid() + "\",\"visit\":{\"encounter\":" + reference("mch-family-planning")
		        + "},\"first\":{\"encounter\":" + reference("hiv-care-visit") + "}}";
		String filtered = get(ENCOUNTER + "/uuid", body);
		assertEquals("[anc-initial, hiv-care-visit]", with(filtered, false));
	}

	@Test public void observationsThatEmrapiRendersOutsideAnEncounterFollowTheSameRule() throws Exception {
		String visits = "/ws/rest/v1/emrapi/patient/uuid/visit";
		String requests = "/ws/rest/v1/emrapi/inpatient/request";
		physicianAssistant(true);
		assertEquals("[anc-initial, hiv-care-visit, srh-visit, vitals]", with(get(visits, observations("visitNotes")), true));
		assertEquals("[]", with(get(requests, "{\"dispositionObsGroup\":" + answer("ward") + "}"), true));
		as("Midwife", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, "Manage ANC");
		assertEquals("[ward]", with(get(requests, "{\"dispositionObsGroup\":" + answer("ward") + "}"), true));
	}

	@Test public void noOtherRoleOrPathIsGivenTheAnswers() throws Exception {
		as("Pharmacist", "Manage Pharmacy", "Read TB Screening", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_VISITS);
		get(VISIT, encounters("encounters", "obs"));
		assertFalse(rendersAnswers);
		as("Systems Administrator", CONSULTATION, "Manage ANC", PrivilegeConstants.GET_VISITS);
		get(ENCOUNTER, encounters("encounters", "obs"));
		assertFalse(rendersAnswers);
		facilityInCharge();
		for (String path : new String[] { "/ws/rest/v1/order", "/ws/rest/v1/queue-entry", "/ws/rest/v1/emrapi/patient/uuid/visit",
		        FHIR + "Observation" }) {
			get(path, encounters("encounters", "obs"));
			assertFalse(path, rendersAnswers && Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
			assertFalse(path, rendersAnswers);
		}
	}

	/** One FHIR resource that could not be advised, and the others that could. */
	@Test public void aFhirSearchThatWasNotDecidedGivesTheseRolesNothing() throws Exception {
		Method decided = Class.forName("org.openmrs.module.liberiaemr.moduleaccess.FhirReadableRecords")
		        .getDeclaredMethod("decided", String.class, boolean.class);
		decided.setAccessible(true);
		String counted = "{\"resourceType\":\"Bundle\",\"total\":3}";
		try {
			decided.invoke(null, "Observation", false);
			physicianAssistant(true);
			assertEquals("{\"resourceType\":\"Bundle\",\"entry\":[]}", get(FHIR + "Observation", fhir("Observation")));
			assertEquals("{\"resourceType\":\"Bundle\",\"entry\":[]}", get(FHIR + "Observation", counted));
			assertEquals("[]", with(get(FHIR + "Patient/uuid/$everything", fhir("Observation")), true));
			assertEquals("[anc-initial, hiv-care-visit, srh-visit]", with(get(FHIR + "Encounter", fhir("Encounter")), false));
			as("Nurse", CONSULTATION, "Manage ANC", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS);
			assertEquals("[anc-initial, hiv-care-visit, srh-visit, vitals, ward]", with(get(FHIR + "Observation", fhir("Observation")), true));
			assertEquals(counted, get(FHIR + "Observation", counted));
		}
		finally { decided.invoke(null, "Observation", true); }
	}

	private String encounters(String list, String answers) {
		StringBuilder body = new StringBuilder();
		for (String name : TYPES) {
			body.append(body.length() == 0 ? "" : ",").append("{\"uuid\":\"").append(stored.get(name).getUuid())
			        .append("\",\"encounterType\":{\"uuid\":\"").append(stored.get(name).getEncounterType().getUuid())
			        .append("\"},\"").append(answers).append("\":[").append(answer(name)).append("]}");
		}
		return "{\"" + list + "\":[" + body + "]}";
	}

	private String observations(String field) {
		StringBuilder body = new StringBuilder();
		for (String name : TYPES) { body.append(body.length() == 0 ? "" : ",").append(answer(name)); }
		return "{\"" + field + "\":[" + body + "]}";
	}

	private String fhir(String resource) {
		StringBuilder body = new StringBuilder();
		for (String name : TYPES) {
			String id = "Encounter".equals(resource) ? stored.get(name).getUuid() : obs(name).getUuid();
			body.append(body.length() == 0 ? "" : ",").append("{\"resource\":{\"resourceType\":\"").append(resource)
			        .append("\",\"id\":\"").append(id).append("\"}}");
		}
		return "{\"resourceType\":\"Bundle\",\"entry\":[" + body + "]}";
	}

	private String answer(String name) { return "{\"uuid\":\"" + obs(name).getUuid() + "\",\"value\":50}"; }

	private String reference(String name) { return "{\"uuid\":\"" + stored.get(name).getUuid() + "\",\"display\":\"" + name + "\"}"; }

	private Obs obs(String name) { return stored.get(name).getAllObs().iterator().next(); }

	/** The kinds of encounter that this body still holds, or whose answer it holds. */
	private String with(String body, boolean answers) {
		TreeSet<String> found = new TreeSet<>();
		for (String name : TYPES) {
			if (body.contains(answers ? obs(name).getUuid() : stored.get(name).getUuid())) { found.add(name); }
		}
		return found.toString();
	}

	private String get(String path, String body) throws Exception {
		rendersAnswers = false;
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs" + path);
		request.setServletPath(path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			// The resource reads from its service first, and renders after that.
			if (path.startsWith("/ws/rest/")) {
				Context.getVisitService().getVisitsByPatient(Context.getPatientService().getPatient(2));
				rendersAnswers = Context.hasPrivilege(PrivilegeConstants.GET_OBS)
				        && Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS);
			}
			res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
		});
		return new String(response.getContentAsByteArray(), StandardCharsets.UTF_8);
	}

	private void physicianAssistant(boolean consultation) throws Exception {
		as("Physician Assistant", "Manage ANC", "Manage Laboratory", "Manage Pharmacy", "Read Immunization",
		    PrivilegeConstants.GET_VISITS, PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_ENCOUNTER_ROLES,
		    PrivilegeConstants.GET_OBS, consultation ? CONSULTATION : "Manage ANC");
	}

	private void facilityInCharge() throws Exception {
		as("Facility in-charge", "Manage ANC", "Manage Laboratory", "Manage Pharmacy", "Manage PNC", "Manage Family Planning",
		    CONSULTATION, PrivilegeConstants.GET_VISITS, PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_ENCOUNTER_ROLES,
		    PrivilegeConstants.GET_OBS, ModulePrivileges.READ_MODULE_ORDERS);
	}

	private void as(String roleName, String... privileges) throws Exception {
		Context.authenticate("admin", "test");
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		role.addPrivilege(privilege(PrivilegeConstants.GET_PATIENTS));
		role.addPrivilege(privilege(PrivilegeConstants.GET_VISITS));
		for (String name : privileges) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "filter-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Form", null, "Reader"));
		user.getPerson().setGender("F");
		user.setUsername(username);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(username, PASSWORD);
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}
