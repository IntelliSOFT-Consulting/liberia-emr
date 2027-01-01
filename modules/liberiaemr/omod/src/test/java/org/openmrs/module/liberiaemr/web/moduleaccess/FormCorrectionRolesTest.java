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
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.EncounterRole;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Provider;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** Saving a form, opening it again and saving a correction, for every shipped role that may write one (LE-708). */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class FormCorrectionRolesTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	/** {@code encounterRepresentation} of the pinned @openmrs/esm-form-engine-lib, letter for letter. */
	private static final String ENGINE = "custom:(uuid,encounterDatetime,encounterType:(uuid,name,description),location:(uuid,name),"
	        + "patient:(uuid,display),encounterProviders:(uuid,provider:(uuid,name),encounterRole:(uuid,name)),"
	        + "orders:(uuid,display,concept:(uuid,display),voided),"
	        + "diagnoses:(uuid,certainty,condition,formFieldPath,formFieldNamespace,display,rank,voided,diagnosis:(coded:(uuid,display))),"
	        + "obs:(uuid,obsDatetime,comment,voided,groupMembers,formFieldNamespace,formFieldPath,concept:(uuid,name:(uuid,name)),value:(uuid,name:(uuid,name),"
	        + "names:(uuid,conceptNameType,name))))";
	private static final String PRIVATE_ROLE = "Private Consultation Provider";
	private static final String FIRST = "First Recorder";
	/** One form of each module that has forms: the module, the form and its encounter type. Triage has no module. */
	private static final Object[][] FORMS = { { null, "triage", "triage" }, { ModuleAccess.TB_SCREENING, "tb-screening", "tb-screening" },
	        { ModuleAccess.GENERAL_CONSULTATION, "ncd-visit", "ncd-visit" }, { ModuleAccess.ANC, "anc-initial", "anc-initial" },
	        { ModuleAccess.PNC, "pnc-visit", "mch-pnc" }, { ModuleAccess.LABOR_AND_DELIVERY, "partograph", "labor-delivery" },
	        { ModuleAccess.IMMUNIZATION, "aefi", "consultation" }, { ModuleAccess.FAMILY_PLANNING, "cancer-screening", "cancer-screening" },
	        { ModuleAccess.PRIVATE_CONSULTATION, "private-consultation", "private-consultation" } };
	private final Map<String, String> types = new LinkedHashMap<>();
	private Patient patient;
	private Visit visit;
	private EncounterRole clinician;
	private String first;
	private String current;
	private String order;

	@Before public void forms() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		patient = Context.getPatientService().getPatient(8);
		clinician = Context.getEncounterService().saveEncounterRole(named(new EncounterRole(), "Clinician"));
		for (Object[] row : FORMS) {
			EncounterType type = new EncounterType("QA " + row[2], "QA");
			type.setUuid(ContentUuids.get("var.encountertype." + row[2] + ".uuid"));
			if (row[0] == ModuleAccess.PRIVATE_CONSULTATION) {
				Privilege manage = Context.getUserService().savePrivilege(new Privilege("Manage Private Consultation", "QA"));
				type.setViewPrivilege(manage);
				type.setEditPrivilege(manage);
			}
			type = Context.getEncounterService().saveEncounterType(type);
			Form form = new Form();
			form.setName("QA " + row[1]);
			form.setVersion("1.0");
			form.setPublished(true);
			form.setEncounterType(type);
			form.setUuid(ContentUuids.get("var.form." + row[1] + ".uuid"));
			Context.getFormService().saveForm(form);
			types.put((String) row[1], type.getUuid());
		}
		Person person = new Person();
		person.addName(new PersonName("First", null, "Recorder"));
		person.setGender("F");
		first = provider(Context.getPersonService().savePerson(person));
		visit = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 3600000));
		visit.setLocation(Context.getLocationService().getLocation(1));
		visit = Context.getVisitService().saveVisit(visit);
		Context.flushSession();
	}

	private static EncounterRole named(EncounterRole role, String name) {
		role.setName(name);
		role.setDescription(name);
		return role;
	}

	private static String provider(Person person) {
		Provider provider = new Provider();
		provider.setPerson(person);
		provider.setIdentifier("qa-" + System.nanoTime());
		return Context.getProviderService().saveProvider(provider).getUuid();
	}

	/** Every role that the form engine serves, which needs Get Encounter Roles, and that may write at least one form. */
	@Test public void everyRoleCorrectsTheFormsThatItMayWrite() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		Set<String> corrected = new TreeSet<>();
		List<String> failed = new ArrayList<>();
		for (String role : roles.keySet()) {
			if (!roles.get(role).contains(PrivilegeConstants.GET_ENCOUNTER_ROLES)) { continue; }
			signIn(role, roles);
			for (Object[] form : mayWrite(roles.get(role))) {
				try { corrects(role, (String) form[1]); corrected.add(role); }
				catch (AssertionError wrong) { failed.add(wrong.getMessage()); }
			}
		}
		assertEquals("[]", failed.toString().replace("[", "[\n").replace("[\n]", "[]"));
		assertTrue(corrected.toString(), corrected.containsAll(Arrays.asList("Nurse", "Midwife", "Physician Assistant", "Facility in-charge",
		    "Clinician", "Privilege Level: Full", "Privilege Level: High", "Organizational: Doctor", "Organizational: Nurse")));
	}

	@Test public void aProviderWithTheAdditionalRoleCorrectsAPrivateConsultation() throws Exception {
		Map<String, Set<String>> roles = ShippedRoles.all();
		for (String job : new String[] { "Nurse", "Midwife", "Physician Assistant", "Clinician" }) {
			both(job, roles);
			corrects(job, "private-consultation");
		}
	}

	/** The timeline, the visit summary and the lists of encounters show who recorded, and some of them stop without it. */
	@Test public void aVisitAndAnEncounterListTellWhoRecorded() throws Exception {
		String saved = recorded("triage", false);
		Map<String, Set<String>> roles = ShippedRoles.all();
		for (String role : new String[] { "Nurse", "Midwife", "Clinician" }) {
			signIn(role, roles);
			String providers = "encounterProviders:(uuid,display,encounterRole:(uuid,display),provider:(uuid,person:(uuid,display)))";
			for (JsonNode encounter : new JsonNode[] {
			        json(send("GET", "visit", visit.getUuid(), "custom:(uuid,encounters:(uuid," + providers + "))", null)).path("encounters").path(0),
			        json(send("GET", "encounter", null, "custom:(uuid," + providers + ")", null)).path("results").path(0) }) {
				assertEquals(role, saved, encounter.path("uuid").asText());
				assertEquals(role + encounter, FIRST, encounter.path("encounterProviders").path(0).path("provider").path("person").path("display").asText());
			}
		}
	}

	/** The medicines and the orders of the chart show who ordered, and need it to change an order. */
	@Test public void anOrderTellsWhoOrdered() throws Exception {
		recorded("triage", true);
		Map<String, Set<String>> roles = ShippedRoles.all();
		for (String role : new String[] { "Nurse", "Midwife", "Physician Assistant", "Facility in-charge", "Clinician", "Pharmacist" }) {
			signIn(role, roles);
			String representation = "custom:(uuid,orderer:(uuid,display,person:(display)))";
			JsonNode list = json(send("GET", "order", null, representation, null));
			for (JsonNode shown : new JsonNode[] { json(send("GET", "order", order, representation, null)), list.path("results").path(0) }) {
				assertEquals(role + shown, order, shown.path("uuid").asText());
				assertEquals(role + shown, FIRST, shown.path("orderer").path("person").path("display").asText());
			}
			closed(role, roles.get(role));
		}
	}

	/** Who recorded a form is told with the form. The list of providers, and one that is asked for by name or person, is not. */
	@Test public void theListOfProvidersStaysClosed() throws Exception {
		String saved = recorded("triage", false);
		Map<String, Set<String>> roles = ShippedRoles.all();
		int refused = 0;
		for (String role : roles.keySet()) {
			signIn(role, roles);
			send("GET", "encounter", saved, ENGINE, null);
			send("GET", "visit", visit.getUuid(), "full", null);
			if (closed(role, roles.get(role))) { refused++; }
		}
		assertTrue(String.valueOf(refused), refused >= 9);
	}

	/** A role that does not open forms is not told more than before. */
	@Test public void aRoleThatOpensNoFormsIsToldNothingNew() throws Exception {
		String saved = recorded("triage", false);
		for (String role : new String[] { "Registrar", "Finance", "Systems Administrator", "Records Officer" }) {
			signIn(role, ShippedRoles.all());
			if (!ModulePrivileges.matrixRole()) { continue; }
			for (String[] asked : new String[][] { { "encounter", saved }, { "visit", visit.getUuid() } }) {
				send("GET", asked[0], asked[1], "full", null);
				assertFalse(role, seenWhileRendering);
			}
		}
	}

	/** The privilege to change an answer lasts for the save of its own form. */
	@Test public void anAnswerIsNotChangedOnItsOwnNorTakenFromAnotherForm() throws Exception {
		String one = recorded("triage", false);
		String two = recorded("triage", false);
		for (String role : new String[] { "Nurse", "Midwife", "Clinician", "Lab Technician" }) {
			signIn(role, ShippedRoles.all());
			String answer = json(send("GET", "encounter", two, ENGINE, null)).path("obs").path(0).path("uuid").asText();
			assertFalse(role, answer.isEmpty());
			JsonNode changed = MAPPER.createObjectNode().put("uuid", answer).put("value", 99);
			assertTrue(role, send("POST", "obs", answer, null, MAPPER.createObjectNode().put("value", 99)).getStatus() >= 400);
			assertTrue(role, send("POST", "encounter", one, ENGINE,
			    MAPPER.createObjectNode().set("obs", MAPPER.createArrayNode().add(changed))).getStatus() >= 400);
			assertEquals(role, "50", stored(one, "answers"));
			assertEquals(role, "50", stored(two, "answers"));
			assertFalse(role, Context.hasPrivilege(PrivilegeConstants.EDIT_OBS));
		}
	}

	private boolean closed(String role, Set<String> privileges) throws Exception {
		if (privileges.contains(PrivilegeConstants.GET_PROVIDERS)) { return false; }
		assertFalse(role, Context.hasPrivilege(PrivilegeConstants.GET_PROVIDERS));
		for (String query : new String[] { null, "First" }) {
			MockHttpServletResponse list = send("GET", "provider", null, null, null, query);
			assertEquals(role, 403, list.getStatus());
			assertFalse(role, list.getContentAsString().contains(first));
		}
		try {
			Context.getProviderService().getAllProviders();
			org.junit.Assert.fail(role);
		}
		catch (APIException expected) { }
		return true;
	}

	/** Saves a form, corrects it, and then corrects one that somebody else recorded. */
	private void corrects(String role, String form) throws Exception {
		String label = role + ", " + form + ": ";
		MockHttpServletResponse created = send("POST", "encounter", null, ENGINE, firstSave(form));
		assertEquals(label + "first save " + created.getContentAsString(), 201, created.getStatus());
		String own = json(created).path("uuid").asText();
		correct(label + "own, ", own, 52);
		assertEquals(label, current, recorders(own));
		String other = recorded(form, false);
		correct(label + "of somebody else, ", other, 53);
		assertEquals(label, first + "," + current, recorders(other));
	}

	private void correct(String label, String uuid, int value) throws Exception {
		MockHttpServletResponse opened = send("GET", "encounter", uuid, ENGINE, null);
		assertEquals(label + opened.getContentAsString(), 200, opened.getStatus());
		ObjectNode encounter = (ObjectNode) json(opened);
		// prepareEncounter of the engine.
		ArrayNode providers = (ArrayNode) encounter.get("encounterProviders");
		boolean present = false;
		for (JsonNode provider : providers) {
			assertTrue(label + "who recorded it: " + providers, provider.path("provider").hasNonNull("uuid") && provider.path("encounterRole").hasNonNull("uuid"));
			assertTrue(label + providers, provider.path("provider").hasNonNull("name"));
			present |= current.equals(provider.path("provider").path("uuid").asText());
		}
		if (!present) { providers.add(MAPPER.createObjectNode().put("provider", current).put("encounterRole", clinician.getUuid())); }
		String answer = encounter.path("obs").path(0).path("uuid").asText();
		encounter.put("location", encounter.path("location").path("uuid").asText());
		encounter.set("form", MAPPER.createObjectNode().put("uuid", stored(uuid, "form")));
		encounter.put("visit", visit.getUuid());
		encounter.set("obs", MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("uuid", answer).put("value", value))
		        .add(MAPPER.createObjectNode().put("concept", Context.getConceptService().getConcept(5497).getUuid()).put("value", value + 100)));
		encounter.set("orders", MAPPER.createArrayNode());
		encounter.set("diagnoses", MAPPER.createArrayNode());
		MockHttpServletResponse saved = send("POST", "encounter", uuid, ENGINE, encounter);
		assertEquals(label + saved.getContentAsString(), 200, saved.getStatus());
		assertEquals(label, value + "," + (value + 100), stored(uuid, "answers"));
	}

	private ObjectNode firstSave(String form) {
		ObjectNode encounter = MAPPER.createObjectNode().put("patient", patient.getUuid()).put("encounterType", types.get(form))
		        .put("location", Context.getLocationService().getLocation(1).getUuid()).put("visit", visit.getUuid());
		encounter.set("form", MAPPER.createObjectNode().put("uuid", ContentUuids.get("var.form." + form + ".uuid")));
		encounter.set("encounterProviders", MAPPER.createArrayNode().add(MAPPER.createObjectNode().put("provider", current).put("encounterRole", clinician.getUuid())));
		encounter.set("obs", MAPPER.createArrayNode().add(MAPPER.createObjectNode()
		        .put("concept", Context.getConceptService().getConcept(5089).getUuid()).put("value", 50)));
		encounter.set("orders", MAPPER.createArrayNode());
		encounter.set("diagnoses", MAPPER.createArrayNode());
		return encounter;
	}

	/** A form that somebody else saved, with an order or without. The user of the test stays signed in. */
	private String recorded(String form, boolean ordered) throws Exception {
		String user = Context.getAuthenticatedUser().getUsername();
		Context.authenticate("admin", "test");
		Encounter encounter = new Encounter();
		encounter.setPatient(Context.getPatientService().getPatient(8));
		encounter.setEncounterType(Context.getEncounterService().getEncounterTypeByUuid(types.get(form)));
		encounter.setForm(Context.getFormService().getFormByUuid(ContentUuids.get("var.form." + form + ".uuid")));
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		encounter.setVisit(Context.getVisitService().getVisitByUuid(visit.getUuid()));
		encounter.addProvider(Context.getEncounterService().getEncounterRoleByUuid(clinician.getUuid()), Context.getProviderService().getProviderByUuid(first));
		Obs answer = new Obs(encounter.getPatient(), Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
		answer.setValueNumeric(50.0);
		encounter.addObs(answer);
		encounter = Context.getEncounterService().saveEncounter(encounter);
		if (order == null && ordered) {
			DrugOrder drug = new DrugOrder();
			drug.setPatient(encounter.getPatient());
			drug.setConcept(Context.getConceptService().getConcept(792));
			drug.setOrderType(Context.getOrderService().getOrderType(1));
			drug.setCareSetting(Context.getOrderService().getCareSetting(1));
			drug.setOrderer(Context.getProviderService().getProviderByUuid(first));
			drug.setEncounter(encounter);
			drug.setDateActivated(encounter.getEncounterDatetime());
			drug.setDose(1.0);
			drug.setDoseUnits(Context.getConceptService().getConcept(50));
			drug.setQuantity(1.0);
			drug.setQuantityUnits(Context.getConceptService().getConcept(51));
			drug.setNumRefills(0);
			drug.setFrequency(Context.getOrderService().getOrderFrequency(1));
			drug.setRoute(Context.getConceptService().getConcept(22));
			order = Context.getOrderService().saveOrder(drug, null).getUuid();
		}
		Context.flushSession();
		Context.clearSession();
		if (user != null && user.startsWith("shipped-")) { Context.authenticate(user, ShippedRoles.PASSWORD); }
		return encounter.getUuid();
	}

	private static List<Object[]> mayWrite(Set<String> privileges) {
		List<Object[]> forms = new ArrayList<>();
		for (Object[] form : FORMS) {
			boolean write = ModulePrivileges.matrixRole() && form[0] != null ? ((ModuleAccess) form[0]).allows(privileges, Access.WRITE)
			        : privileges.contains(PrivilegeConstants.ADD_ENCOUNTERS) && privileges.contains(PrivilegeConstants.EDIT_ENCOUNTERS);
			if (write && form[0] != ModuleAccess.PRIVATE_CONSULTATION) { forms.add(form); }
		}
		return forms;
	}

	private void signIn(String role, Map<String, Set<String>> roles) throws Exception { account(ShippedRoles.signIn(role, roles.get(role)), null); }

	private void both(String job, Map<String, Set<String>> roles) throws Exception {
		ShippedRoles.signIn(PRIVATE_ROLE, roles.get(PRIVATE_ROLE));
		account(ShippedRoles.signIn(job, roles.get(job)), PRIVATE_ROLE);
	}

	/** Each account of a health worker has a provider, which the session names to the form engine. */
	private void account(String username, String additional) {
		Context.authenticate("admin", "test");
		User user = Context.getUserService().getUserByUsername(username);
		if (additional != null) {
			user.addRole(Context.getUserService().getRole(additional));
			Context.getUserService().saveUser(user);
		}
		current = provider(user.getPerson());
		Context.flushSession();
		Context.clearSession();
		Context.authenticate(username, ShippedRoles.PASSWORD);
	}

	/** The providers that are not voided, in the order in which they were recorded. */
	private static String recorders(String encounter) {
		Context.flushSession();
		List<?> uuids = session().createNativeQuery("select p.uuid from encounter_provider ep join provider p on p.provider_id = ep.provider_id "
		        + "join encounter e on e.encounter_id = ep.encounter_id where e.uuid = :uuid and ep.voided = false order by ep.encounter_provider_id")
		        .setParameter("uuid", encounter).list();
		return String.join(",", uuids.toArray(new String[0]));
	}

	private static String stored(String encounter, String what) {
		Context.flushSession();
		return "form".equals(what)
		        ? (String) session().createNativeQuery("select f.uuid from encounter e join form f on f.form_id = e.form_id where e.uuid = :uuid")
		                .setParameter("uuid", encounter).uniqueResult()
		        : String.valueOf(session().createNativeQuery("select group_concat(cast(o.value_numeric as int) order by o.value_numeric) from obs o "
		                + "join encounter e on e.encounter_id = o.encounter_id where e.uuid = :uuid and o.voided = false").setParameter("uuid", encounter).uniqueResult());
	}

	private static org.hibernate.Session session() {
		return Context.getRegisteredComponents(org.hibernate.SessionFactory.class).get(0).getCurrentSession();
	}

	private static JsonNode json(MockHttpServletResponse response) throws Exception { return MAPPER.readTree(response.getContentAsString()); }

	/** Whether the last answer was rendered by somebody who reads providers. */
	private boolean seenWhileRendering;

	private MockHttpServletResponse send(String method, String resource, String uuid, String representation, JsonNode body) throws Exception {
		return send(method, resource, uuid, representation, body, null);
	}

	/** One request, in a session of its own, through the filter. Without a uuid the list of this patient, or a new record. */
	private MockHttpServletResponse send(String method, String resource, String uuid, String representation, JsonNode body, String query) throws Exception {
		Context.flushSession();
		Context.clearSession();
		String path = "/rest/v1/" + resource + (uuid == null ? "" : "/" + uuid);
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs/ws" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(path);
		if (representation != null) { request.addParameter("v", representation); }
		if (query != null) { request.addParameter("q", query); }
		if (uuid == null && body == null && !"provider".equals(resource)) { request.addParameter("patient", patient.getUuid()); }
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		// On a server a read does not write out a half changed answer. Here it would, because the test is one transaction.
		session().setHibernateFlushMode(org.hibernate.FlushMode.MANUAL);
		try { ask(rest, resource, uuid, body, request, response); }
		finally { session().setHibernateFlushMode(org.hibernate.FlushMode.AUTO); }
		// What a refused request had changed is not kept.
		if (response.getStatus() < 400) { Context.flushSession(); }
		Context.clearSession();
		return response;
	}

	private void ask(MainResourceController rest, String resource, String uuid, JsonNode body, MockHttpServletRequest request,
	        MockHttpServletResponse response) throws Exception {
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try {
				if (body != null) {
					SimpleObject post = SimpleObject.parseJson(body.toString());
					rendered = uuid == null ? rest.create(resource, post, request, (javax.servlet.http.HttpServletResponse) res)
					        : rest.update(resource, uuid, post, request, (javax.servlet.http.HttpServletResponse) res);
				}
				else { rendered = uuid == null ? rest.get(resource, request, response) : rest.retrieve(resource, uuid, request, response); }
			}
			catch (Exception e) {
				try { rendered = rest.handleException(e, request, (javax.servlet.http.HttpServletResponse) res); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			seenWhileRendering = Context.hasPrivilege(PrivilegeConstants.GET_PROVIDERS);
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
	}
}
