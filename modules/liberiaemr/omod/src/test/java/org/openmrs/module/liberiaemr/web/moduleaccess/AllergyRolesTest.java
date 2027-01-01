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
import static org.junit.Assert.assertTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergies;
import org.openmrs.Allergy;
import org.openmrs.AllergyReaction;
import org.openmrs.Encounter;
import org.openmrs.Patient;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainSubResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** Every shipped role reads, adds, corrects and removes allergies through the REST module, or is refused (LE-690, LE-697, LE-705). */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class AllergyRolesTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Set<String> RECORD = new HashSet<>(Arrays.asList("Clinician", "Physician Assistant", "Nurse", "Midwife"));
	private static final Set<String> VIEW = new HashSet<>(Arrays.asList("Pharmacist", "Facility in-charge"));
	/** The reference application's general roles hold nearly every privilege. No facility user is given one. */
	private static final String GENERAL = "(Privilege Level|Application|Organizational): .*";
	private Patient patient;
	private Patient without;
	private String entry;

	@Before public void records() {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		load();
	}

	private void load() {
		patient = Context.getPatientService().getPatient(8);
		without = Context.getPatientService().getPatient(7);
	}

	/** The list, one entry, and the allergy status of the patient. */
	@Test public void eachShippedRoleReadsTheListOrIsRefused() throws Exception {
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			String name = role.getKey();
			boolean reads = RECORD.contains(name) || VIEW.contains(name) || name.matches(GENERAL);
			entry();
			ShippedRoles.signIn(name, role.getValue());

			MockHttpServletResponse list = send("GET", patient, null, null);
			expect(name + " lists", reads, list);
			assertEquals(name, reads, list.getContentAsString().contains(entry));
			expect(name + " opens one", reads, send("GET", patient, entry, null));
			if (!role.getValue().contains(PrivilegeConstants.GET_PATIENTS)) { continue; }
			for (String plain : new String[] { null, "full", "custom:(uuid,display)" }) {
				MockHttpServletResponse without = read("patient", patient.getUuid(), plain, null);
				expect(name + " reads the patient", true, without);
				assertFalse(name, without.getContentAsString().toLowerCase().contains("allerg"));
			}
			for (String named : new String[] { "custom:(uuid,allergyStatus)", "custom:(uuid,allergyStacustom:tus)" }) {
				MockHttpServletResponse status = read("patient", patient.getUuid(), named, null);
				expect(name + " reads the status", reads, status);
				assertEquals(name, reads, status.getContentAsString().contains("\"allergyStatus\":"));
			}
		}
	}

	/** An entry that was recorded in an encounter is rendered there when it is asked for by name. */
	@Test public void theAllergiesOfAnEncounterNeedThePrivilegeOfTheList() throws Exception {
		entry();
		Encounter encounter = Context.getEncounterService().getEncounter(3);
		Allergy allergy = new Allergy(encounter.getPatient(),
		        new Allergen(AllergenType.DRUG, Context.getConceptService().getConcept(88), null), null, "QA encounter", null);
		encounter.addAllergy(allergy);
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		String uuid = encounter.getUuid();
		Context.clearSession();
		String[] named = { "custom:(uuid,allergies:(uuid,comment))", "custom:(uuid,allercustom:gies:(uuid,comment))" };
		Set<String> reader = new HashSet<>(Arrays.asList(PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_ENCOUNTERS));
		Map<String, Set<String>> without = new java.util.LinkedHashMap<>();
		without.put("QA reader", reader);
		for (String role : new String[] { "Lab Technician", "Records Officer" }) { without.put(role, ShippedRoles.all().get(role)); }
		for (Map.Entry<String, Set<String>> role : without.entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			for (String representation : named) {
				MockHttpServletResponse refused = read("encounter", uuid, representation, null);
				expect(role.getKey(), false, refused);
				assertFalse(refused.getContentAsString().contains("QA encounter"));
			}
		}
		ShippedRoles.signIn("QA reader", reader);
		for (String representation : new String[] { null, "full" }) {
			MockHttpServletResponse usual = read("encounter", uuid, representation, null);
			expect("as usual", true, usual);
			assertFalse(usual.getContentAsString().contains("QA encounter"));
		}

		reader.add(PrivilegeConstants.GET_ALLERGIES);
		ShippedRoles.signIn("QA reader", reader);
		for (String representation : named) {
			MockHttpServletResponse shown = read("encounter", uuid, representation, null);
			expect("with the privilege", true, shown);
			assertTrue(shown.getContentAsString().contains("QA encounter"));
		}
	}

	/** REST signs a caller in from the header of the request, after the filter has started. */
	@Test public void aCallerWhoSignsInWithTheRequestIsAskedAfterwards() throws Exception {
		entry();
		String named = "custom:(uuid,allergyStatus)";
		Set<String> reader = new HashSet<>(Arrays.asList(PrivilegeConstants.GET_PATIENTS));
		String username = ShippedRoles.signIn("QA reader", reader);
		Context.logout();
		MockHttpServletResponse refused = read("patient", patient.getUuid(), named, username);
		expect("without the privilege", false, refused);
		assertFalse(refused.getContentAsString().contains("\"allergyStatus\":"));

		reader.add(PrivilegeConstants.GET_ALLERGIES);
		username = ShippedRoles.signIn("QA reader", reader);
		Context.logout();
		MockHttpServletResponse shown = read("patient", patient.getUuid(), named, username);
		expect("with the privilege", true, shown);
		assertTrue(shown.getContentAsString().contains("\"allergyStatus\":"));
	}

	@Test public void eachShippedRoleRecordsViewsOrIsRefused() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		assertTrue(roles.keySet().containsAll(RECORD) && roles.keySet().containsAll(VIEW));
		for (Map.Entry<String, Set<String>> role : roles.entrySet()) {
			String name = role.getKey();
			boolean records = RECORD.contains(name) || name.matches(GENERAL);
			entry();
			ShippedRoles.signIn(name, role.getValue());

			assertEquals(name + " views", records || VIEW.contains(name), sees());
			MockHttpServletResponse added = send("POST", patient, null, body(5089, "QA added", 5497));
			expect(name + " adds", records, added);
			if (records) {
				JsonNode saved = MAPPER.readTree(added.getContentAsString());
				assertEquals(name, "QA added", saved.get("comment").asText());
				assertEquals(name, 1, saved.get("reactions").size());
			}
			expect(name + " corrects", records, send("POST", patient, entry, body(792, "QA corrected", 5497)));
			expect(name + " records no known allergies", records, send("PUT", without, null, "{}"));
			assertTrue(name + " never purges", send("DELETE", patient, entry, "purge").getStatus() >= 400);
			expect(name + " removes", records, send("DELETE", patient, entry, null));

			Context.authenticate("admin", "test");
			Context.flushSession();
			Context.clearSession();
			assertEquals(name, records ? Allergies.NO_KNOWN_ALLERGIES : Allergies.UNKNOWN,
			    Context.getPatientService().getAllergies(without).getAllergyStatus());
			assertEquals(name, 1, Context.getPatientService().getAllergies(patient).size());
			Allergy kept = Context.getPatientService().getAllergyByUuid(entry);
			assertNotNull(name + ": the row stays", kept);
			assertEquals(name, records, kept.getVoided());
			assertEquals(name, records ? "QA corrected" : "QA entry", kept.getComments());
			if (records) {
				assertNotNull(kept.getVoidedBy());
				assertNotNull(kept.getDateVoided());
				assertFalse(kept.getVoidReason().isEmpty());
			}
		}
	}

	/** The whole list asks for what one entry asks for, for a user outside the matrix too. */
	@Test public void theWholeListNeedsThePrivilegeThatOneEntryNeeds() throws Exception {
		Set<String> reader = new HashSet<>(Arrays.asList(PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_ALLERGIES));
		for (String role : new String[] { "Nurse", "Pharmacist", "Clinician", "Records Officer" }) {
			ShippedRoles.signIn(role, reader);
			assertFalse(role, savesTheList());
			for (String privilege : new String[] { PrivilegeConstants.ADD_ALLERGIES, PrivilegeConstants.EDIT_ALLERGIES }) {
				Set<String> writer = new HashSet<>(reader);
				writer.add(privilege);
				ShippedRoles.signIn(role, writer);
				assertTrue(role + " " + privilege, savesTheList());
			}
		}
	}

	private boolean savesTheList() {
		Allergies none = new Allergies();
		none.confirmNoKnownAllergies();
		try { Context.getPatientService().setAllergies(without, none); return true; }
		catch (APIAuthenticationException refused) { return false; }
	}

	private static MockHttpServletResponse read(String resource, String uuid, String representation, String signsIn) throws Exception {
		String path = "/rest/v1/" + resource + "/" + uuid;
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(path);
		if (representation != null) { request.addParameter("v", representation); }
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			if (signsIn != null) { Context.authenticate(signsIn, ShippedRoles.PASSWORD); }
			try { rendered = rest.retrieve(resource, uuid, request, response); }
			catch (Exception e) {
				try { rendered = rest.handleException(e, request, response); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
		return response;
	}

	private boolean sees() {
		try { return Context.getPatientService().getAllergyByUuid(entry) != null; }
		catch (APIAuthenticationException refused) { return false; }
	}

	/** One entry for the patient, and a patient about whom nothing is recorded. */
	private void entry() {
		Context.authenticate("admin", "test");
		load();
		Context.getPatientService().setAllergies(patient, new Allergies());
		Context.getPatientService().setAllergies(without, new Allergies());
		Allergy allergy = new Allergy(patient, new Allergen(AllergenType.DRUG, Context.getConceptService().getConcept(792), null),
		        null, "QA entry", null);
		allergy.addReaction(new AllergyReaction(allergy, Context.getConceptService().getConcept(5089), null));
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		entry = allergy.getUuid();
		// As in a new request.
		Context.clearSession();
		load();
	}

	private static String body(int allergen, String comment, int reaction) {
		return "{\"allergen\":{\"allergenType\":\"DRUG\",\"codedAllergen\":{\"uuid\":\"" + concept(allergen) + "\"}},\"comment\":\""
		        + comment + "\",\"reactions\":[{\"reaction\":{\"uuid\":\"" + concept(reaction) + "\"}}]}";
	}

	private static String concept(int id) { return Context.getConceptService().getConcept(id).getUuid(); }

	private static void expect(String what, boolean allowed, MockHttpServletResponse response) throws Exception {
		if (allowed) { assertTrue(what + ": " + response.getStatus() + " " + response.getContentAsString(), response.getStatus() < 300); }
		else { assertEquals(what + ": " + response.getContentAsString(), 403, response.getStatus()); }
	}

	/** To the controller of webservices.rest, through the response filter. */
	private static MockHttpServletResponse send(String method, Patient of, String uuid, String body) throws Exception {
		String path = "/rest/v1/patient/" + of.getUuid() + "/allergy" + (uuid == null ? "" : "/" + uuid);
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs/ws" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainSubResourceController rest = Context.getRegisteredComponents(MainSubResourceController.class).get(0);
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try {
				if ("GET".equals(method)) {
					rendered = uuid == null ? rest.get("patient", of.getUuid(), "allergy", request, response)
					        : rest.retrieve("patient", of.getUuid(), "allergy", uuid, request, response);
				}
				else if ("PUT".equals(method)) { rendered = rest.put("patient", of.getUuid(), "allergy", SimpleObject.parseJson(body), request, response); }
				else if ("purge".equals(body)) { rendered = rest.purge("patient", of.getUuid(), "allergy", uuid, request, response); }
				else if ("DELETE".equals(method)) { rendered = rest.delete("patient", of.getUuid(), "allergy", uuid, "web service call", request, response); }
				else if (uuid == null) { rendered = rest.create("patient", of.getUuid(), "allergy", SimpleObject.parseJson(body), request, response); }
				else { rendered = rest.update("patient", of.getUuid(), "allergy", uuid, SimpleObject.parseJson(body), request, response); }
				Context.flushSession();
			}
			catch (Exception e) {
				// The test's transaction goes on. On a server the refused request ends here, and nothing it read is saved.
				Context.clearSession();
				try { rendered = rest.handleException(e, request, response); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			if (rendered != null) { res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8)); }
		});
		return response;
	}
}
