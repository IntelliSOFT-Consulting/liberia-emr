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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.servlet.ServletException;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ClientSearches;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.servlet.DispatcherServlet;

/**
 * Lists of clinical records over REST name one patient, for each role of the content packages (LE-699). Each request goes
 * through the response filter and Spring's dispatcher to the controllers of the REST module.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class ClientListsTest extends BaseModuleContextSensitiveTest {
	private static final String TESTS = "52a447d3-a64a-11e3-9aeb-50e549534c5e";
	private static final String DRUGS = "131168f4-15f5-102d-96e4-000c29c2a5d7";
	/** As each page of the distribution asks, with the representation cut down. */
	private static final String LABORATORY = "order?orderTypes=" + TESTS + "&v=custom:(uuid,patient:(uuid,display),encounter:(uuid,display),orderType:(uuid))"
	        + "&fulfillerStatus=COMPLETED&excludeCanceledAndExpired=true&excludeDiscontinueOrders=true&activatedOnOrAfterDate=2020-01-01T00:00:00.000Z"
	        + "&activatedOnOrBeforeDate=2030-01-01T00:00:00.000Z";
	private static final String ACTIVE_VISITS = "visit?v=custom:(uuid,patient:(uuid),startDatetime,encounters:(encounterDatetime,obs:(uuid,concept:(uuid,display),value)))"
	        + "&includeParentLocations=true&includeInactive=false&totalCount=true&location=8d6c993e-c2cc-11de-8d13-0010c6dffd0f";
	private static final String QUEUE = "v=custom:(uuid,patient:(uuid),visit:(uuid,encounters:(uuid,display,diagnoses,encounterType,obs,voided)),priority)";
	/** Word for word. */
	private static final String ACTIVE_VISITS_WHOLE = "visit?v=custom:(uuid,patient:(uuid,identifiers:(identifier,uuid,identifierType:(name,uuid)),"
	        + "person:(age,display,gender,uuid,attributes:(value,attributeType:(uuid,display)))),visitType:(uuid,name,display),location:(uuid,name,display),"
	        + "startDatetime,stopDatetime,encounters:(encounterDatetime,obs:(uuid,concept:(uuid,display),value)))&includeParentLocations=true&includeInactive=false";
	private static final String QUEUE_WHOLE = "queue-entry?v=custom:(uuid,display,queue,status,patient:(uuid,display,person,identifiers:(uuid,display,identifier,"
	        + "identifierType)),visit:(uuid,display,startDatetime,encounters:(uuid,display,diagnoses,encounterDatetime,encounterType,obs,encounterProviders,voided),"
	        + "attributes:(uuid,display,value,attributeType)),priority,priorityComment,sortWeight,startedAt,endedAt,locationWaitingFor,queueComingFrom,"
	        + "providerWaitingFor,previousQueueEntry)&totalCount=true&isEnded=false";
	private static final String ADMISSIONS_WHOLE = "currentInpatientLocation=a&v=custom:(visit,patient:(uuid,identifiers:(uuid,display,identifier,identifierType),"
	        + "voided,person:(uuid,display,gender,age,birthdate,birthtime,preferredName,preferredAddress,dead,deathDate)),"
	        + "encounterAssigningToCurrentInpatientLocation:(encounterDatetime),currentInpatientRequest:(dispositionLocation,dispositionType,disposition:(uuid,display),"
	        + "dispositionEncounter:(uuid,display),dispositionObsGroup:(uuid,display),visit:(uuid),patient:(uuid)),"
	        + "firstAdmissionOrTransferEncounter:(encounterDatetime),currentInpatientLocation,)";
	private static final String WARD_REQUEST = "dispositionType=ADMIT&dispositionLocation=a&v=custom:(dispositionLocation,dispositionType,disposition,"
	        + "dispositionEncounter:full,patient:(uuid,identifiers,voided,person:(uuid,display,gender,age)),dispositionObsGroup,visit)";
	private static final String WARD = "currentInpatientLocation=a&v=custom:(visit,patient:(uuid),firstAdmissionOrTransferEncounter:(encounterDatetime))";
	private static final List<String> HOLD_LABORATORY = Arrays.asList("Lab Technician", "Midwife", "Physician Assistant", "Facility in-charge",
	    "Systems Administrator");
	private DispatcherServlet dispatcher;
	private String patient;
	private String other;
	private String encounter;

	@Before public void server() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		dispatcher = RestAddressesTest.dispatcher(applicationContext);
		patient = Context.getPatientService().getPatient(7).getUuid();
		other = Context.getPatientService().getPatient(2).getUuid();
		encounter = Context.getEncounterService().getEncounter(3).getUuid();
	}

	private List<String> everybody() {
		return Arrays.asList("obs", "obs?v=full", "obs?concept=c607c80f-1ea9-4da3-bb88-6276ce8868dd", "obs?q=a", "obs?patient=", "obs?patient=%20",
		    "obs?patient=" + patient + "," + other, "obs?patient=" + patient + "&patient=" + other, "obs?patient=&encounter=" + encounter,
		    "obs?encounter=" + encounter + "," + encounter, "obs?s=default&concept=a", "obs/", "OBS?concept=a", "obs/search/default",
		    "obs/search/default?concept=a", "encounter", "encounter?q=a", "encounter?visit=a", "encounter?patient=", "encounter?encounter=" + encounter,
		    "encounter/search/default?fromdate=2020-01-01", "order", "order?patient=", "order?orderTypes=" + DRUGS, "order?orderTypes=" + TESTS,
		    "order?patientUuid=" + patient, "order/search/default?orderTypes=" + TESTS, LABORATORY + "&accessionNumber=1",
		    LABORATORY.replace("&activatedOnOrAfterDate", "&other"), LABORATORY.replace(TESTS, DRUGS), LABORATORY.replace(TESTS, TESTS + "," + DRUGS),
		    LABORATORY.replace("encounter:(uuid,display)", "encounter:(uuid,obs:(uuid))"), LABORATORY.replace("encounter:(uuid,display)", "encounter"),
		    LABORATORY.replace("encounter:(uuid,display)", "encounter:full"), LABORATORY.replace("encounter:(uuid,display)", "encounter:(ocustom:bs)"),
		    "visit?v=full", "visit?includeInactive=false&v=full", "visit?v=custom:(encounters:(uuid))", "visit?includeInactive=true&v=custom:(encounters:(obs))",
		    "visit?includeInactive=false&v=custom:(encounters:(orders))", "visit?includeInactive=false&v=custom:(encounters)",
		    "visit?includeInactive=&v=custom:(nonVoidedEncounters:(uuid))", ACTIVE_VISITS.replace("=false", "=true"), ACTIVE_VISITS + "&includeInactive=true",
		    "queue-entry?" + QUEUE, "queue-entry?isEnded=true&" + QUEUE, "queue-entry?isEnded=&" + QUEUE, "queue-entry?isEnded=false&v=full",
		    "queue-entry?isEnded=false&v=custom:(visit:full)", "queue/a/entry", "queue/a/entry?v=full", "queue/a/entry?v=default",
		    "queue/a/entry?v=custom:(visit:full)", "queue-entry?isEnded=false&v=default", "visit?v=default", "visit?includeInactive=false&v=default",
		    "visit?includeInactive=false&v=FULL", "visit?includeInactive=false&v=custom:(uuid)&v=full", "visit?includeInactive=false&v=custom:(uuid,indication)",
		    active("uuid,encounterType:(uuid),ordersWithoutOrderGroups:(uuid,concept:(display))"), active("obs:(uuid,order:(uuid,concept:(display)))"),
		    active("obs:(uuid,order)"), active("obs:(concept:(uuid,display,names))"), active("obs"), active("obs:full"), active("orderGroups:(orders)"),
		    active("conditions:(uuid)"), active("ordersWithoutOrderGroups"), active("ordersWithoutOrdcustom:erGroups"), active("allergies"), active("diagnoses"),
		    "visit?includeInactive=false&v=custom:(nonVoidedEncounters:(encounterDatetime))", "visit?includeInactive=false&v=custom:(patient:(person:full))",
		    waiting("ordersWithoutOrderGroups:(uuid,concept:(display))"), waiting("obs:(uuid,order:(uuid))"), waiting("obs:full"), waiting("orderGroups"),
		    waiting("conditions"), "queue/a/entry?v=custom:(visit:(encounters:(conditions)))", "visit-queue-entry?v=custom:(visit:(encounters:(orderGroups)))",
		    "location?v=custom:(visit)", "location?v=custom:(a:(previousOrder))",
		    "location?v=custom:(uuid)&v=custom:(conditions)", LABORATORY.replace("encounter:(uuid,display)", "orderGroup:(orders)"),
		    LABORATORY.replace("encounter:(uuid,display)", "previousOrder:full"), "visit-queue-entry?isEnded=true&" + QUEUE,
		    "location?v=custom:(uuid,encounters:(obs))", "patient?q=a&patient=" + patient + "&v=custom:(uuid,obs)");
	}

	/** The encounters of the active visits, with these properties. */
	private static String active(String properties) { return "visit?includeInactive=false&v=custom:(uuid,encounters:(" + properties + "))"; }

	private static String waiting(String properties) { return "queue-entry?isEnded=false&v=custom:(visit:(encounters:(" + properties + ")))"; }

	private List<String> onePatient() {
		return Arrays.asList("obs?patient=" + patient, "obs?patient=" + patient + "&concept=c607c80f-1ea9-4da3-bb88-6276ce8868dd&v=full", "obs?encounter=" + encounter,
		    "obs/search/default?patient=" + patient, "encounter?patient=" + patient + "&v=full", "encounter?s=default&patient=" + patient, "order?patient=" + patient,
		    "order?patient=" + patient + "&orderTypes=" + DRUGS, "visit?patient=" + patient + "&v=full", "visit?patient=" + patient + "&v=custom:(encounters:(obs,orders:full))",
		    "encounter/" + encounter + "?v=custom:(uuid,obs,orders,diagnoses)", "visit/a?v=full", "patient/" + patient + "?v=custom:(uuid,allergyStatus)", "patient/" + patient + "/allergy?v=full",
		    "queue-entry?patient=" + patient + "&" + QUEUE);
	}

	private static List<String> ofPages() {
		return Arrays.asList(ACTIVE_VISITS, "visit?includeInactive=true&v=custom:(uuid,startDatetime,stopDatetime)&fromStartDate=2020-01-01",
		    "visit?includeInactive=false&v=custom:(uuid,patient:(uuid,person:(age)),visitType:(uuid),startDatetime)", "visit?includeInactive=false",
		    "queue-entry?isEnded=false&queue=a&" + QUEUE, "queue-entry?queue=a", "queue/a/entry?" + QUEUE, "queue/a/entry?v=ref",
		    ACTIVE_VISITS_WHOLE, QUEUE_WHOLE, "visit?v=ref", "visit", "queue-entry?isEnded=true&v=custom:(uuid,visit:(uuid,startDatetime))", "visit-queue-entry?" + QUEUE, "patient?q=a&v=full", "location?v=full",
		    "encountertype?v=default", "order/a?v=custom:(uuid,encounter:full)");
	}

	@Test public void everyShippedRoleNamesOnePatient() throws Exception {
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			for (String address : everybody()) {
				for (String method : new String[] { "GET", "HEAD" }) { assertRefused(role.getKey(), method, address); }
				if (address.contains("/search/")) { assertRefused(role.getKey(), "POST", address); }
			}
			for (String address : onePatient()) { assertFalse(role.getKey() + " " + address, refused(send("GET", address))); }
			for (String address : ofPages()) { assertFalse(role.getKey() + " " + address, refused(send("GET", address))); }
			assertEquals(role.getKey(), !HOLD_LABORATORY.contains(role.getKey()), refused(send("GET", LABORATORY)));
			assertFalse("not a search", refused(send("POST", "obs")));
		}
	}

	/** Also through the whole server: the roles that read results of a patient still do, and the laboratory its list. */
	@Test public void whatIsAllowedIsAnswered() throws Exception {
		for (String role : new String[] { "Nurse", "Midwife", "Clinician", "Lab Technician", "Physician Assistant", "Facility in-charge" }) {
			ShippedRoles.signIn(role, ShippedRoles.all().get(role));
			for (String address : new String[] { "obs?patient=" + patient, "obs/search/default?patient=" + patient, "encounter?patient=" + patient,
			        "order?patient=" + patient, "visit?patient=" + patient, ACTIVE_VISITS }) {
				MockHttpServletResponse answer = send("GET", address);
				assertEquals(role + " " + address + " " + answer.getContentAsString(), 200, answer.getStatus());
			}
		}
		ShippedRoles.signIn("Lab Technician", ShippedRoles.all().get("Lab Technician"));
		assertEquals(200, send("GET", LABORATORY).getStatus());
	}

	/** The response filter refuses a role without Get Allergies before this, with a message of its own (LE-697, LE-703). */
	@Test public void aListDoesNotShowTheAllergiesOfEveryPatient() throws Exception {
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			for (String address : new String[] { "patient?q=a&v=custom:(uuid,allergyStatus)", "patient?q=a&v=custom:(uuid,allergyStacustom:tus)",
			        "patient/search/default?v=custom:(allergyStatus)", "patient?v=custom:(allergyStatus:ref)", "patient?q=a&v=custom:(uuid)&v=custom:(allergyStatus)",
			        "location?v=custom:(patient:(allergies))" }) {
				if (role.getValue().contains(PrivilegeConstants.GET_ALLERGIES)) { assertRefused(role.getKey(), "GET", address); }
				else { assertEquals(role.getKey() + address, 403, send("GET", address).getStatus()); }
			}
		}
	}

	/** The modules that serve these are not on the class path. */
	@Test public void theResourcesOfOtherModules() throws Exception {
		String diagnoses = "/rest/**/emrapi/patientdiagnoses";
		String encounters = "/rest/**/emrapi/encounter";
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			String name = role.getKey();
			ShippedRoles.signIn(name, role.getValue());
			for (String query : new String[] { "", "patient=", "patient=a,b" }) {
				assertTrue(name, lists(diagnoses, query));
				assertTrue(name, lists("/rest/**/emrapi/patientuniquediagnoses", query));
			}
			for (String query : new String[] { "", "patientUuid=", "patientUuid=%20", "patient=a" }) {
				assertTrue(name, lists(encounters, query));
				assertTrue(name, lists(encounters + "/active", query));
			}
			assertFalse(name, lists(diagnoses, "patient=a&fromDate=2020-01-01") || lists(encounters, "patientUuid=a&includeAll=false"));
			assertFalse(name, lists(encounters + "/{uuid}", "") || lists("/rest/**/emrapi/patient/{patientUuid}/visit", "v=custom:(encounters:(obs))"));
			boolean wards = role.getValue().contains("Get Admission Locations") || role.getValue().contains("Get Beds");
			String requests = "/rest/**/emrapi/inpatient/request";
			String admissions = "/rest/**/emrapi/inpatient/admission";
			assertEquals(name, !wards, lists(requests, WARD_REQUEST));
			assertEquals(name, !wards, lists(admissions, WARD));
			assertEquals(name, !wards, lists(admissions, ADMISSIONS_WHOLE));
			for (String more : new String[] { "", "v=full", "v=default", "v=custom:(visit:full)", "v=custom:(visit:(encounters:(obs)))",
			        "v=custom:(firstAdmissionOrTransferEncounter:(ordersWithoutOrderGroups))", "v=custom:(currentInpatientRequest:(dispositionEncounter:full))" }) {
				assertTrue(name + more, lists(admissions, more));
			}
			for (String more : new String[] { "", "v=full", "v=custom:(visit:(encounters))", "v=custom:(dispositionEncounter:(obs:(order)))" }) {
				assertTrue(name + more, lists(requests, more));
			}
			assertEquals(name, !wards, lists(admissions, WARD + "&patients=a&patients=b"));
			assertFalse(name, lists(requests, "patients=a") || lists(admissions, "patients=a"));
			assertTrue(name, lists(admissions, WARD + "&includeDischarged=true") && lists(admissions, "v=custom:(firstAdmissionOrTransferEncounter:full)"));
			assertTrue(name, lists("/rest/v1/billing/bill", "v=custom:(visit:(encounters:(obs)))"));
			assertTrue(name, lists("/rest/v1/billing/bill", "v=custom:(uuid,lineItems:(order:(uuid,concept:(display))))"));
			assertFalse(name, lists("/rest/v1/billing/bill", "v=full") || lists("/rest/v1/bed", "v=full"));
		}
		for (String role : new String[] { "Nurse", "Midwife", "Clinician", "Registrar" }) {
			assertTrue(role, ShippedRoles.all().get(role).contains("Get Admission Locations"));
		}
	}

	@Test public void thePrivilegeAndAnAdministratorAreNotLimited() throws Exception {
		Set<String> privileges = new TreeSet<>(ShippedRoles.all().get("Clinician"));
		privileges.addAll(Arrays.asList(ClientSearches.ALL_PATIENTS, PrivilegeConstants.GET_PERSONS));
		ShippedRoles.signIn("Analyst", privileges);
		for (String address : everybody()) { assertFalse(address, refused(send("GET", address))); }
		MockHttpServletResponse all = send("GET", "obs?q=");
		assertEquals(all.getContentAsString(), 200, all.getStatus());
		privileges.remove(ClientSearches.ALL_PATIENTS);
		ShippedRoles.signIn("Analyst", privileges);
		assertRefused("without it", "GET", "obs?q=");
		ShippedRoles.signIn("Analyst", Collections.singleton(ClientSearches.ALL_PATIENTS));
		MockHttpServletResponse none = send("GET", "encounter?q=a");
		assertTrue("it reads nothing by itself", none.getStatus() >= 400 || json(none).get("results").size() == 0);
		Context.authenticate("admin", "test");
		for (String address : everybody()) { assertFalse(address, refused(send("GET", address))); }
	}

	private boolean lists(String pattern, String query) throws Exception {
		return ClientLists.refused(request("GET", "a?" + query), pattern, pattern);
	}

	private void assertRefused(String label, String method, String address) throws Exception {
		MockHttpServletResponse answer = send(method, address);
		assertEquals(label + " " + method + " " + address, 403, answer.getStatus());
		// An answer to HEAD has no body.
		// Without Get Allergies the response filter refuses a request that names them first (LE-697).
		assertTrue(label + " " + address + answer.getContentAsString(), "HEAD".equals(method) || refused(answer)
		        || (address.contains("allergies") && answer.getStatus() == 403));
	}

	private static boolean refused(MockHttpServletResponse answer) throws Exception {
		return answer.getStatus() == 403 && json(answer).at("/error/message").asText().contains(ClientSearches.MESSAGE);
	}

	private static JsonNode json(MockHttpServletResponse answer) throws Exception { return new ObjectMapper().readTree(answer.getContentAsString()); }

	private MockHttpServletRequest request(String method, String written) {
		String[] parts = written.split("\\?", 2);
		MockHttpServletRequest request = new MockHttpServletRequest(dispatcher.getServletContext(), method, "/openmrs/ws/rest/v1/" + parts[0]);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + parts[0]);
		if (parts.length == 1 || parts[1].isEmpty()) { return request; }
		request.setQueryString(parts[1]);
		for (String parameter : parts[1].split("&")) {
			String[] pair = parameter.split("=", 2);
			request.addParameter(pair[0], pair.length == 1 ? "" : pair[1].replace("%20", " "));
		}
		return request;
	}

	private MockHttpServletResponse send(String method, String address) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		try { new ClinicalResponseFilter().doFilter(request(method, address), response, (req, res) -> dispatcher.service(req, res)); }
		catch (ServletException e) { response.setStatus(500); }
		return response;
	}
}
