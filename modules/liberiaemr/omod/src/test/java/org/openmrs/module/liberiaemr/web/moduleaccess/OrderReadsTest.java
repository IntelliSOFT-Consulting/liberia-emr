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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.OrderGroup;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.TestOrder;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * Orders as the REST module renders them for each role, through the response filter (LE-668). Three orders are of a
 * module: a test, a medicine, and a test ordered in a postnatal visit. The plain one belongs to none.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class OrderReadsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String REST = "/ws/rest/v1/";
	private static final String TEST_TYPE = "52a447d3-a64a-11e3-9aeb-50e549534c5e";
	private static final String DRUG_TYPE = "131168f4-15f5-102d-96e4-000c29c2a5d7";
	/** What the medicines page of the chart asks of the encounter. */
	private static final String WITH_ENCOUNTER = "custom:(uuid,encounter:(uuid,display,encounterType:(uuid),visit:(uuid)))";
	private static final String[] MODULES = { "Manage Laboratory", "Manage Pharmacy", "Manage ANC", "Manage General Consultation" };
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private final Map<String, String> orders = new LinkedHashMap<>();
	private Patient patient;
	private Visit visit;
	private Encounter ward;
	private Encounter postnatal;
	private Encounter results;
	private OrderGroup group;
	private Obs result;

	@Before public void records() {
		ModuleAccessInstaller.install();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		// As OpenMRS seeds it.
		for (String name : new String[] { PrivilegeConstants.GET_LOCATIONS, PrivilegeConstants.GET_GLOBAL_PROPERTIES,
		        PrivilegeConstants.GET_ENCOUNTER_TYPES, PrivilegeConstants.GET_VISIT_TYPES, PrivilegeConstants.GET_CONCEPTS,
		        PrivilegeConstants.GET_PERSONS, PrivilegeConstants.GET_IDENTIFIER_TYPES, PrivilegeConstants.GET_ORDER_TYPES }) {
			authenticated.addPrivilege(privilege(name));
		}
		Context.getUserService().saveRole(authenticated);
		patient = Context.getPatientService().getPatient(8);
		visit = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		visit.setLocation(Context.getLocationService().getLocation(1));
		visit = Context.getVisitService().saveVisit(visit);
		ward = encounter("ward", null);
		postnatal = encounter("postnatal", ContentUuids.get("var.encountertype.mch-pnc.uuid"));
		group = new OrderGroup();
		group.setPatient(patient);
		group.setEncounter(ward);
		group.setOrders(new ArrayList<Order>());
		sessionFactory().getCurrentSession().save(group);
		Order test = save("test", new TestOrder(), 2, 5497, ward);
		save("postnatal test", new TestOrder(), 2, 5089, postnatal);
		save("plain", new Order(), 17, 5089, ward);
		DrugOrder drug = new DrugOrder();
		drug.setDose(1.0);
		drug.setDoseUnits(Context.getConceptService().getConcept(50));
		drug.setQuantity(1.0);
		drug.setQuantityUnits(Context.getConceptService().getConcept(51));
		drug.setNumRefills(0);
		drug.setFrequency(Context.getOrderService().getOrderFrequency(1));
		drug.setRoute(Context.getConceptService().getConcept(22));
		save("drug", drug, 1, 88, ward);
		result = new Obs(patient, Context.getConceptService().getConcept(5497), new Date(), ward.getLocation());
		result.setValueNumeric(90.0);
		result.setOrder(test);
		result = Context.getObsService().saveObs(result, null);
		Obs unordered = new Obs(patient, result.getConcept(), new Date(), ward.getLocation());
		unordered.setValueNumeric(91.0);
		results = encounter("results", ContentUuids.get("var.encountertypes.lab-results.uuid"));
		unordered.setEncounter(results);
		Context.getObsService().saveObs(unordered, null);
		Context.flushSession();
	}

	@Test public void thePhysicianAssistantReadsTheOrdersOfItsModules() throws Exception {
		physicianAssistant();
		for (String representation : new String[] { "custom:(uuid)", "default", "full", WITH_ENCOUNTER }) {
			assertEquals("[drug, postnatal test, test]", listed(orders(representation)));
			assertEquals("[postnatal test, test]", listed(orders(representation, "orderTypes", TEST_TYPE)));
			assertEquals("[drug]", listed(orders(representation, "orderTypes", DRUG_TYPE)));
		}
		JsonNode counted = MAPPER.readTree(orders("custom:(uuid)", "totalCount", "true"));
		assertEquals(3, counted.get("totalCount").asInt());
		assertEquals(3, counted.get("results").size());
		for (String name : new String[] { "test", "drug", "postnatal test" }) {
			assertEquals(name, "[" + name + "]", listed(get("order", orders.get(name), "custom:(uuid)").getContentAsString()));
		}
		// The form matches each result to its test. Without the order it would read as a test with no result.
		TreeSet<String> tests = new TreeSet<>();
		for (JsonNode row : MAPPER.readTree(results()).get("results")) {
			assertTrue("null when there is none, never missing", row.has("order"));
			tests.add(row.get("order").path("uuid").asText("none"));
		}
		assertEquals(new TreeSet<>(Arrays.asList(orders.get("test"), "none")), tests);
		assertNothingKept();
	}

	@Test public void anOrderOfNoModuleStaysClosedToThePhysicianAssistant() throws Exception {
		physicianAssistant();
		assertTrue(get("order", orders.get("plain"), "custom:(uuid)").getStatus() >= 400);
		assertEquals("[]", listed(orders("custom:(uuid)", "orderTypes", "dd3fb1d0-ae06-11e3-a5e2-0800200c9a77")));
		// The group of the test holds the plain order as well.
		String group = orders("custom:(uuid,orderGroup:(uuid,encounter:(uuid,orders:(uuid)),orders:(uuid,encounter:(uuid,orders:(uuid)))))");
		assertTrue(group, group.contains("orderGroup"));
		assertEquals("[drug, postnatal test, test]", listed(group));
		String nested = "custom:(uuid,orders:(uuid),visit:(uuid,encounters:(uuid,orders:(uuid),obs:(uuid,order:(uuid)))))";
		assertEquals("[]", listed(get("encounter", ward.getUuid(), nested).getContentAsString()));
		for (String encounters : new String[] { "encounters", "nonVoidedEncounters" }) {
			assertEquals("[]", listed(get("visit", visit.getUuid(), "custom:(uuid," + encounters + ":(uuid,orders:(uuid)))").getContentAsString()));
			String throughOrders = orders("custom:(uuid,encounter:(uuid,visit:(uuid," + encounters + ":(uuid,encounterType:(uuid),orders:(uuid)))))");
			assertEquals("[drug, postnatal test, test]", listed(throughOrders));
		}
	}

	/** The chart needs the visit of an order, and fails without it. It is given no more of an encounter it may not read. */
	@Test public void anOrderNamesOnlyTheVisitOfAnEncounterThatIsNotReadable() throws Exception {
		physicianAssistant();
		String all = "encounter:(uuid,display,encounterDatetime,encounterType:(uuid,display),obs:(uuid,value),visit:(uuid,encounters:(uuid,display)))";
		for (JsonNode order : MAPPER.readTree(orders("custom:(uuid," + all + ")")).get("results")) {
			JsonNode encounter = order.get("encounter");
			assertEquals(order.toString(), "[uuid, visit]", new TreeSet<>(names(encounter)).toString());
			assertEquals(visit.getUuid(), encounter.path("visit").path("uuid").asText());
			String listed = encounter.path("visit").path("encounters").toString();
			assertTrue("the laboratory result", listed.contains(results.getUuid()));
			assertFalse(listed.contains(ward.getUuid()) || listed.contains(postnatal.getUuid()));
		}
		Context.authenticate("admin", "test");
		assertTrue(orders("custom:(uuid," + all + ")").contains("encounterType"));
	}

	@Test public void theOtherRolesReadWhatTheyReadBefore() throws Exception {
		Context.authenticate("admin", "test");
		assertEquals("[drug, plain, postnatal test, test]", listed(orders("custom:(uuid)")));
		as("Nurse", "Manage Pharmacy", "Manage PNC", PrivilegeConstants.GET_ORDERS, PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS);
		assertEquals("[drug, plain]", listed(orders("custom:(uuid)")));
		as("Lab Technician", "Manage Laboratory", PrivilegeConstants.GET_ORDERS, PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS);
		assertEquals("[plain, postnatal test, test]", listed(orders("custom:(uuid)")));
		assertTrue(orders(WITH_ENCOUNTER).contains("encounterType"));
		as("Clinician", PrivilegeConstants.GET_ORDERS, PrivilegeConstants.GET_ENCOUNTERS);
		assertEquals("[drug, plain, postnatal test, test]", listed(orders("custom:(uuid)")));
	}

	/**
	 * webservices.rest 3.5.0 leaves these out while it renders, and 3.0.0 did not ask. Neither is given a privilege here.
	 */
	@Test public void aRoleWithoutTheNewPrivilegeIsGivenNothing() throws Exception {
		for (String role : new String[] { "Facility in-charge", "Systems Administrator" }) {
			as(role, MODULES);
			for (String path : new String[] { "order", "order/" + orders.get("test"), "obs" }) { assertFalse(path, renders("GET", path, true)); }
		}
		as("Physician Assistant", ModulePrivileges.READ_MODULE_ORDERS, "Manage ANC", PrivilegeConstants.GET_OBS);
		assertFalse("no module with orders", renders("GET", "obs", true));
		as("Clinician", ModulePrivileges.READ_MODULE_ORDERS, PrivilegeConstants.GET_OBS);
		assertFalse("outside the matrix", renders("GET", "obs", true));
	}

	/** Not for a work list over all patients, a change, a subresource, or another resource. */
	@Test public void onlyTheReadsOfOnePatientOrOneOrderShowOrders() throws Exception {
		physicianAssistant();
		assertTrue(renders("GET", "order", true));
		assertTrue(renders("GET", "order/" + orders.get("test"), false));
		assertFalse(renders("GET", "order", false));
		for (String blank : new String[] { "", " ", "\u2003" }) {
			MockHttpServletRequest all = request("GET", "order", null);
			all.addParameter("patient", blank);
			assertFalse(ClinicalResponseFilter.showsOrders(all));
		}
		assertFalse(renders("POST", "order", true));
		assertFalse(renders("DELETE", "order/" + orders.get("test"), true));
		for (String path : new String[] { "order/" + orders.get("test") + "/fulfillerdetails", "ordergroup", "ordertype", "orderset",
		        "medicationdispense", "queue-entry" }) {
			assertFalse(path, renders("GET", path, true));
		}
		assertNothingKept();
	}

	/** Whether an order would be rendered after its service has read it. */
	private boolean renders(String method, String path, boolean ofOnePatient) throws Exception {
		MockHttpServletRequest request = request(method, path, null);
		if (ofOnePatient) { request.addParameter("patient", patient.getUuid()); }
		boolean[] shown = new boolean[1];
		new ClinicalResponseFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> {
			if (path.startsWith("obs")) { Context.getObsService().getObsByUuid(result.getUuid()); }
			else { Context.getOrderService().getAllOrdersByPatient(patient); }
			shown[0] = Context.hasPrivilege(PrivilegeConstants.GET_ORDERS);
		});
		return shown[0];
	}

	private static void assertNothingKept() {
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ORDERS));
		assertFalse(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
	}

	private String listed(String body) {
		TreeSet<String> found = new TreeSet<>();
		for (Map.Entry<String, String> order : orders.entrySet()) { if (body.contains("\"" + order.getValue() + "\"")) { found.add(order.getKey()); } }
		return found.toString();
	}

	private static List<String> names(JsonNode node) {
		List<String> names = new ArrayList<>();
		node.fieldNames().forEachRemaining(names::add);
		return names;
	}

	private String orders(String representation, String... parameter) throws Exception {
		MockHttpServletRequest request = request("GET", "order", representation);
		request.addParameter("patient", patient.getUuid());
		if (parameter.length > 0) { request.addParameter(parameter[0], parameter[1]); }
		return listOf(request, "order");
	}

	private String results() throws Exception {
		MockHttpServletRequest request = request("GET", "obs", "custom:(uuid,order:(uuid))");
		request.addParameter("patient", patient.getUuid());
		request.addParameter("concepts", result.getConcept().getUuid());
		return listOf(request, "obs");
	}

	private static String listOf(MockHttpServletRequest request, String resource) throws Exception {
		MockHttpServletResponse response = send(request, resource, null);
		assertEquals(response.getContentAsString(), 200, response.getStatus());
		return response.getContentAsString();
	}

	private static MockHttpServletResponse get(String resource, String uuid, String representation) throws Exception {
		return send(request("GET", resource + "/" + uuid, representation), resource, uuid);
	}

	private static MockHttpServletRequest request(String method, String path, String representation) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + REST + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + path);
		if (representation != null) { request.addParameter("v", representation); }
		return request;
	}

	private static MockHttpServletResponse send(MockHttpServletRequest request, String resource, String uuid) throws Exception {
		Context.flushSession();
		MainResourceController controller = Context.getRegisteredComponents(MainResourceController.class).get(0);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try {
				rendered = uuid == null ? controller.get(resource, request, response) : controller.retrieve(resource, uuid, request, response);
			}
			catch (Exception e) {
				try { rendered = controller.handleException(e, request, response); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
		return response;
	}

	private Encounter encounter(String name, String typeUuid) {
		EncounterType type = new EncounterType("orders " + name, name);
		if (typeUuid != null) { type.setUuid(typeUuid); }
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		encounter.setVisit(visit);
		encounter = Context.getEncounterService().saveEncounter(encounter);
		visit.addEncounter(encounter);
		return encounter;
	}

	private Order save(String name, Order order, int type, int concept, Encounter encounter) {
		order.setPatient(patient);
		order.setEncounter(encounter);
		order.setOrderType(Context.getOrderService().getOrderType(type));
		order.setConcept(Context.getConceptService().getConcept(concept));
		order.setOrderer(Context.getProviderService().getProvider(1));
		order.setCareSetting(Context.getOrderService().getCareSetting(1));
		order.setDateActivated(encounter.getEncounterDatetime());
		order.setUrgency(Order.Urgency.ROUTINE);
		if ("test".equals(name) || "plain".equals(name)) {
			order.setOrderGroup(group);
			group.getOrders().add(order);
		}
		Order saved = Context.getOrderService().saveOrder(order, null);
		encounter.addOrder(saved);
		orders.put(name, saved.getUuid());
		return saved;
	}

	private static org.hibernate.SessionFactory sessionFactory() {
		return Context.getRegisteredComponents(org.hibernate.SessionFactory.class).get(0);
	}

	/** Without Get Orders and Get Encounters, as in roles-common.csv. */
	private void physicianAssistant() throws Exception {
		as("Physician Assistant", "Manage Laboratory", "Manage Pharmacy", "Manage ANC", "Manage General Consultation",
		    PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_ENCOUNTER_ROLES, "Get Order Frequencies", ModulePrivileges.READ_MODULE_ORDERS);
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
		String username = "orders-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Order", null, "Reader"));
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
