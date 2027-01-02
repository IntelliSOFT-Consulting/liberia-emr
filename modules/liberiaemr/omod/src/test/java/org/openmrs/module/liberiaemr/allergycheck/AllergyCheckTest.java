/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.allergycheck;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.Allergen;
import org.openmrs.AllergenType;
import org.openmrs.Allergies;
import org.openmrs.Allergy;
import org.openmrs.CareSetting;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.Drug;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.FreeTextDosingInstructions;
import org.openmrs.GlobalProperty;
import org.openmrs.Order;
import org.openmrs.OrderAttribute;
import org.openmrs.OrderGroup;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.controller.AllergyCheckController;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilterTest;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.servlet.DispatcherServlet;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** A prescription and the recorded allergies (LE-721). The concepts are made here, with names that say what they stand for. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class AllergyCheckTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private DispatcherServlet servlet;
	private Patient patient;
	private Concept one;
	private Concept two;
	private Concept stranger;
	private Concept group;
	private Drug oneDrug;
	private Drug both;
	private Drug twoDrug;
	private Drug strangerDrug;
	private Drug unknownDrug;

	@Before public void data() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		patient = Context.getPatientService().getPatient(7);
		one = concept("Ingredient One", "Drug");
		two = concept("Ingredient Two", "Drug");
		stranger = concept("Stranger", "Drug");
		group = concept("Groupins", "Misc");
		oneDrug = drug("One 250 mg", one, one);
		twoDrug = drug("Two 250 mg", two, two);
		both = drug("One and Stranger 1 g", concept("One and Stranger", "Drug"), one, stranger);
		strangerDrug = drug("Stranger 5 mg", stranger, stranger);
		unknownDrug = drug("Brand", concept("Brand", "Drug"));
		set(AllergyCheck.GP_GROUPS, "{\"" + group.getUuid() + "\": [\"" + one.getUuid() + "\", \"" + two.getUuid() + "\"]}");
		AllergyCheck check = Context.getRegisteredComponent("liberiaemr.AllergyCheck", AllergyCheck.class);
		check.createReasonType();
		Context.flushSession();
		check.createReasonType();
		assertEquals("once", 1, Context.getOrderService().getAllOrderAttributeTypes().stream().filter(one -> AllergyCheck.REASON_TYPE.equals(one.getUuid())).count());
		Context.flushSession();
		servlet = PasswordChangeFilterTest.servlet(applicationContext);
	}

	// --- what matches -----------------------------------------------------------------------------

	@Test public void theSameIngredientAlsoInsideACombination() throws Exception {
		allergy(patient, AllergenType.DRUG, stranger, null);
		assertEquals("[]", warnings(oneDrug));
		assertEquals("INGREDIENT Stranger Stranger", warnings(strangerDrug));
		assertEquals("INGREDIENT Stranger Stranger", warnings(both));
		refused(order(both));
		saved(order(oneDrug));
	}

	@Test public void theSameGroupByTheListOnly() throws Exception {
		allergy(patient, AllergenType.DRUG, group, null);
		assertEquals("GROUP Groupins Ingredient One", warnings(oneDrug));
		assertEquals("GROUP Groupins Ingredient One", warnings(both));
		assertEquals("GROUP Groupins Ingredient Two", warnings(twoDrug));
		assertEquals("[]", warnings(strangerDrug));
		String message = refused(order(both));
		assertTrue(message, message.contains("One and Stranger 1 g matches a recorded allergy: Groupins (same group: Ingredient One)"));
		saved(order(strangerDrug));
	}

	/** One medicine of a group, and another of the same group. */
	@Test public void anAllergyToOneMedicineOfAGroup() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		assertEquals("INGREDIENT Ingredient One Ingredient One", warnings(oneDrug));
		assertEquals("GROUP Ingredient One Ingredient Two", warnings(twoDrug));
		refused(order(twoDrug));
	}

	@Test public void whatCannotBeComparedIsNamedAndStopsNothing() throws Exception {
		Concept other = concept("Other", "Misc");
		Concept noList = concept("Otherins", "Misc");
		allergy(patient, AllergenType.DRUG, other, "one, typed");
		allergy(patient, AllergenType.FOOD, one, null);
		allergy(patient, AllergenType.DRUG, noList, null);
		JsonNode body = compare(oneDrug);
		assertEquals("LISTED", body.get("status").asText());
		assertEquals("[\"one, typed\",\"Ingredient One\",\"Otherins\"]", body.get("notCompared").toString());
		assertEquals("[]", warnings(oneDrug));
		saved(order(oneDrug));
		assertTrue(compare(oneDrug).at("/medicines/" + oneDrug.getUuid() + "/known").asBoolean());
		assertFalse("its ingredients are not known", compare(unknownDrug).at("/medicines/" + unknownDrug.getUuid() + "/known").asBoolean());
	}

	@Test public void neverAskedIsNotTheSameAsNone() throws Exception {
		assertEquals("NOT_RECORDED", compare(oneDrug).get("status").asText());
		Allergies none = new Allergies();
		none.confirmNoKnownAllergies();
		Context.getPatientService().setAllergies(patient, none);
		Context.flushSession();
		assertEquals("NONE", compare(oneDrug).get("status").asText());
		saved(order(oneDrug));
	}

	@Test public void aRemovedAllergyNoLongerCounts() throws Exception {
		Allergy allergy = allergy(patient, AllergenType.DRUG, one, null);
		refused(order(oneDrug));
		Context.getPatientService().voidAllergy(allergy, "QA");
		Context.flushSession();
		assertEquals("[]", warnings(oneDrug));
		saved(order(oneDrug));
	}

	/** OpenMRS leaves the allergies with the record that is merged away. */
	@Test public void theAllergiesOfAMergedRecordCount() throws Exception {
		Patient first = Context.getPatientService().getPatient(8);
		Patient second = Context.getPatientService().getPatient(6);
		allergy(first, AllergenType.DRUG, one, null);
		Context.getPatientService().mergePatients(second, first);
		Context.flushSession();
		Context.getPatientService().mergePatients(patient, second);
		Context.flushSession();
		assertEquals("INGREDIENT Ingredient One Ingredient One", warnings(oneDrug));
		refused(order(oneDrug));
	}

	// --- the reason -------------------------------------------------------------------------------

	@Test public void theReasonIsKeptWithThePrescriptionAndHoldsForOne() throws Exception {
		allergy(patient, AllergenType.DRUG, group, null);
		for (String bad : new String[] { "", "  ", new String(new char[256]).replace('\0', 'x') }) { assertEquals(400, reason(oneDrug, bad).getStatus()); }
		refused(order(oneDrug));
		assertEquals(200, reason(oneDrug, " Took it before without a reaction ").getStatus());
		assertEquals("Took it before without a reaction", compare(oneDrug).at("/medicines/" + oneDrug.getUuid() + "/reason").asText());
		refused(order(twoDrug));
		String order = saved(order(oneDrug));
		JsonNode row = prescription(order);
		assertEquals("Took it before without a reaction", row.at("/reason/text").asText());
		assertEquals("[\"Groupins\"]", row.at("/reason/allergies").toString());
		assertEquals(Context.getAuthenticatedUser().getPersonName().getFullName(), row.at("/reason/by").asText());
		assertNotNull(row.at("/reason/when").asText(null));
		assertFalse(row.get("isNew").asBoolean());
		assertFalse("nothing for the page to work with", row.get("reason").has("seen"));
	}

	/** The next prescription asks again. The test runs in one transaction, so the end of it is played here. */
	@Test public void theReasonIsUsedUp() {
		KeptReasons reasons = new KeptReasons();
		Date now = new Date();
		reasons.keep(1, "p", "m", "why", Arrays.asList("a", "b"), now);
		KeptReasons.Kept kept = reasons.find(1, "p", "m", Collections.singleton("a"), now);
		assertEquals("why", kept.text);
		assertNull("another user", reasons.find(2, "p", "m", Collections.singleton("a"), now));
		assertNull("another client", reasons.find(1, "q", "m", Collections.singleton("a"), now));
		assertNull("another medicine", reasons.find(1, "p", "n", Collections.singleton("a"), now));
		assertNull("an allergy that was not shown", reasons.find(1, "p", "m", Arrays.asList("a", "c"), now));
		assertNull("after an hour", reasons.find(1, "p", "m", Collections.singleton("a"), new Date(now.getTime() + KeptReasons.HOLDS_FOR + 1)));
		assertTrue("the test has a transaction", TransactionSynchronizationManager.isSynchronizationActive());
		reasons.usedBy(1, "p", "m", kept);
		assertNotNull("a basket that is not saved yet keeps it", reasons.find(1, "p", "m", Collections.singleton("a"), now));
		for (TransactionSynchronization end : TransactionSynchronizationManager.getSynchronizations()) {
			if (end.getClass().getName().contains("KeptReasons")) { end.afterCommit(); }
		}
		assertNull(reasons.find(1, "p", "m", Collections.singleton("a"), now));
	}

	@Test public void anAllergyAddedMeanwhileAsksAgain() throws Exception {
		allergy(patient, AllergenType.DRUG, group, null);
		reason(both, "Discussed");
		allergy(patient, AllergenType.DRUG, stranger, null);
		refused(order(both));
		reason(both, "Discussed both");
		saved(order(both));
	}

	@Test public void anAllergyAddedAfterThePrescriptionIsShownOnIt() throws Exception {
		String before = saved(order(oneDrug));
		assertEquals("[]", prescription(before).get("warnings").toString());
		allergy(patient, AllergenType.DRUG, one, null);
		JsonNode row = prescription(before);
		assertEquals("INGREDIENT", row.at("/warnings/0/by").asText());
		assertTrue(row.get("isNew").asBoolean());
		assertTrue(row.get("reason").isNull());
		assertEquals("another client has no such prescription", 0, get(Context.getPatientService().getPatient(8), "order=" + before).get("prescriptions").size());
	}

	/** A medicine whose name is hidden from the user (ADR 0016) is not told by its allergies either. */
	@Test public void aHiddenMedicineIsNotTold() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		reason(oneDrug, "Discussed");
		String order = saved(order(oneDrug));
		AllergyCheck check = Context.getRegisteredComponent("liberiaemr.AllergyCheck", AllergyCheck.class);
		Map<String, Object> body = check.ofPrescriptions(patient.getUuid(), Collections.singleton(order), concept -> concept.equals(one.getUuid()));
		assertEquals("{" + order + "={hidden=true}}", String.valueOf(body.get("prescriptions")));
	}

	// --- every way to save ------------------------------------------------------------------------

	@Test public void throughAnEncounter() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		String encounter = "{\"patient\":\"" + patient.getUuid() + "\",\"encounterType\":\"" + Context.getEncounterService().getEncounterType(1).getUuid()
		        + "\",\"orders\":[" + order(strangerDrug) + "," + order(oneDrug) + "]}";
		MockHttpServletResponse answer = send("POST", "encounter", encounter);
		assertEquals(answer.getContentAsString(), 400, answer.getStatus());
		assertTrue(answer.getContentAsString(), message(answer).contains("Allergy warning. One 250 mg matches"));
		reason(oneDrug, "Discussed");
		// A server takes back the first order with the encounter. This test runs in one transaction, so it is left out.
		answer = send("POST", "encounter", encounter.replace(order(strangerDrug) + ",", ""));
		assertEquals(answer.getContentAsString(), 201, answer.getStatus());
	}

	@Test public void revisingAndRenewingAskAndStoppingNever() throws Exception {
		String first = saved(order(oneDrug));
		String second = saved(order(twoDrug));
		allergy(patient, AllergenType.DRUG, group, null);
		String previous = ",\"previousOrder\":\"" + first + "\"";
		refused(order(oneDrug).replace("\"NEW\"", "\"REVISE\"" + previous));
		refused(order(oneDrug).replace("\"NEW\"", "\"RENEW\"" + previous));
		saved(order(oneDrug).replace("\"NEW\"", "\"DISCONTINUE\"" + previous));
		reason(twoDrug, "Discussed");
		String revised = saved(order(twoDrug).replace("\"NEW\"", "\"REVISE\",\"previousOrder\":\"" + second + "\""));
		assertEquals("Discussed", prescription(revised).at("/reason/text").asText());
		// By the service, as a job or another page does it.
		Order stop = Context.getOrderService().getOrderByUuid(revised);
		assertNotNull(Context.getOrderService().discontinueOrder(stop, "QA", null, stop.getOrderer(), stop.getEncounter()));
	}

	@Test public void aGroupOfOrdersAndAnEarlierDate() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		DrugOrder order = made(oneDrug);
		try {
			Context.getOrderService().saveRetrospectiveOrder(order, null);
			org.junit.Assert.fail("an order with an earlier date");
		}
		catch (ReasonNeeded expected) { }
		OrderGroup set = new OrderGroup();
		set.setPatient(patient);
		set.setEncounter(order.getEncounter());
		order = made(oneDrug);
		set.addOrder(order);
		try {
			Context.getOrderService().saveOrderGroup(set);
			org.junit.Assert.fail("a group");
		}
		catch (ReasonNeeded expected) { }
	}

	/** Only the check writes the reason. */
	@Test public void aReasonThatCameWithThePrescriptionDoesNotCount() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		DrugOrder order = made(oneDrug);
		OrderAttribute own = new OrderAttribute();
		own.setAttributeType(Context.getOrderService().getOrderAttributeTypeByUuid(AllergyCheck.REASON_TYPE));
		own.setValueReferenceInternal("{\"reason\":\"mine\"}");
		order.addAttribute(own);
		try {
			Context.getOrderService().saveOrder(order, null);
			org.junit.Assert.fail("refused");
		}
		catch (ReasonNeeded expected) { }
	}

	@Test public void theSettingSwitchesItOff() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		set(AllergyCheck.GP_ENABLED, "false");
		assertFalse(compare(oneDrug).get("enabled").asBoolean());
		assertEquals("[]", warnings(oneDrug));
		saved(order(oneDrug));
		set(AllergyCheck.GP_ENABLED, "");
		assertTrue("on without a value", compare(oneDrug).get("enabled").asBoolean());
		set(AllergyCheck.GP_GROUPS, "not json");
		assertEquals("the ingredient is still compared", "INGREDIENT Ingredient One Ingredient One", warnings(oneDrug));
	}

	// --- roles ------------------------------------------------------------------------------------

	/**
	 * Whoever prescribes can also read the allergies and give the reason. The Systems Administrator writes in every module and
	 * reads no allergies: that role is told to leave it to somebody who does.
	 */
	@Test public void everyRoleThatPrescribesReadsAllergies() throws Exception {
		allergy(patient, AllergenType.DRUG, one, null);
		Set<String> prescribe = new TreeSet<>();
		Set<String> left = new TreeSet<>();
		// A medicine for each role: OpenMRS refuses a second active prescription of the same one.
		Map<String, Drug> medicines = new java.util.HashMap<>();
		for (String role : ShippedRoles.all().keySet()) { medicines.put(role, drug("One, " + role, concept("One, " + role, "Drug"), one)); }
		Map<String, DrugOrder> orders = new java.util.HashMap<>();
		for (Map.Entry<String, Drug> medicine : medicines.entrySet()) { orders.put(medicine.getKey(), made(medicine.getValue())); }
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			Drug medicine = medicines.get(role.getKey());
			ShippedRoles.signIn(role.getKey(), role.getValue());
			boolean reads = Context.hasPrivilege("Get Allergies");
			assertEquals(role.getKey(), reads ? 200 : 403, sendTo(patient, "GET", "drug=" + medicine.getUuid(), null).getStatus());
			assertEquals(role.getKey(), reads ? 200 : 403, reason(medicine, "Discussed").getStatus());
			try {
				Context.getOrderService().saveOrder(orders.get(role.getKey()), null);
				prescribe.add(role.getKey());
				assertTrue(role.getKey(), reads);
			}
			catch (ReasonNeeded e) {
				assertFalse(role.getKey() + " could not give a reason", reads);
				assertFalse(e.getMessage(), e.getMessage().contains("Ingredient One"));
				left.add(role.getKey());
			}
			catch (RuntimeException notAPrescriber) { }
		}
		prescribe.removeIf(name -> name.matches("(Privilege Level|Application|Organizational): .*"));
		assertEquals("[Clinician, Facility in-charge, Midwife, Nurse, Pharmacist, Physician Assistant]", prescribe.toString());
		assertEquals("[Systems Administrator]", left.toString());
	}

	// -----------------------------------------------------------------------------------------------

	private static Concept concept(String name, String type) {
		Concept concept = new Concept();
		concept.addName(new ConceptName(name, Locale.ENGLISH));
		concept.addDescription(new ConceptDescription(name, Locale.ENGLISH));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName(type));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		return Context.getConceptService().saveConcept(concept);
	}

	private static Drug drug(String name, Concept concept, Concept... ingredients) {
		Drug drug = new Drug();
		drug.setName(name);
		drug.setConcept(concept);
		drug.setCombination(ingredients.length > 1);
		drug = Context.getConceptService().saveDrug(drug);
		Context.flushSession();
		// Not through Drug.ingredients: OpenMRS 2.6.9 does not save those.
		for (Concept ingredient : ingredients) {
			Context.getRegisteredComponents(org.hibernate.SessionFactory.class).get(0).getCurrentSession()
			        .createNativeQuery("insert into drug_ingredient (drug_id, ingredient_id, uuid) values (" + drug.getDrugId() + ", " + ingredient.getConceptId()
			                + ", '" + java.util.UUID.randomUUID() + "')").executeUpdate();
		}
		return drug;
	}

	private static Allergy allergy(Patient whose, AllergenType type, Concept allergen, String typed) {
		Allergy allergy = new Allergy();
		allergy.setPatient(whose);
		Allergen what = new Allergen(type, allergen, typed);
		allergy.setAllergen(what);
		Context.getPatientService().saveAllergy(allergy);
		Context.flushSession();
		return allergy;
	}

	private DrugOrder made(Drug drug) {
		DrugOrder order = new DrugOrder();
		order.setPatient(Context.getPatientService().getPatient(patient.getPatientId()));
		order.setDrug(drug);
		order.setConcept(drug.getConcept());
		order.setCareSetting(Context.getOrderService().getCareSettingByName(CareSetting.CareSettingType.INPATIENT.toString()));
		order.setOrderer(Context.getProviderService().getProvider(1));
		order.setEncounter(encounter());
		order.setDosingType(FreeTextDosingInstructions.class);
		order.setDosingInstructions("As directed");
		return order;
	}

	private Encounter encounter() { return Context.getEncounterService().getEncounter(3); }

	private String order(Drug drug) {
		return "{\"type\":\"drugorder\",\"action\":\"NEW\",\"patient\":\"" + patient.getUuid() + "\",\"drug\":\"" + drug.getUuid() + "\",\"concept\":\""
		        + drug.getConcept().getUuid() + "\",\"careSetting\":\"" + Context.getOrderService().getCareSettingByName("INPATIENT").getUuid()
		        + "\",\"orderer\":\"" + Context.getProviderService().getProvider(1).getUuid() + "\",\"encounter\":\"" + encounter().getUuid()
		        + "\",\"dosingType\":\"org.openmrs.FreeTextDosingInstructions\",\"dosingInstructions\":\"As directed\"}";
	}

	private String saved(String order) throws Exception {
		MockHttpServletResponse answer = send("POST", "order", order);
		assertEquals(answer.getContentAsString(), 201, answer.getStatus());
		Context.flushSession();
		return MAPPER.readTree(answer.getContentAsString()).get("uuid").asText();
	}

	/** The message that the order basket shows. */
	private String refused(String order) throws Exception {
		MockHttpServletResponse answer = send("POST", "order", order);
		assertEquals(answer.getContentAsString(), 400, answer.getStatus());
		String message = message(answer);
		assertTrue(message, message.contains("give a reason under \"Allergy warning\""));
		return message;
	}

	private static String message(MockHttpServletResponse answer) throws Exception {
		return MAPPER.readTree(answer.getContentAsString()).at("/error/message").asText();
	}

	private JsonNode compare(Drug drug) throws Exception { return get(patient, "drug=" + drug.getUuid()); }

	private String warnings(Drug drug) throws Exception {
		JsonNode warnings = compare(drug).at("/medicines/" + drug.getUuid() + "/warnings");
		if (warnings.size() == 0) { return warnings.toString(); }
		assertEquals(1, warnings.size());
		JsonNode one = warnings.get(0);
		return one.get("by").asText() + " " + one.get("allergy").asText() + " " + one.get("ingredient").asText();
	}

	private JsonNode prescription(String order) throws Exception { return get(patient, "order=" + order).at("/prescriptions/" + order); }

	private JsonNode get(Patient whose, String query) throws Exception {
		MockHttpServletResponse answer = sendTo(whose, "GET", query, null);
		assertEquals(answer.getContentAsString(), 200, answer.getStatus());
		return MAPPER.readTree(answer.getContentAsString());
	}

	private MockHttpServletResponse reason(Drug drug, String text) throws Exception {
		return sendTo(patient, "POST", null, MAPPER.writeValueAsString(new java.util.TreeMap<>(new java.util.HashMap<String, String>() {{
			put("drug", drug.getUuid());
			put("reason", text);
		}})));
	}

	/** The controller itself: the context of the tests does not map the addresses of this module. */
	private MockHttpServletResponse sendTo(Patient whose, String method, String query, String body) throws Exception {
		AllergyCheckController controller = new AllergyCheckController();
		ReflectionTestUtils.setField(controller, "check", Context.getRegisteredComponent("liberiaemr.AllergyCheck", AllergyCheck.class));
		ResponseEntity<Map<String, Object>> answer;
		if ("POST".equals(method)) { answer = controller.reason(whose.getUuid(), MAPPER.readValue(body, new TypeReference<Map<String, String>>() {})); }
		else {
			List<String> named = Collections.singletonList(query.split("=")[1]);
			answer = controller.compare(whose.getUuid(), query.startsWith("drug") ? named : null, query.startsWith("order") ? named : null,
			    new MockHttpServletRequest());
		}
		MockHttpServletResponse response = new MockHttpServletResponse();
		response.setStatus(answer.getStatusCodeValue());
		response.getWriter().write(MAPPER.writeValueAsString(answer.getBody()));
		return response;
	}

	private MockHttpServletResponse send(String method, String resource, String body) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		servlet.service(request(method, resource, body), response);
		return response;
	}

	private static MockHttpServletRequest request(String method, String resource, String body) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs/ws/rest/v1/" + resource);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + resource);
		request.addHeader("Accept", "application/json");
		if (body != null) {
			request.setContentType("application/json");
			request.setContent(body.getBytes(StandardCharsets.UTF_8));
		}
		return request;
	}

	private static void set(String property, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(property, value));
		Context.flushSession();
	}
}
