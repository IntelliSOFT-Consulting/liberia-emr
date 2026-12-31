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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.CodedOrFreeText;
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
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** The response filter against stored records of a type that names a view privilege and of one that does not. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class EncounterViewFilterTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String VIEW = "Manage General Consultation";
	private static final String VISIT = "/ws/rest/v1/visit/uuid";
	private static final String EMRAPI_VISIT = "/ws/rest/v1/emrapi/patient/uuid/visit";
	private static final String ORDER = "/ws/rest/v1/order/uuid";
	private static final String FHIR = "/ws/fhir2/R4/Observation";
	private Encounter limited;
	private Encounter open;

	@Before public void records() {
		ModuleAccessInstaller.install();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		EncounterType limitedType = new EncounterType("Limited", "Names a view privilege");
		limitedType.setViewPrivilege(privilege(VIEW));
		limited = encounter(limitedType);
		open = encounter(new EncounterType("Open", "Names no view privilege"));
		Context.flushSession();
	}

	@Test public void aVisitKeepsOnlyWhatTheCallerMayView() throws Exception {
		String body = "{\"encounters\":[" + json(limited) + "," + json(open) + "]}";
		for (String role : new String[] { "Clinician", "Records Officer", "Midwife" }) {
			as(role);
			for (String path : new String[] { VISIT, EMRAPI_VISIT }) {
				String filtered = get(path, body);
				assertFalse(role + path, filtered.contains(limited.getUuid()) || filtered.contains("Limited"));
				assertTrue(role + path, filtered.contains(open.getUuid()));
			}
		}
		as("Clinician", VIEW);
		assertEquals(body, get(VISIT, body));
		as("Nurse", VIEW);
		assertEquals(body, get(EMRAPI_VISIT, body));
		Context.authenticate("admin", "test");
		assertEquals(body, get(VISIT, body));
	}

	@Test public void notesAndDiagnosesOfAVisitListFollowTheirEncounter() throws Exception {
		String body = "{\"visitNotes\":[{\"uuid\":\"" + obs(limited).getUuid() + "\"},{\"uuid\":\"" + obs(open).getUuid()
		        + "\"}],\"diagnoses\":[{\"uuid\":\"" + diagnosis(limited).getUuid() + "\"},{\"uuid\":\"" + diagnosis(open).getUuid() + "\"}]}";
		for (String role : new String[] { "Clinician", "Midwife" }) {
			as(role);
			assertEquals(role, "{\"visitNotes\":[{\"uuid\":\"" + obs(open).getUuid() + "\"}],\"diagnoses\":[{\"uuid\":\""
			        + diagnosis(open).getUuid() + "\"}]}", get(EMRAPI_VISIT, body));
		}
	}

	@Test public void anOrderStaysAndItsEncounterFollowsTheRule() throws Exception {
		as("Clinician");
		assertEquals("{\"uuid\":\"o\"}", get(ORDER, "{\"uuid\":\"o\",\"encounter\":" + json(limited) + "}"));
		String kept = "{\"uuid\":\"o\",\"encounter\":" + json(open) + "}";
		assertEquals(kept, get(ORDER, kept));
	}

	@Test public void aFhirSearchKeepsOnlyWhatTheCallerMayView() throws Exception {
		String body = "{\"resourceType\":\"Bundle\",\"total\":2,\"entry\":[{\"resource\":{\"resourceType\":\"Observation\",\"id\":\""
		        + obs(limited).getUuid() + "\"}},{\"resource\":{\"resourceType\":\"Observation\",\"id\":\"" + obs(open).getUuid() + "\"}}]}";
		for (String role : new String[] { "Clinician", "Midwife" }) {
			as(role);
			String filtered = get(FHIR, body);
			assertFalse(role, filtered.contains(obs(limited).getUuid()));
			assertTrue(role, filtered.contains(obs(open).getUuid()));
			assertTrue("the search counted it", filtered.contains("\"total\":2"));
		}
	}

	@Test public void aCompressedBodyStaysCompressed() throws Exception {
		as("Clinician");
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream zip = new GZIPOutputStream(packed)) {
			zip.write(("{\"encounters\":[" + json(limited) + "]}").getBytes(StandardCharsets.UTF_8));
		}
		byte[] filtered = send(VISIT, packed.toByteArray());
		try (GZIPInputStream unzip = new GZIPInputStream(new ByteArrayInputStream(filtered))) {
			byte[] plain = new byte[100];
			assertEquals("{\"encounters\":[]}", new String(plain, 0, unzip.read(plain), StandardCharsets.UTF_8));
		}
	}

	/** What the FHIR server supports holds no record. */
	@Test public void theCapabilitiesOfTheFhirServerReachAVisitorAndEveryUserInAnyFormat() throws Exception {
		String xml = "<CapabilityStatement xmlns=\"http://hl7.org/fhir\"/>";
		for (String role : new String[] { null, "Clinician", "Midwife", "Physician Assistant" }) {
			if (role == null) { Context.logout(); }
			else { as(role); }
			for (String path : new String[] { "/ws/fhir2/R4/metadata", "/ws/fhir2/R3/metadata", "/ms/fhir2Servlet/metadata" }) {
				MockHttpServletRequest request = request(path);
				assertEquals(role + path, xml, answered(request, xml));
				request.addParameter("_format", "xml");
				assertEquals(role + path, xml, answered(request, xml));
			}
		}
	}

	@Test public void onlyThatPathAndThatAnswerAreLeftAlone() throws Exception {
		String xml = "<Bundle/>";
		as("Midwife");
		String record = obs(limited).getUuid();
		for (String path : new String[] { "/ws/fhir2/R4/Observation/metadata", "/ws/fhir2/R4/Observation/" + record + "/metadata",
		        "/ws/fhir2/R4/Observation/" + record + "/_history/metadata", "/ws/fhir2/R4/metadata/", "/ws/fhir2/R4/Observation" }) {
			assertEquals(path, "{\"results\":[]}", answered(request(path), xml));
			assertNotNull(path, SensitiveValueFilter.covered(request(path)));
		}
		// The container leaves these out of the path that it dispatches on, and FHIR reads the path as it was written.
		for (String written : new String[] { "/openmrs/ws/fhir2/R4/Observation/..;/metadata", "/openmrs/ws/fhir2/R4/Observation/" + record + "/..;/..;/metadata",
		        "/openmrs/ws/fhir2/R4/Observation/%2e%2e/metadata", "/openmrs/ws/fhir2/R4/x/../metadata", "/openmrs/ws/fhir2/R4;x=1/metadata",
		        "/openmrs//ws/fhir2/R4/metadata" }) {
			MockHttpServletRequest request = request("/ws/fhir2/R4/metadata");
			request.setRequestURI(written);
			assertEquals(written, "{\"results\":[]}", answered(request, xml));
			assertNotNull(written, SensitiveValueFilter.covered(request));
		}
		// The other way round: written as the capabilities, and dispatched to records.
		MockHttpServletRequest dispatched = request("/ws/fhir2/R4/Observation");
		dispatched.setRequestURI("/openmrs/ws/fhir2/R4/metadata");
		assertEquals("{\"results\":[]}", answered(dispatched, xml));
		MockHttpServletRequest page = request("/ws/fhir2/R4/metadata");
		page.addParameter("_getpages", "uuid");
		assertEquals("{\"results\":[]}", answered(page, xml));
		assertNotNull(SensitiveValueFilter.covered(page));
		assertNull(SensitiveValueFilter.covered(request("/ws/fhir2/R4/metadata")));
	}

	/** With no such type, nobody's response is read at all. */
	@Test public void withoutATypeThatNamesAViewPrivilegeTheBodyIsUntouched() throws Exception {
		EncounterType type = limited.getEncounterType();
		type.setViewPrivilege(null);
		Context.getEncounterService().saveEncounterType(type);
		Context.flushSession();
		as("Clinician");
		byte[] body = "<any/> { body".getBytes(StandardCharsets.UTF_8);
		assertArrayEquals(body, send(VISIT, body));
	}

	private static String get(String path, String body) throws Exception {
		return new String(send(path, body.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8);
	}

	private static byte[] send(String path, byte[] body) throws Exception {
		Context.clearSession();
		MockHttpServletRequest request = request(path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> res.getOutputStream().write(body));
		return response.getContentAsByteArray();
	}

	private static MockHttpServletRequest request(String path) {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs" + path);
		request.setContextPath("/openmrs");
		request.setServletPath(path);
		return request;
	}

	private static String answered(MockHttpServletRequest request, String body) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8)));
		return response.getContentAsString();
	}

	private static String json(Encounter encounter) {
		return "{\"uuid\":\"" + encounter.getUuid() + "\",\"display\":\"" + encounter.getEncounterType().getName() + "\"}";
	}

	private static Obs obs(Encounter encounter) { return encounter.getAllObs().iterator().next(); }

	private static Diagnosis diagnosis(Encounter encounter) { return encounter.getDiagnoses().iterator().next(); }

	private static Encounter encounter(EncounterType type) {
		Patient patient = Context.getPatientService().getPatient(2);
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
		obs.setValueNumeric(50.0);
		encounter.addObs(obs);
		encounter.setDiagnoses(new HashSet<>(Collections.singleton(new Diagnosis(encounter,
		        new CodedOrFreeText(null, null, type.getName()), ConditionVerificationStatus.CONFIRMED, 1, patient))));
		return Context.getEncounterService().saveEncounter(encounter);
	}

	/** The generic reads these roles hold, which the real role CSV gives or which hide nothing by themselves. */
	private void as(String roleName, String... extra) throws Exception {
		Context.authenticate("admin", "test");
		Role role = new Role(roleName, roleName);
		role.setPrivileges(new HashSet<Privilege>());
		for (String name : new String[] { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS,
		        PrivilegeConstants.GET_DIAGNOSES, PrivilegeConstants.GET_VISITS }) {
			role.addPrivilege(privilege(name));
		}
		for (String name : extra) { role.addPrivilege(privilege(name)); }
		Role stored = Context.getUserService().getRole(roleName);
		if (stored != null) { stored.setPrivileges(role.getPrivileges()); }
		role = Context.getUserService().saveRole(stored == null ? role : stored);
		String username = "view-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("View", null, "Privilege"));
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
