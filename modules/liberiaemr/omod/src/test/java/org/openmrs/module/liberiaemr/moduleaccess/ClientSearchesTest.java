/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.web.moduleaccess.ClinicalResponseFilter;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * FHIR searches name one patient (LE-699). The FHIR module is not on the class path, so the DAOs and the parameters here
 * have the methods of those of fhir2 4.2.0, and each search goes through the response filter.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class ClientSearchesTest extends BaseModuleContextSensitiveTest {
	private static final String PATIENT = "patient.reference.search.handler";
	private static final String ENCOUNTER = "encounter.reference.search.handler";
	private static final String COMMON = "common.search.handler";
	private static final String REVERSE = "_revinclude.search.handler";
	private static final String[] PHARMACY = { "Pharmacist", "Nurse", "Midwife", "Physician Assistant", "Facility in-charge", "Systems Administrator" };

	@Before public void seed() { ShippedRoles.seedAuthenticated(); }

	@Test public void everyShippedRoleNamesOnePatient() throws Exception {
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			for (String resource : ClientSearches.RECORDS) {
				String label = role.getKey() + " " + resource;
				for (String method : new String[] { "GET", "POST" }) {
					for (Search all : everybody()) { assertRefused(label + all, ask(method, resource, all)); }
				}
				for (Search one : onePatient()) { assertEquals(label + one, 200, ask("GET", resource, one).getStatus()); }
			}
		}
	}

	@Test public void aSearchForAllergiesNamesOnePatientToo() throws Exception {
		assertTrue(ClientSearches.RECORDS.contains("AllergyIntolerance"));
		SearchDao patients = dao("Patient");
		SearchDao allergies = dao("AllergyIntolerance");
		Search one = new Search().with(PATIENT, null, all(reference("a")));
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			assertRefused(role.getKey(), ask("GET", "AllergyIntolerance", new Search()));
			assertRefused(role.getKey(), run("GET", () -> { patients.getSearchResults(new Search()); allergies.getSearchResults(one); }));
			assertEquals(role.getKey(), 200, ask("GET", "AllergyIntolerance", one).getStatus());
		}
		ClientSearches.decided("AllergyIntolerance", false);
		try {
			assertRefused("not advised", at("GET AllergyIntolerance?patient=a"));
			assertEquals(200, at("GET AllergyIntolerance/a").getStatus());
		}
		finally { ClientSearches.decided("AllergyIntolerance", true); }
	}

	private static List<Search> everybody() {
		return Arrays.asList(new Search(), new Search().with("coded.search.handler", null, all(token("5089"))),
		    new Search().with(PATIENT, null, all(reference("a"), reference("b"))), new Search().with(PATIENT, null, all(reference(""))),
		    new Search().with(PATIENT, null, all(reference(" "))), new Search().with(PATIENT, null, all()),
		    new Search().with(PATIENT, null, all(new Reference("identifier", "a", null))), new Search().with(PATIENT, null, all(new Reference("name", "a", null))),
		    new Search().with(PATIENT, null, all(new Reference(null, "a", true))), new Search().with(PATIENT, null, all(new Reference(null, null, false))),
		    new Search().with(ENCOUNTER, null, all(reference("a"), reference("b"))), new Search().with(ENCOUNTER, null, all(new Reference("type", "a", null))),
		    new Search().with(COMMON, "_id.property", all(token("a"), token("b"))), new Search().with(COMMON, "_id.property", all(new Token("a", "NOT"))),
		    new Search().with(COMMON, "_lastUpdated.property", "a day"), new Search().with("location.reference.search.handler", null, all(reference("a"))));
	}

	private static List<Search> onePatient() {
		Values also = all(reference("a"), reference("b"));
		also.values.add(new Values(reference("a")));
		return Arrays.asList(new Search().with(PATIENT, null, all(reference("a"))), new Search().with(PATIENT, null, all(new Reference("", "a", null))),
		    new Search().with(ENCOUNTER, null, all(reference("a"))), new Search().with(COMMON, "_id.property", all(token("a"))),
		    new Search().with(PATIENT, null, also));
	}

	@Test public void thePharmacyKeepsItsWorkList() throws Exception {
		Search[] lists = { worklist(), worklist().with(COMMON, "_lastUpdated.property", "a day"),
		        worklist().with(PATIENT, null, all(new Reference("name", "a", null))), worklist().with(PATIENT, null, all(new Reference("identifier", "1", null))) };
		Search[] others = { worklist().with("coded.search.handler", null, all(token("88"))), worklist().with(PATIENT, null, all(new Reference("given", "a", null))),
		        worklist().with(PATIENT, null, all(reference("a"), reference("b"))), worklist().with(COMMON, "_id.property", all(token("a"), token("b"))),
		        worklist().with("_include.search.handler", null, Collections.singleton(new Include("MedicationRequest:encounter"))),
		        new Search().with(REVERSE, null, Collections.singleton(new Include("MedicationDispense:patient"))) };
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			boolean pharmacy = Arrays.asList(PHARMACY).contains(role.getKey());
			for (Search list : lists) {
				if (pharmacy) { assertEquals(role.getKey() + list, 200, ask("GET", "MedicationRequest", list).getStatus()); }
				else { assertRefused(role.getKey() + list, ask("GET", "MedicationRequest", list)); }
				assertRefused(role.getKey(), ask("GET", "MedicationDispense", list));
			}
			for (Search other : others) { assertRefused(role.getKey() + other, ask("GET", "MedicationRequest", other)); }
		}
	}

	/** One search names the patient, and the records that it includes are of the same patient. */
	@Test public void whatASearchIncludesFollowsTheSearch() throws Exception {
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		Search one = new Search().with(PATIENT, null, all(reference("a")));
		Search included = new Search().with(ENCOUNTER, null, all(reference("x"), reference("y")));
		SearchDao encounters = dao("Encounter");
		SearchDao observations = dao("Observation");
		SearchDao patients = dao("Patient");
		assertEquals(200, run("GET", () -> { encounters.getSearchResultsCount(one); encounters.getSearchResults(one); observations.getSearchResults(included); }).getStatus());
		assertRefused("the other way round", run("GET", () -> { observations.getSearchResults(included); encounters.getSearchResults(one); }));
		assertEquals("patients are not limited", 200, run("GET", () -> patients.getSearchResults(new Search())).getStatus());
		assertRefused("a page with one patient", run("GET", () -> { patients.getSearchResults(new Search()); observations.getSearchResults(one); }));
		Search named = new Search().with(COMMON, "_id.property", all(token("a")));
		assertEquals(200, run("GET", () -> { patients.getSearchResults(named); observations.getSearchResults(one); encounters.getSearchResults(one); }).getStatus());
		assertEquals("one record", 200, run("GET", () -> { encounters.get("a"); encounters.get("b"); encounters.get(Collections.singletonList("a")); }).getStatus());
		assertRefused("records that others name", run("GET", () -> encounters.get(Arrays.asList("a", "b"))));
	}

	@Test public void thePrivilegeAnAdministratorAndTheServerItselfAreNotLimited() throws Exception {
		Set<String> privileges = new TreeSet<>(ShippedRoles.all().get("Clinician"));
		for (Set<String> role : ShippedRoles.all().values()) { assertFalse(role.contains(ClientSearches.ALL_PATIENTS)); }
		privileges.add(ClientSearches.ALL_PATIENTS);
		ShippedRoles.signIn("Clinician", privileges);
		assertEquals(200, ask("GET", "Observation", new Search()).getStatus());
		Context.authenticate("admin", "test");
		assertEquals(200, ask("GET", "Observation", new Search()).getStatus());
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		dao("Observation").getSearchResults(new Search());
		assertFalse(ClientSearches.refused());
		Context.addProxyPrivilege(ClientSearches.ALL_PATIENTS);
		try { assertRefused("a temporary privilege", ask("GET", "Observation", new Search())); }
		finally { Context.removeProxyPrivilege(ClientSearches.ALL_PATIENTS); }
	}

	@Test public void parametersThatCannotBeReadEndTheSearch() throws Exception {
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		MockHttpServletRequest request = request("GET");
		SearchDao dao = dao("Observation");
		try {
			new ClinicalResponseFilter().doFilter(request, new MockHttpServletResponse(), (req, res) -> dao.getSearchResults(new Search().with(PATIENT, null, "other")));
			throw new AssertionError("answered");
		}
		catch (IllegalStateException e) { assertTrue(e.getMessage(), e.getMessage().contains("getValuesAsQueryTokens")); }
		assertFalse("left behind", ClientSearches.refused());
		assertFalse(ClientSearches.advise(Arrays.asList(dao, new Object()), "Observation"));
		assertFalse(ClientSearches.advise(null, "Observation"));
	}

	/** A DAO that could not be advised when the module started. */
	@Test public void theSearchesOfADaoThatIsNotAdvisedAreRefused() throws Exception {
		String[] open = { "GET Patient?name=a", "POST Patient/_search", "GET Patient/a", "GET Observation/a", "PUT Observation/a", "POST Observation", "GET Location",
		        "GET Encounter?patient=a", "GET metadata" };
		String[] closed = { "GET Observation?patient=a", "GET Observation/?code=a", "HEAD Observation", "GET Observation/_search", "POST Observation/_search",
		        "GET Observation/$lastn?patient=a", "GET Immunization?patient=a", "GET %4fbservation", "GET Observation;a=b", "GET Patient/a/$everything",
		        "GET Patient?_revinclude=Observation:patient", "GET Encounter?patient=a&_revinclude:iterate=Observation:encounter", "GET ?_getpages=a" };
		ClientSearches.decided("Observation", ClientSearches.advise(Collections.singletonList(new Object()), "Observation"));
		try {
			for (String role : new String[] { "Physician Assistant", "Facility in-charge", "Nurse", "Clinician" }) {
				ShippedRoles.signIn(role, ShippedRoles.all().get(role));
				for (String address : open) { assertEquals(role + address, 200, at(address).getStatus()); }
				for (String address : closed) { assertRefused(role + address, at(address)); }
			}
			ClientSearches.decided("Visit", false);
			ClientSearches.decided("Diagnosis", false);
			ClientSearches.decided("ServiceRequest", false);
			for (String address : new String[] { "GET Encounter?patient=a", "GET Condition?patient=a", "GET ServiceRequest", "GET ProcedureRequest" }) {
				assertRefused(address, at(address));
			}
			Context.authenticate("admin", "test");
			assertEquals(200, at(closed[0]).getStatus());
		}
		finally { for (String resource : ClientSearches.RECORDS) { ClientSearches.decided(resource, true); } }
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		assertEquals("after a restart that advised it", 200, at(closed[0]).getStatus());
	}

	private static MockHttpServletResponse at(String written) throws Exception {
		String[] address = written.split("[ ?]");
		MockHttpServletRequest request = new MockHttpServletRequest(address[0], "/openmrs/ws/fhir2/R4/" + address[1]);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/fhir2/R4/" + address[1].replace("%4f", "O").replaceAll(";.*", ""));
		if (address.length > 2) { for (String parameter : address[2].split("&")) { request.addParameter(parameter.split("=")[0], parameter.split("=")[1]); } }
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> res.getWriter().write("{}"));
		return response;
	}

	// --- FHIR, as far as this needs it ------------------------------------------------------------

	private static MockHttpServletResponse ask(String method, String resource, Search search) throws Exception {
		SearchDao dao = dao(resource);
		return run(method, () -> dao.getSearchResultsCount(search));
	}

	/** FHIR answers any error of a DAO as its own. */
	private static MockHttpServletResponse run(String method, Runnable searches) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request(method), response, (req, res) -> {
			try {
				searches.run();
				res.getWriter().write("{\"resourceType\":\"Bundle\",\"total\":0}");
			}
			catch (RuntimeException e) {
				((javax.servlet.http.HttpServletResponse) res).setStatus(500);
				res.getWriter().write("{\"resourceType\":\"OperationOutcome\"}");
			}
		});
		return response;
	}

	private static MockHttpServletRequest request(String method) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs/ws/fhir2/R4/Observation");
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/fhir2/R4/Observation");
		return request;
	}

	private static void assertRefused(String label, MockHttpServletResponse response) throws Exception {
		assertEquals(label, 403, response.getStatus());
		assertEquals(label, ClientSearches.MESSAGE, new ObjectMapper().readTree(response.getContentAsString()).at("/issue/0/diagnostics").asText());
	}

	private static SearchDao dao(String resource) {
		ProxyFactory proxies = new ProxyFactory();
		proxies.setInterfaces(SearchDao.class);
		proxies.setTarget(new Empty());
		SearchDao dao = (SearchDao) proxies.getProxy();
		assertTrue(ClientSearches.advise(Collections.singletonList(dao), resource));
		return dao;
	}

	public interface SearchDao {
		Object get(String uuid);
		List<?> get(Collection<String> uuids);
		List<?> getSearchResults(Search search);
		int getSearchResultsCount(Search search);
	}

	public static class Empty implements SearchDao {
		@Override public Object get(String uuid) { return null; }
		@Override public List<?> get(Collection<String> uuids) { return new ArrayList<>(); }
		@Override public List<?> getSearchResults(Search search) { return new ArrayList<>(); }
		@Override public int getSearchResultsCount(Search search) { return 0; }
	}

	private static Search worklist() { return new Search().with(REVERSE, null, Collections.singleton(new Include("MedicationDispense:prescription"))); }

	private static Reference reference(String id) { return new Reference(null, id, null); }

	private static Token token(String value) { return new Token(value, null); }

	/** One condition with these values. */
	private static Values all(Object... values) { return new Values(new Values(values)); }

	public static class Search {
		private final Map<String, List<Parameter>> parameters = new LinkedHashMap<>();
		Search() { parameters.put("_exactTotal", new ArrayList<>(Collections.singletonList(new Parameter(null, false)))); }
		Search with(String key, String property, Object value) {
			parameters.computeIfAbsent(key, any -> new ArrayList<>()).add(new Parameter(property, value));
			return this;
		}
		public Set<Map.Entry<String, List<Parameter>>> getParameters() { return parameters.entrySet(); }
		@Override public String toString() { return " " + parameters; }
	}

	public static class Parameter {
		private final String property;
		private final Object value;
		Parameter(String property, Object value) { this.property = property; this.value = value; }
		public String getPropertyName() { return property; }
		public Object getParam() { return value; }
		@Override public String toString() { return property + "=" + value; }
	}

	public static class Values {
		private final List<Object> values;
		Values(Object... values) { this.values = new ArrayList<>(Arrays.asList(values)); }
		public List<Object> getValuesAsQueryTokens() { return values; }
		@Override public String toString() { return values.toString(); }
	}

	public static class Reference {
		private final String chain;
		private final String id;
		private final Boolean missing;
		Reference(String chain, String id, Boolean missing) { this.chain = chain; this.id = id; this.missing = missing; }
		public String getChain() { return chain; }
		public String getIdPart() { return id; }
		public Boolean getMissing() { return missing; }
		@Override public String toString() { return chain + "." + id + ":" + missing; }
	}

	public static class Token {
		private final String value;
		private final String modifier;
		Token(String value, String modifier) { this.value = value; this.modifier = modifier; }
		public String getValue() { return value; }
		public Object getModifier() { return modifier; }
		public Boolean getMissing() { return null; }
		@Override public String toString() { return value + ":" + modifier; }
	}

	public static class Include {
		private final String value;
		Include(String value) { this.value = value; }
		public String getValue() { return value; }
		@Override public String toString() { return value; }
	}
}
