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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.servlet.ServletException;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Role;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.core.MethodParameter;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerMapping;

/**
 * References in a request body are read as uuids (LE-719). The requests go through Spring's dispatcher and
 * the REST module's own controllers and converters.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class RestReferencesTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final List<String> ROLES = Arrays.asList("Nurse", "Clinician", "Physician Assistant", "Registrar");
	/** The tables that are compared. */
	private static final String[] KEPT = { "select location_id, name, description, retired, uuid from location",
	        "select form_id, name, published, encounter_type, retired, uuid from form",
	        "select encounter_type_id, name, retired, view_privilege, edit_privilege, uuid from encounter_type",
	        "select privilege, description, uuid from privilege", "select provider_id, person_id, name, identifier, retired, uuid from provider",
	        "select encounter_role_id, name, uuid from encounter_role", "select visit_type_id, name, retired, uuid from visit_type",
	        "select person_id, gender, dead, birthdate, voided, uuid from person where person_id <= 1000",
	        "select patient_id, voided from patient", "select person_name_id, person_id, given_name, voided, uuid from person_name where person_name_id <= 10000",
	        "select patient_identifier_id, patient_id, identifier, voided from patient_identifier",
	        "select person_address_id, person_id, coalesce(address1, ''), voided from person_address",
	        "select visit_id, patient_id, visit_type_id, location_id, date_started, date_stopped, voided from visit",
	        "select obs_id, person_id, encounter_id, obs_group_id, value_numeric, voided from obs", "select user_id, username, system_id, retired, uuid from users",
	        "select user_id, role from user_role", "select role, description, uuid from role", "select parent_role, child_role from role_role",
	        "select role, privilege from role_privilege", "select concept_id, version, retired, uuid from concept",
	        "select drug_id, name, retired from drug", "select order_id, encounter_id, voided, instructions from orders" };
	private DispatcherServlet dispatcher;

	@Before public void server() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		Context.getUserService().saveRole(new Role("QA role", "QA"));
		dispatcher = RestAddressesTest.dispatcher(applicationContext);
		// An encounter that every role that writes encounters can save.
		sql("update encounter_type set uuid = '" + ContentUuids.get("var.encountertype.triage.uuid") + "' where encounter_type_id = 1");
		sql("update encounter set creator = 502, encounter_type = 1, form_id = 1, visit_id = 1 where encounter_id = 4");
		sql("update visit set creator = 502, patient_id = 7 where visit_id = 1");
		sql("update obs set voided = true where encounter_id = 4");
		Context.flushSession();
		Context.clearSession();
	}

	// --- references ------------------------------------------------------------------------

	private Map<String, List<String>> references() {
		String location = ref("location", 2, "'name': 'changed', 'description': 'changed'");
		String type = ref("encounter_type", 2, "'name': 'changed', 'description': 'changed', 'editPrivilege': {'uuid': '" + one("select min(uuid) from privilege")
		        + "', 'description': 'changed'}");
		String person = ref("person", 9, "'gender': 'F', 'names': [" + ref("person_name", 9, "'givenName': 'Changed'") + "]");
		String provider = ref("provider", 1, "'name': 'changed', 'identifier': 'changed', 'person': " + person);
		String role = ref("encounter_role", 1, "'name': 'changed', 'description': 'changed'");
		String account = ref("users", 502, "'systemId': 'changed', 'roles': [" + ref("role", "role", "'QA role'", "'description': 'changed'") + "]");
		String patient = ref("patient", "person", 7, "'gender': 'M', 'person': " + person);
		Map<String, List<String>> bodies = new LinkedHashMap<>();
		bodies.put("encounter/" + uuid("encounter", 4), Arrays.asList("'location': " + location, "'encounterType': " + type,
		    "'form': " + ref("form", 1, "'name': 'changed', 'description': 'changed', 'encounterType': " + type),
		    "'visit': " + ref("visit", 1, "'startDatetime': '2004-01-01', 'patient': " + patient), "'creator': " + account, "'patient': " + patient,
		    "'encounterProviders': [{'provider': " + provider + ", 'encounterRole': " + role + "}]",
		    "'location': " + ref("location", 2, "'creator': " + account + ", 'changedBy': " + account)));
		bodies.put("obs/" + uuid("obs", 7), Arrays.asList("'location': " + location, "'person': " + person, "'creator': " + account,
		    "'encounter': " + ref("encounter", 3, "'location': " + location)));
		bodies.put("visit/" + uuid("visit", 1), Arrays.asList("'location': " + location, "'visitType': " + ref("visit_type", 1, "'name': 'changed', 'description': 'changed'"),
		    "'patient': " + patient, "'creator': " + account, "'encounters': [" + ref("encounter", 4, "'location': " + location) + "]"));
		bodies.put("patient/" + uuid("person", 7), Arrays.asList("'person': {'causeOfDeath': " + ref("concept", 5, "'version': 'changed'") + "}",
		    "'person': {'personCreator': " + account + "}"));
		bodies.put("encounter", Collections.singletonList("'encounterDatetime': '2020-01-01', 'patient': " + patient + ", 'encounterType': " + type + ", 'location': " + location
		        + ", 'obs': [{'concept': '" + uuid("concept", 5089) + "', 'value': 5, 'person': " + person + ", 'location': " + location + ", 'creator': " + account + "}]"));
		return bodies;
	}

	@Test public void aReferenceIsReadAsItsUuid() throws Exception {
		Map<String, Set<String>> shipped = ShippedRoles.all();
		for (String role : ROLES) {
			for (boolean more : new boolean[] { false, true }) {
				Set<String> privileges = new HashSet<>(shipped.get(role));
				if (more) { privileges.addAll(Arrays.asList("Get Users", "Get Roles", "Get Privileges", "Get Providers", "Get Observations", "Add Observations", "Edit Observations",
				    "Get Encounters", "Add Encounters", "Edit Encounters", "Edit Patients", "Edit Visits")); }
				ShippedRoles.signIn(role, privileges);
				Set<String> saved = savesItsOwnRecord(role + (more ? " with more privileges" : ""));
				if (more) { assertTrue(role + " " + saved, saved.containsAll(Arrays.asList("obs location", "visit location", "visit visitType", "visit patient", "patient person"))); }
			}
		}
	}

	/** The rule is the same for a super user. */
	@Test public void aReferenceOfASuperUserIsReadAsItsUuid() throws Exception {
		assertEquals(new TreeSet<>(Arrays.asList("encounter location", "encounter encounterType", "encounter form", "encounter visit", "encounter creator", "encounter patient",
		    "encounter encounterProviders", "encounter encounterDatetime", "obs location", "obs person", "obs encounter", "visit location", "visit visitType", "visit patient",
		    "visit creator", "visit encounters", "patient person")), savesItsOwnRecord("admin"));
	}

	/** Which bodies were saved, by the resource and the first property. */
	private Set<String> savesItsOwnRecord(String who) throws Exception {
		Set<String> saved = new TreeSet<>();
		for (Map.Entry<String, List<String>> address : references().entrySet()) {
			for (String body : address.getValue()) {
				List<String> before = kept(address.getKey());
				MockHttpServletResponse answer = send("POST", address.getKey(), "{" + body + "}");
				if (answer.getStatus() < 300) { saved.add(address.getKey().split("/")[0] + " " + body.split("'")[1]); }
				List<String> changed = kept(address.getKey());
				changed.removeAll(before);
				assertEquals(who + " " + address.getKey() + " " + body + " " + answer.getContentAsString(), Collections.emptyList(), changed);
			}
		}
		return saved;
	}

	private List<String> kept() { return kept(""); }

	/** All but the table of the record that is written itself. */
	private List<String> kept(String address) {
		String own = "encounter".equals(address) ? " from obs" : " from " + address.split("/")[0];
		List<String> all = new ArrayList<>();
		for (String table : KEPT) {
			if (table.endsWith(own)) { continue; }
			for (Object row : session().createNativeQuery(table + " order by 1, 2").list()) { all.add(Arrays.toString((Object[]) row).replaceAll("clob\\d+: ", "")); }
		}
		return all;
	}

	/** As when the first answer was lost, and the page sends the client again. */
	@Test public void aClientIsRegisteredOnce() throws Exception {
		String client = "0e6e5b7e-0000-4000-8000-000000000002";
		String body = "{'uuid': '" + client + "', 'person': {'uuid': '" + client + "', 'gender': 'F', 'names': [{'givenName': 'Made', 'familyName': 'Up'}]}, 'identifiers': [" + identifier("QA-1") + "]}";
		ok(send("POST", "patient", body));
		String person = "'person': {'uuid': '" + client + "'}";
		for (boolean voided : new boolean[] { false, true }) {
			sql("update patient set voided = " + voided + " where patient_id = (select person_id from person where uuid = '" + client + "')");
			List<String> before = kept();
			for (String again : new String[] { body.replace("QA-1", "QA-4"), "{" + person + ", 'identifiers': [" + identifier("QA-4") + "]}",
			        "{'person': '" + client + "', 'identifiers': [" + identifier("QA-4") + "]}",
			        "{'uuid': '" + client + "', 'person': {'gender': 'F', 'names': [{'givenName': 'Made', 'familyName': 'Up'}]}, 'identifiers': [" + identifier("QA-4") + "]}" }) {
				MockHttpServletResponse answer = send("POST", "patient", again);
				assertEquals(again, 400, answer.getStatus());
				assertEquals("[This client is stored already]", MAPPER.readTree(answer.getContentAsString()).at("/error/message").asText());
				assertEquals(before, kept());
			}
		}
	}

	@Test public void aStoredPersonBecomesAClientByUuid() throws Exception {
		List<String> before = kept();
		MockHttpServletResponse answer = send("POST", "patient", "{'person': " + ref("person", 9, "'gender': 'F', 'names': [{'givenName': 'Changed', 'familyName': 'Changed'}]")
		        + ", 'identifiers': [" + identifier("QA-5") + "]}");
		assertEquals(400, answer.getStatus());
		assertTrue(answer.getContentAsString().contains("This person is stored already"));
		assertEquals(before, kept());
		ok(send("POST", "patient", "{'person': " + ref("person", 9, "'display': 'x', 'links': []") + ", 'identifiers': [" + identifier("QA-5") + "]}"));
		assertEquals(1, count("select count(*) from patient_identifier where patient_id = 9 and identifier = 'QA-5'"));
		before.removeIf(row -> row.startsWith("[9, "));
		List<String> after = kept();
		after.removeIf(row -> row.startsWith("[9, ") || row.contains("QA-5"));
		assertEquals(before, after);
	}

	private static String identifier(String value) {
		return "{'identifier': '" + value + "', 'identifierType': '" + uuid("patient_identifier_type", 2) + "', 'location': '" + uuid("location", 1) + "', 'preferred': true}";
	}

	/** Nothing that was sent is left out without a word. */
	@Test public void theDetailsOfAPersonAreSavedAtItsOwnAddress() throws Exception {
		List<String> before = kept();
		for (String address : new String[] { "user/" + uuid("users", 502), "provider/" + uuid("provider", 1), "provider" }) {
			for (String detail : new String[] { "'names': []", "'gender': 'F'", "'birthdate': '1990-01-01'", "'attributes': []" }) {
				MockHttpServletResponse answer = send("POST", address, "{'person': " + ref("person", 9, detail) + "}");
				assertEquals(address + " " + detail, 400, answer.getStatus());
				assertTrue(answer.getContentAsString().contains("at the address of the person"));
			}
		}
		assertEquals(before, kept());
		ok(send("POST", "provider", "{'identifier': 'QA', 'person': " + ref("person", 9, "'display': 'x'") + "}"));
		assertEquals(1, count("select count(*) from provider where identifier = 'QA' and person_id = 9"));
	}

	@Test public void aPartBelongsToItsRecord() throws Exception {
		List<String> before = kept();
		String person = "person/" + uuid("person", 7);
		for (String[] refused : new String[][] {
		        { "encounter/" + uuid("encounter", 4), "'obs': [" + ref("obs", 7, "'value': 1") + "]" },
		        { "encounter/" + uuid("encounter", 4), "'obs': ['" + uuid("obs", 7) + "']" },
		        { "encounter", "'encounterType': '" + uuid("encounter_type", 1) + "', 'patient': '" + uuid("person", 7) + "', 'obs': [" + ref("obs", 7, "'value': 1") + "]" },
		        { person, "'names': [" + ref("person_name", 9, "'givenName': 'Changed'") + "]" }, { person, "'preferredName': " + ref("person_name", 9, "'givenName': 'Changed'") },
		        { "patient/" + uuid("person", 7), "'person': {'names': [" + ref("person_name", 9, "'givenName': 'Changed'") + "]}" } }) {
			MockHttpServletResponse answer = send("POST", refused[0], "{" + refused[1] + "}");
			assertEquals(refused[1], 400, answer.getStatus());
			assertTrue(answer.getContentAsString().contains("belongs to another record"));
			assertEquals(refused[1], before, kept());
		}
		// An order is named by its uuid. Order 6 is one of encounter 6.
		for (String encounter : new String[] { uuid("encounter", 4), (String) one("select e.uuid from encounter e join orders o on o.encounter_id = e.encounter_id where o.order_id = 6") }) {
			MockHttpServletResponse answer = send("POST", "encounter/" + encounter, "{'orders': [{'uuid': '" + one("select order_number from orders where order_id = 6") + "', 'instructions': 'changed'}]}");
			assertEquals(400, answer.getStatus());
			assertTrue(answer.getContentAsString().contains("An order is named by its uuid"));
			assertEquals(before, kept());
		}
	}

	@Test public void aMedicineIsOrderedRevisedAndStopped() throws Exception {
		sql("update orders set date_stopped = date_activated where patient_id = 7");
		for (boolean withEncounter : new boolean[] { true, false }) {
			String drug = "'type': 'drugorder', 'patient': '" + uuid("person", 7) + "', 'careSetting': " + ref("care_setting", 1, "'display': 'x'") + ", 'orderer': " + ref("provider", 1, "'display': 'x'")
			        + ", 'concept': " + ref("concept", 88, "'display': 'ASPIRIN'") + ", 'drug': " + ref("drug", 3, "'display': 'ASPIRIN'") + ", 'dosingType': 'org.openmrs.FreeTextDosingInstructions',"
			        + " 'quantity': 5, 'quantityUnits': " + ref("concept", 51, "'display': 'x'") + ", 'numRefills': 0";
			String uuid = order(withEncounter, "{'action': 'NEW', " + drug + ", 'dosingInstructions': 'first'}", "first");
			uuid = order(withEncounter, "{'action': 'REVISE', 'previousOrder': {'uuid': '" + uuid + "', 'display': 'x'}, " + drug + ", 'dosingInstructions': 'second'}", "second");
			order(withEncounter, "{'action': 'DISCONTINUE', 'previousOrder': '" + uuid + "', " + drug + ", 'dosingInstructions': 'third'}", "third");
			assertEquals(3, count("select count(*) from drug_order d join orders o on o.order_id = d.order_id where d.dosing_instructions in ('first', 'second', 'third')"
			        + " and o.voided = false and d.drug_inventory_id = 3 and o.care_setting = 1 and o.patient_id = 7"));
			assertEquals(2, count("select count(*) from drug_order d join orders o on o.order_id = d.order_id where d.dosing_instructions in ('first', 'second') and o.date_stopped is not null"));
			sql("update drug_order set dosing_instructions = 'done' where dosing_instructions in ('first', 'second', 'third')");
		}
	}

	/** In an encounter, as the order basket does it, or at the address of orders. Gives the uuid. */
	private String order(boolean withEncounter, String order, String instructions) throws Exception {
		ok(withEncounter ? send("POST", "encounter", "{'patient': '" + uuid("person", 7) + "', 'encounterType': '" + uuid("encounter_type", 1) + "', 'location': '" + uuid("location", 1)
		        + "', 'obs': [], 'orders': [" + order + "]}") : send("POST", "order", order.replace("'type'", "'encounter': " + ref("encounter", 4, "'display': 'x'") + ", 'type'")));
		return (String) one("select o.uuid from orders o join drug_order d on o.order_id = d.order_id where d.dosing_instructions = '" + instructions + "'");
	}

	@Test public void aPathOrANumberOfTheDatabaseIsNoPropertyOfAPart() throws Exception {
		List<String> before = kept("encounter");
		String[] parts = { "'person.display': 'changed'", "'location.name': 'changed'", "'encounter.location.name': 'changed'", "'concept.version': 'changed'" };
		for (String part : parts) {
			send("POST", "encounter/" + uuid("encounter", 4), "{'obs': [{'concept': '" + uuid("concept", 5089) + "', 'value': 5, 'location': '" + uuid("location", 2)
			        + "', 'person': '" + uuid("person", 7) + "', 'encounter': '" + uuid("encounter", 4) + "', " + part + "}]}");
			assertEquals(part, before, kept("encounter"));
		}
		send("POST", "person/" + uuid("person", 7), "{'names': [{'givenName': 'Changed', 'familyName': 'Changed', 'personNameId': 9}]}");
		assertNotEquals("Changed", one("select given_name from person_name where person_name_id = 9"));
	}

	@Test public void aParameterNextToAFileNamesRecordsByUuidAlone() {
		String concept = uuid("concept", 5089);
		MockHttpServletRequest request = new MockHttpServletRequest();
		assertTrue(RestReferences.plainParameter(request, "obs"));
		for (String[] json : new String[][] { { "{'concept': '" + concept + "', 'value': 5}", "yes" }, { "{'concept': {'uuid': '" + concept + "'}, 'value': 5}", "yes" },
		        { "{'concept': {'uuid': '" + concept + "', 'version': 'changed'}}", "no" }, { "{'person': {'uuid': 'a', 'gender': 'F'}}", "no" }, { "{'person': 'a', 'concept': '" + concept + "', 'groupMembers': [], 'obsDatetime': 'now'}", "yes" }, { "no JSON", "no" } }) {
			request.setParameter("json", json[0].replace('\'', '"'));
			assertEquals(json[0], "yes".equals(json[1]), RestReferences.plainParameter(request, "obs"));
		}
	}

	// --- what the pages save ------------------------------------------------------------------------------------------

	/** As the form engine does it: references as they were read, groups, and an edit of stored answers. */
	@Test public void aFormIsSavedAndCorrected() throws Exception {
		String weight = ref("concept", 5089, "'display': 'WEIGHT', 'links': []");
		String coded = ref("concept", 21, "'display': 'FOOD ASSISTANCE FOR ENTIRE FAMILY'");
		JsonNode made = ok(send("POST", "encounter", "{'encounterDatetime': '2020-01-01', 'patient': '" + uuid("person", 7) + "', 'encounterType': "
		        + ref("encounter_type", 1, "'display': 'x'") + ", 'location': " + ref("location", 1, "'display': 'x'") + ", 'form': " + ref("form", 1, "'display': 'x'") + ", 'visit': null,"
		        + " 'encounterProviders': [{'provider': '" + uuid("provider", 1) + "', 'encounterRole': '" + uuid("encounter_role", 1) + "'}],"
		        + " 'obs': [{'concept': " + weight + ", 'value': 61.5, 'formFieldNamespace': 'rfe-forms', 'formFieldPath': 'rfe-forms-weight'},"
		        + " {'concept': '" + uuid("concept", 23) + "', 'groupMembers': [{'concept': " + coded + ", 'value': " + ref("concept", 7, "'display': 'YES', 'names': [{'uuid': 'a', 'display': 'b'}]") + "},"
		        + " {'concept': " + weight + ", 'value': 4}]}]}"));
		String encounter = made.get("uuid").asText();
		assertEquals(4, count("select count(*) from obs o join encounter e on e.encounter_id = o.encounter_id where o.voided = false and e.uuid = '" + encounter + "'"));
		assertEquals(1, count("select count(*) from encounter_provider p join encounter e on e.encounter_id = p.encounter_id where e.uuid = '" + encounter + "'"));
		String answers = "from obs o join encounter e on e.encounter_id = o.encounter_id where o.voided = false and e.uuid = '" + encounter + "'";
		assertEquals(7, count("select o.value_coded " + answers + " and o.concept_id = 21"));
		String single = (String) one("select o.uuid " + answers + " and o.value_numeric = 61.5");
		String member = (String) one("select o.uuid " + answers + " and o.value_numeric = 4");
		String group = (String) one("select o.uuid " + answers + " and o.concept_id = 23");

		ok(send("POST", "encounter/" + encounter, "{'obs': [{'uuid': '" + single + "', 'concept': " + weight + ", 'value': 62},"
		        + " {'uuid': '" + group + "', 'groupMembers': [{'uuid': '" + member + "', 'value': 6}]}]}"));
		assertEquals(1, count("select count(*) " + answers + " and o.value_numeric = 62"));
		assertEquals(1, count("select count(*) " + answers + " and o.value_numeric = 6 and o.obs_group_id is not null"));
		String now = (String) one("select o.uuid " + answers + " and o.value_numeric = 62");
		ok(send("POST", "encounter/" + encounter, "{'obs': [{'uuid': '" + now + "', 'voided': true}]}"));
		assertEquals(0, count("select count(*) " + answers + " and o.value_numeric = 62"));
	}

	@Test public void aClientIsRegisteredAndCorrected() throws Exception {
		String client = "0e6e5b7e-0000-4000-8000-000000000001";
		String type = uuid("patient_identifier_type", 2);
		String attribute = uuid("person_attribute_type", 1);
		ok(send("POST", "patient", "{'uuid': '" + client + "', 'person': {'uuid': '" + client + "', 'gender': 'F', 'birthdate': '1990-01-01', 'dead': false,"
		        + " 'names': [{'preferred': true, 'givenName': 'Made', 'familyName': 'Up'}], 'addresses': [{'address1': 'A street', 'preferred': true}],"
		        + " 'attributes': [{'attributeType': {'uuid': '" + attribute + "', 'display': 'x'}, 'value': 'one'}]},"
		        + " 'identifiers': [{'identifier': 'QA-2', 'identifierType': {'uuid': '" + type + "', 'name': 'x'}, 'location': " + ref("location", 1, "'display': 'x'") + ", 'preferred': true}]}"));
		String id = "(select person_id from person where uuid = '" + client + "')";
		assertEquals("QA-2", one("select identifier from patient_identifier where patient_id = " + id));
		String name = (String) one("select uuid from person_name where person_id = " + id);
		ok(send("POST", "patient/" + client, "{'uuid': '" + client + "', 'person': {'uuid': '" + client + "', 'gender': 'F', 'names': [{'uuid': '" + name
		        + "', 'preferred': true, 'givenName': 'Corrected', 'familyName': 'Up'}], 'attributes': [{'uuid': '" + one("select uuid from person_attribute where person_id = " + id)
		        + "', 'attributeType': '" + attribute + "', 'value': 'two'}]}}"));
		assertEquals("Corrected", one("select given_name from person_name where voided = false and person_id = " + id));
		assertEquals("two", one("select value from person_attribute where voided = false and person_id = " + id));
		ok(send("POST", "person/" + client, "{'preferredName': {'uuid': '" + name + "', 'givenName': 'Again', 'familyName': 'Up'}}"));
		assertEquals("Again", one("select given_name from person_name where voided = false and person_id = " + id));
		ok(send("POST", "patient/" + client + "/identifier", "{'identifier': 'QA-3', 'identifierType': " + ref("patient_identifier_type", 2, "'display': 'x'") + ", 'location': '" + uuid("location", 1) + "'}"));
		ok(send("POST", "relationship", "{'personA': " + ref("person", 9, "'display': 'x'") + ", 'personB': {'uuid': '" + client + "'}, 'relationshipType': " + ref("relationship_type", 1, "'display': 'x'") + "}"));
	}

	@Test public void aVisitStartsAndEndsAndOtherRecordsAreSaved() throws Exception {
		JsonNode visit = ok(send("POST", "visit", "{'patient': " + ref("person", 7, "'display': 'x'") + ", 'visitType': " + ref("visit_type", 1, "'display': 'x'") + ", 'location': "
		        + ref("location", 1, "'display': 'x'") + ", 'startDatetime': '2021-01-01', 'attributes': []}"));
		ok(send("POST", "visit/" + visit.get("uuid").asText(), "{'stopDatetime': '2021-01-02', 'location': '" + uuid("location", 2) + "'}"));
		assertEquals(1, count("select count(*) from visit where date_stopped is not null and location_id = 2 and uuid = '" + visit.get("uuid").asText() + "'"));
		JsonNode program = ok(send("POST", "programenrollment", "{'patient': '" + uuid("person", 7) + "', 'program': " + ref("program", 1, "'display': 'x'")
		        + ", 'dateEnrolled': '2021-01-01', 'location': " + ref("location", 1, "'display': 'x'") + ", 'states': []}"));
		ok(send("POST", "programenrollment/" + program.get("uuid").asText(), "{'dateCompleted': '2021-02-01'}"));
		ok(send("POST", "condition", "{'patient': '" + uuid("person", 7) + "', 'condition': {'coded': '" + uuid("concept", 5089) + "'}, 'clinicalStatus': 'ACTIVE', 'onsetDate': '2020-01-01'}"));
		assertEquals(1, count("select count(*) from conditions where patient_id = 7 and condition_coded = 5089"));
		ok(send("POST", "patient/" + uuid("person", 7) + "/allergy", "{'allergen': {'allergenType': 'DRUG', 'codedAllergen': " + ref("concept", 792, "'display': 'x'")
		        + "}, 'comment': 'QA', 'reactions': [{'reaction': " + ref("concept", 5497, "'display': 'x'") + "}]}"));
		assertEquals(1, count("select count(*) from allergy where comments = 'QA' and coded_allergen = 792"));
		ok(send("POST", "order", "{'type': 'testorder', 'action': 'NEW', 'patient': '" + uuid("person", 7) + "', 'concept': " + ref("concept", 5497, "'display': 'x'") + ", 'careSetting': "
		        + ref("care_setting", 1, "'display': 'x'") + ", 'encounter': " + ref("encounter", 3, "'display': 'x'") + ", 'orderer': " + ref("provider", 1, "'display': 'x'") + ", 'instructions': 'QA'}"));
		assertEquals(1, count("select count(*) from orders where instructions = 'QA' and concept_id = 5497"));
	}

	/** The form of other bodies, whose modules are not part of this build. */
	@Test public void theBodiesOfOtherModulesKeepTheirParts() throws Exception {
		same("visit-queue-entry", "{'visit': #, 'queueEntry': {'status': #, 'priority': #, 'queue': #, 'patient': #, 'startedAt': 'now', 'sortWeight': 1}}");
		same("queue-entry", "{'queue': #, 'visit': #, 'patient': '1', 'providerWaitingFor': #}");
		same("stockoperation", "{'sourceUuid': 'a', 'stockOperationItems': [{'uuid': 'b', 'id': 5, 'stockItemUuid': 'c', 'quantity': 4}]}");
		same("userrolescope", "{'role': 'a', 'locations': [{'uuid': 'b', 'locationUuid': 'c', 'enableDescendants': true}], 'operationTypes': [{'operationTypeUuid': 'd'}]}");
		same("bill", "{'cashPoint': '1', 'lineItems': [{'billableService': '1', 'item': #, 'quantity': 2, 'price': 3, 'status': 'PENDING'}], 'payments': [{'instanceType': '1', 'amount': 5, 'attributes': [{'attributeType': #, 'value': 'a'}]}]}");
		same("medicationdispense", "{'concept': #, 'dose': 1, 'doseUnits': #, 'quantityUnits': #, 'drugOrder': #, 'statusReason': #}");
		same("bedTagMap", "{'bed': #, 'bedTag': #}");
		same("cohort", "{'name': 'a', 'location': #, 'cohortMembers': [{'patient': #, 'startDate': 'now', 'attributes': [{'attributeType': #, 'value': 'a'}]}]}");
		same("billExemption", "{'name': 'a', 'concept': #, 'rules': [{'scriptType': 'GROOVY', 'script': 'a'}]}");
		same("cohortmember", "{'patient': '1', 'cohort': '2', 'startDate': 'now'}");
		same("patientprofile", "{'patient': {'person': {'names': [{'givenName': 'a'}], 'gender': 'F'}, 'identifiers': [{'identifier': 'a', 'identifierType': #}]}, 'relationships': [{'personB': #, 'relationshipType': #}], 'image': {'base64EncodedImage': 'a'}}");
		same("reportRequest", "{'status': 'REQUESTED', 'reportDefinition': {'parameterizable': #, 'parameterMappings': {'start.date': 'a', 'locationId': 5, 'location': #}}, 'renderingMode': {'argument': 'a', 'sortWeight': 1}}");
		same("user", "{'username': 'a', 'person': {'names': [{'givenName': 'a'}]}, 'roles': [#, '1'], 'userProperties': {'a.b': 'c', 'defaultLocationId': '5'}}");
		same("orderTemplate", "{'template': {'drug': {'uuid': 'a', 'display': 'b'}}, 'concept': #}");
		same("o3anything", "{'a': [#, {'b': #}], 'c': 1, 'd': null}");
	}

	/** Each # is an object with a uuid and more, and becomes a reference. All else stays as it was sent. */
	private static void same(String resource, String body) throws Exception {
		String json = body.replace('\'', '"');
		Object read = read(resource, json.replace("#", "{\"uuid\": \"1\", \"display\": \"x\", \"name\": \"changed\", \"retired\": true}"));
		Object expected = references(SimpleObject.parseJson(json.replace("#", "{\"#\": 1}")));
		assertEquals(resource, expected, read);
	}

	private static Object references(Object value) {
		if (value instanceof Map) {
			Map<String, Object> map = new LinkedHashMap<>();
			for (Map.Entry<?, ?> entry : ((Map<?, ?>) value).entrySet()) {
				if ("#".equals(entry.getKey())) { return new RestReferences.Reference("1"); }
				map.put((String) entry.getKey(), references(entry.getValue()));
			}
			return map;
		}
		if (!(value instanceof List)) { return value; }
		List<Object> all = new ArrayList<>();
		for (Object each : (List<?>) value) { all.add(references(each)); }
		return all;
	}

	private static Object read(String resource, String json) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest();
		request.setAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE, new HashMap<>(Collections.singletonMap("resource", resource)));
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
		try { return new RestReferences().afterBodyRead(SimpleObject.parseJson(json), null, null, null, null); }
		finally { RequestContextHolder.resetRequestAttributes(); }
	}

	@Test public void eachPartIsAskedForInTheDatabase() {
		int asked = 0;
		for (RestReferences.Part part : RestReferences.stored()) {
			if (part.entity.startsWith("org.openmrs.module.")) { continue; }
			session().createQuery("select x.uuid from " + part.entity + " x where x.uuid in (:uuids) and " + part.belongs).setParameterList("uuids", Arrays.asList("a", "b"))
			        .setParameter("owner", "c").list();
			asked++;
		}
		assertTrue(asked > 20);
	}

	/** One question for all stored answers, and little time for a large form. */
	@Test public void aLargeFormCostsLittle() throws Exception {
		StringBuilder body = new StringBuilder("{'obs': [");
		for (int i = 0; i < 2000; i++) { body.append(i == 0 ? "" : ",").append("{'concept': {'uuid': '").append(i).append("', 'display': 'x'}, 'value': {'uuid': 'a', 'names': []}}"); }
		String json = body.append("]}").toString().replace('\'', '"');
		read("encounter", json);
		long start = System.nanoTime();
		read("encounter", json);
		assertTrue((System.nanoTime() - start) / 1_000_000 < 1000);
	}

	@Test public void ourOwnEndpointsAndOtherClassesAreLeftAlone() throws Exception {
		RestReferences advice = new RestReferences();
		Method create = Arrays.stream(MainResourceController.class.getMethods()).filter(method -> "create".equals(method.getName())).findFirst().get();
		assertTrue(advice.supports(new MethodParameter(create, 1), SimpleObject.class, null));
		assertFalse(advice.supports(new MethodParameter(create, 0), String.class, null));
	}

	// --- helpers -----------------------------------------------------------------------------------------------------------

	private MockHttpServletResponse send(String method, String path, String body) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(dispatcher.getServletContext(), method, "/openmrs/ws/rest/v1/" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + path);
		request.setContentType("application/json");
		request.setContent(body.replace('\'', '"').getBytes(StandardCharsets.UTF_8));
		MockHttpServletResponse response = new MockHttpServletResponse();
		// A server has no transaction around the whole request, so what is open is written at the end of a change only.
		session().setHibernateFlushMode(FlushMode.MANUAL);
		try { dispatcher.service(request, response); }
		catch (ServletException refused) { response.setStatus(500); }
		finally { session().setHibernateFlushMode(FlushMode.AUTO); }
		// As at the end of a request: what was refused is not written.
		if (response.getStatus() < 300) { Context.flushSession(); }
		Context.clearSession();
		return response;
	}

	private static JsonNode ok(MockHttpServletResponse answer) throws Exception {
		assertTrue(answer.getStatus() + " " + answer.getContentAsString(), answer.getStatus() < 300);
		return MAPPER.readTree(answer.getContentAsString());
	}

	private static String ref(String table, int id, String more) { return ref(table, table, id, more); }

	private static String ref(String table, String named, int id, String more) { return "{'uuid': '" + uuid(named, id) + "', " + more + "}"; }

	private static String ref(String table, String key, String value, String more) { return "{'uuid': '" + uuid(table, key, value) + "', " + more + "}"; }

	private static String uuid(String table, int id) { return uuid(table, "users".equals(table) ? "user_id" : table + "_id", String.valueOf(id)); }

	private static String uuid(String table, String key, String value) {
		String uuid = (String) one("select uuid from " + table + " where " + key + " = " + value);
		assertNotNull(table + " " + value, uuid);
		return uuid;
	}

	private static int count(String sql) { return ((Number) one(sql)).intValue(); }

	private static Object one(String sql) { return session().createNativeQuery(sql).uniqueResult(); }

	private static void sql(String sql) { session().createNativeQuery(sql).executeUpdate(); }

	private static Session session() { return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession(); }
}
