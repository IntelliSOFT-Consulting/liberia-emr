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
import java.util.Arrays;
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
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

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

	@Test public void theFacilityInChargeReadsTheAnswersOfItsModulesAndTheVitals() throws Exception {
		as("Facility in-charge");
		Set<String> modules = names("anc-initial", "hiv-care-visit", "srh-visit", "tb-screening", "mch-pnc", "mch-family-planning",
		    "cancer-screening");
		assertEquals(modules, encountersRead());
		modules.addAll(names("vitals", "triage"));
		assertEquals(modules, answersRead());
	}

	/** Reading observations does not open the records of a module that the role does not hold. */
	@Test public void withoutGeneralConsultationNeitherHivNorSrhAnswersAreRead() throws Exception {
		as("Physician Assistant", CONSULTATION);
		assertTrue(Context.hasPrivilege(PrivilegeConstants.GET_OBS));
		assertEquals(names("anc-initial", "tb-screening"), encountersRead());
		assertEquals(names("anc-initial", "tb-screening", "vitals", "triage"), answersRead());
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
		for (String name : rendered) { assertEquals(name, PrivilegeConstants.GET_OBS.equals(name), Context.hasPrivilege(name)); }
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
