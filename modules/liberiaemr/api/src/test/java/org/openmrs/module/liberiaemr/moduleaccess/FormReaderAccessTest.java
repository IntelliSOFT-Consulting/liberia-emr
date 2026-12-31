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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.MethodBeforeAdvice;
import org.springframework.aop.framework.ProxyFactory;

/**
 * What the roles that open forms without Get Encounters read (LE-662, LE-645), with the privileges of the real
 * role CSV: the encounters of their modules and the answers in them, and nothing else. The Physician Assistant
 * reads Triage and Vitals observations as well.
 */
public class FormReaderAccessTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String CONSULTATION = "Manage General Consultation";
	/** One encounter of each kind, with one answer. "ward" belongs to no module. */
	private static final String[] TYPES = { "anc-initial", "hiv-care-visit", "srh-visit", "tb-screening", "mch-pnc",
	        "mch-family-planning", "cancer-screening", "vitals", "triage", "ward" };
	private final Map<String, Encounter> stored = new LinkedHashMap<>();
	private Map<String, String[]> rows;
	private Patient patient;

	@Before public void records() throws Exception {
		ModuleAccessInstaller.install();
		rows = ModuleEntitlementsTest.roles();
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		patient = Context.getPatientService().getPatient(2);
		for (String name : TYPES) {
			EncounterType type = new EncounterType("reader " + name, name);
			if (!"ward".equals(name)) { type.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid")); }
			// As in encountertypes-hiv-national.csv and encountertypes-srh-opd-ipd.csv.
			if (name.startsWith("hiv") || name.startsWith("srh")) { type.setViewPrivilege(privilege(CONSULTATION)); }
			Encounter encounter = new Encounter();
			encounter.setPatient(patient);
			encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
			encounter.setEncounterDatetime(new Date());
			encounter.setLocation(Context.getLocationService().getLocation(1));
			encounter.addObs(answer());
			stored.put(name, Context.getEncounterService().saveEncounter(encounter));
		}
		Context.flushSession();
	}

	@After public void release() { ModuleAccessGuard.releaseHeld(); }

	@Test public void thePhysicianAssistantReadsTheAnswersOfItsModulesAndTheVitals() throws Exception {
		as("Physician Assistant");
		assertEquals(names("anc-initial", "hiv-care-visit", "srh-visit", "tb-screening"), encountersRead());
		assertEquals(names("anc-initial", "hiv-care-visit", "srh-visit", "tb-screening", "vitals", "triage"), answersRead());
	}

	@Test public void theFacilityInChargeReadsTheAnswersOfItsModulesAndNoVitals() throws Exception {
		as("Facility in-charge");
		Set<String> modules = names("anc-initial", "hiv-care-visit", "srh-visit", "tb-screening", "mch-pnc", "mch-family-planning",
		    "cancer-screening");
		assertEquals(modules, encountersRead());
		assertEquals(modules, answersRead());
	}

	/** Reading observations does not open the records of a module that the role does not hold. */
	@Test public void withoutGeneralConsultationNeitherHivNorSrhAnswersAreRead() throws Exception {
		as("Physician Assistant", CONSULTATION);
		assertTrue(Context.hasPrivilege(PrivilegeConstants.GET_OBS));
		assertEquals(names("anc-initial", "tb-screening"), encountersRead());
		assertEquals(names("anc-initial", "tb-screening", "vitals", "triage"), answersRead());
		Search all = new Search();
		assertEquals(names("anc-initial", "tb-screening", "vitals", "triage"),
		    names(observations(answers()).getSearchResults(all)));
	}

	@Test public void theOrdinaryHoldersReadWhatTheyReadBefore() throws Exception {
		as("Nurse");
		assertEquals(names(TYPES), answersRead());
		as("Midwife");
		assertEquals(names("anc-initial", "tb-screening", "mch-pnc", "mch-family-planning", "cancer-screening", "vitals", "triage", "ward"),
		    answersRead());
		as("Pharmacist");
		assertEquals(names("tb-screening"), answersRead());
	}

	@Test public void onlyARoleThatOpensFormsReceivesThePrivilegesToRenderAnswersAndOnlyWhereTheyAreDecided() throws Exception {
		String[] rendered = { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES,
		        PrivilegeConstants.GET_ORDERS };
		for (String role : new String[] { "Physician Assistant", "Facility in-charge" }) {
			as(role);
			ModuleAccessGuard.holdReadsWithAnswers();
			Context.getVisitService().getVisitsByPatient(patient);
			for (String name : rendered) { assertTrue(role + " " + name, Context.hasPrivilege(name)); }
			ModuleAccessGuard.releaseHeld();
			for (String name : rendered) { assertEquals(role + " " + name, ModulePrivileges.own(name), Context.hasPrivilege(name)); }
			// A response whose nested records are not all decided, and a call outside a response.
			ModuleAccessGuard.holdReads();
			Context.getVisitService().getVisitsByPatient(patient);
			assertFalse(role, Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
			ModuleAccessGuard.releaseHeld();
			Context.getVisitService().getVisitsByPatient(patient);
			assertFalse(role, Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
		}
		for (String role : new String[] { "Pharmacist", "Lab Technician", "Systems Administrator" }) {
			as(role);
			ModuleAccessGuard.holdReadsWithAnswers();
			Context.getVisitService().getVisitsByPatient(patient);
			Context.getEncounterService().getEncountersByPatient(patient);
			assertEquals(role, "Lab Technician".equals(role), Context.hasPrivilege(PrivilegeConstants.GET_OBS));
			ModuleAccessGuard.releaseHeld();
		}
	}

	@Test public void aFhirSearchCountsAndPagesOnlyWhatTheRoleReads() throws Exception {
		List<Obs> answers = answers();
		List<Encounter> encounters = new ArrayList<>(stored.values());
		as("Physician Assistant");
		Search search = new Search();
		assertEquals(6, observations(answers).getSearchResultsCount(search));
		search.from = 4;
		search.to = 100;
		assertEquals(names("vitals", "triage"), names(observations(answers).getSearchResults(search)));
		assertEquals("the page asked for is put back", "4-100", search.from + "-" + search.to);
		assertEquals(4, encounterSearch(encounters).getSearchResultsCount(new Search()));
		assertFalse("the privilege does not outlive the search", Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
		List<?> hidden = Collections.singletonList(answers.get(5));
		assertEquals("a search for one hidden answer finds none", 0, observations(hidden).getSearchResultsCount(new Search()));
		assertNull(observations(hidden).get("any"));
		assertEquals(answers.get(0), observations(answers).get("any"));

		as("Facility in-charge");
		assertEquals(7, encounterSearch(encounters).getSearchResultsCount(new Search()));
		refused(() -> observations(answers).getSearchResultsCount(new Search()));
	}

	@Test public void aFhirSearchIsUnchangedForTheOtherRoles() throws Exception {
		List<Obs> answers = answers();
		as("Nurse");
		assertEquals(TYPES.length, observations(answers).getSearchResultsCount(new Search()));
		assertEquals(TYPES.length, records(null, PrivilegeConstants.GET_OBS, answers).getSearchResultsCount(new Search()));
		as("Pharmacist");
		refused(() -> observations(answers).getSearchResultsCount(new Search()));
		as("Systems Administrator");
		refused(() -> encounterSearch(new ArrayList<>(stored.values())).getSearchResultsCount(new Search()));
		refused(() -> observations(answers).getSearchResults(new Search()));
	}

	/** A diagnostic report repeats results. These roles did not read one before. */
	@Test public void aDiagnosticReportStaysClosedToThePhysicianAssistant() throws Exception {
		List<Obs> answers = answers();
		as("Physician Assistant");
		refused(() -> records(null, PrivilegeConstants.GET_OBS, answers).getSearchResults(new Search()));
	}

	@Test public void aSearchOverEverybodyIsRefusedBeforeItIsLoaded() throws Exception {
		as("Physician Assistant");
		RecordDao dao = observations(Collections.nCopies(FhirReadableRecords.MOST + 1, null));
		try {
			dao.getSearchResultsCount(new Search());
			fail("too many");
		}
		catch (APIException e) { assertTrue(e.getMessage(), e.getMessage().contains("too many records")); }
	}

	/** FHIR counts a search, then asks for a page of it. */
	@Test public void aSearchIsRunOnceForItsTotalAndItsPage() throws Exception {
		List<Obs> answers = answers();
		as("Physician Assistant");
		RecordDao dao = observations(answers);
		Search search = new Search();
		ModuleAccessGuard.holdReads();
		assertEquals(6, dao.getSearchResultsCount(search));
		assertEquals(6, dao.getSearchResults(search).size());
		assertEquals("1-1", search.counted + "-" + search.listed);
		assertEquals("another search is another run", 6, dao.getSearchResultsCount(new Search()));
		ModuleAccessGuard.releaseHeld();
		assertEquals(6, dao.getSearchResultsCount(search));
		assertEquals("nothing is kept after the response", "2-2", search.counted + "-" + search.listed);
	}

	@Test public void theLatestRecordsAreNotPickedBeforeTheyAreDecided() throws Exception {
		List<Obs> answers = answers();
		for (String handler : new String[] { "lastn.observation.search.handler", "lastn.encounters.search.handler" }) {
			Search latest = new Search();
			latest.handler = handler;
			as("Physician Assistant");
			try {
				observations(answers).getSearchResultsCount(latest);
				fail(handler);
			}
			catch (APIException e) { assertTrue(e.getMessage(), e.getMessage().contains("not available")); }
			as("Nurse");
			assertEquals(TYPES.length, observations(answers).getSearchResultsCount(latest));
		}
	}

	@Test public void aDaoThatCannotBeAdvisedIsReported() {
		assertFalse(FhirReadableRecords.advise(Collections.emptyList(), null));
		assertFalse(FhirReadableRecords.advise(null, null));
		assertFalse("one of two", FhirReadableRecords.advise(Arrays.asList(observations(new ArrayList<>()), new Object()), null));
		assertTrue(FhirReadableRecords.advise(Arrays.asList(observations(new ArrayList<>())), null));
		FhirReadableRecords.decided("Test", false);
		assertTrue(ModuleAccessInstaller.undecided("Test"));
		assertFalse(ModuleAccessInstaller.undecided("Observation"));
		FhirReadableRecords.decided("Test", true);
		assertFalse(ModuleAccessInstaller.undecided("Test"));
	}

	/** Two requests of one session share its user context. The first to finish must not end the other's privileges. */
	@Test public void aRequestKeepsItsPrivilegesWhenAnotherOfTheSameSessionEnds() throws Exception {
		as("Facility in-charge");
		final UserContext session = Context.getUserContext();
		// The roles of everybody are read once, here, and kept in the user context.
		assertFalse(Context.hasPrivilege("No such privilege"));
		final CountDownLatch firstHolds = new CountDownLatch(1);
		final CountDownLatch secondHolds = new CountDownLatch(1);
		FutureTask<Void> first = new FutureTask<>(() -> {
			Context.setUserContext(session);
			ModuleAccessGuard.holdReadsWithAnswers();
			ModuleAccessGuard.holdAnswers();
			firstHolds.countDown();
			assertTrue(secondHolds.await(30, TimeUnit.SECONDS));
			ModuleAccessGuard.releaseHeld();
			Context.clearUserContext();
			return null;
		});
		new Thread(first).start();
		assertTrue(firstHolds.await(30, TimeUnit.SECONDS));
		ModuleAccessGuard.holdReadsWithAnswers();
		ModuleAccessGuard.holdAnswers();
		secondHolds.countDown();
		first.get(30, TimeUnit.SECONDS);
		String[] rendered = { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_DIAGNOSES,
		        PrivilegeConstants.GET_ORDERS };
		for (String name : rendered) { assertTrue(name, Context.hasPrivilege(name)); }
		ModuleAccessGuard.releaseHeld();
		for (String name : rendered) { assertFalse(name, Context.hasPrivilege(name)); }
	}

	/** Shape of the FHIR DAOs, and of their search parameters. */
	public interface RecordDao {
		Object get(String uuid);
		List<?> getSearchResults(Search search);
		int getSearchResultsCount(Search search);
	}

	public static class Search {
		int from = 0;
		int to = Integer.MAX_VALUE;
		int counted;
		int listed;
		String handler = "";
		public List<?> getParameters(String name) { return handler.equals(name) ? Arrays.asList(name) : Collections.emptyList(); }
		public int getFromIndex() { return from; }
		public int getToIndex() { return to; }
		public void setFromIndex(int from) { this.from = from; }
		public void setToIndex(int to) { this.to = to; }
	}

	private static RecordDao observations(List<?> records) {
		return records(PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_OBS, records);
	}

	private static RecordDao encounterSearch(List<?> records) {
		return records(PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_ENCOUNTERS, records);
	}

	private static RecordDao records(String advised, String required, final List<?> records) {
		ProxyFactory factory = new ProxyFactory();
		factory.setInterfaces(RecordDao.class);
		factory.setTarget(new RecordDao() {
			@Override
			public Object get(String uuid) { return records.get(0); }
			@Override
			public List<?> getSearchResults(Search search) {
				search.listed++;
				return records.subList(search.from, Math.min(search.to, records.size()));
			}
			@Override
			public int getSearchResultsCount(Search search) {
				search.counted++;
				return records.size();
			}
		});
		factory.addAdvice(new FhirReadableRecords(advised));
		factory.addAdvice((MethodBeforeAdvice) (Method method, Object[] args, Object target) -> {
			if (!Context.hasPrivilege(required)) { throw new ContextAuthenticationException("needs " + required); }
		});
		return (RecordDao) factory.getProxy();
	}

	private static void refused(Runnable call) {
		try { call.run(); }
		catch (ContextAuthenticationException e) { return; }
		fail("should have been refused");
	}

	private List<Obs> answers() {
		List<Obs> answers = new ArrayList<>();
		for (Encounter encounter : stored.values()) { answers.add(encounter.getAllObs().iterator().next()); }
		return answers;
	}

	/** Listed and opened one at a time give the same answer. */
	private Set<String> encountersRead() {
		List<Encounter> listed = Context.getEncounterService().getEncountersByPatient(patient);
		Set<String> opened = new TreeSet<>();
		for (Map.Entry<String, Encounter> entry : stored.entrySet()) {
			try {
				if (Context.getEncounterService().getEncounterByUuid(entry.getValue().getUuid()) != null) { opened.add(entry.getKey()); }
			}
			catch (RuntimeException refused) { }
		}
		assertEquals(opened, names(listed));
		return opened;
	}

	private Set<String> answersRead() {
		List<Obs> listed = Context.getObsService().getObservationsByPerson(patient);
		Set<String> opened = new TreeSet<>();
		for (Map.Entry<String, Encounter> entry : stored.entrySet()) {
			String uuid = entry.getValue().getAllObs().iterator().next().getUuid();
			try {
				if (Context.getObsService().getObsByUuid(uuid) != null) { opened.add(entry.getKey()); }
			}
			catch (RuntimeException refused) { }
		}
		assertEquals(opened, names(listed));
		return opened;
	}

	private Set<String> names(String... names) { return new TreeSet<>(Arrays.asList(names)); }

	private Set<String> names(List<?> records) {
		Set<String> found = new TreeSet<>();
		for (Object record : records) {
			Encounter encounter = record instanceof Obs ? ((Obs) record).getEncounter() : (Encounter) record;
			for (Map.Entry<String, Encounter> entry : stored.entrySet()) {
				if (encounter != null && entry.getValue().getUuid().equals(encounter.getUuid())) { found.add(entry.getKey()); }
			}
		}
		return found;
	}

	private Obs answer() {
		Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(),
		        Context.getLocationService().getLocation(1));
		obs.setValueNumeric(50.0);
		return obs;
	}

	/** Signs in a new user with exactly this role's privileges in roles-common.csv, less the ones named. */
	private void as(String roleName, String... without) throws Exception {
		Context.authenticate("admin", "test");
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		names.removeAll(Arrays.asList(without));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "reader-" + System.nanoTime();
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
