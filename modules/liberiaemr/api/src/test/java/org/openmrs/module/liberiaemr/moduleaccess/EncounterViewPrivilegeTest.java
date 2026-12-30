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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.BaseOpenmrsObject;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Concept;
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
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/**
 * The encounter type's view privilege is applied consistently. Two types outside the module model are set
 * up here: one names a view privilege and one does not. Roles hold what the real role CSV gives them.
 */
public class EncounterViewPrivilegeTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String VIEW = "Manage General Consultation";
	/** Added to each role, so that only the rule under test can make a difference. */
	private static final String[] GENERIC = { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS,
	        PrivilegeConstants.GET_DIAGNOSES, PrivilegeConstants.GET_PATIENTS, PrivilegeConstants.GET_CONCEPTS };
	private static final List<String> HOLDERS = Arrays.asList("Nurse", "Physician Assistant", "Systems Administrator",
	        "Facility in-charge");
	private static final List<String> MATRIX_WITHOUT = Arrays.asList("Midwife", "Lab Technician", "Pharmacist", "Registrar",
	        "Finance");
	private static final List<String> OUTSIDE_THE_MATRIX = Arrays.asList("Clinician", "Records Officer");

	private Map<String, String[]> rows;
	private Patient patient;
	private Concept question;
	private EncounterType limitedType;
	private EncounterType openType;
	private Encounter limited;
	private Encounter open;

	@Before public void records() throws Exception {
		ModuleAccessInstaller.install();
		rows = ModuleEntitlementsTest.roles();
		// OpenMRS core seeds Authenticated with both; the test dataset does not.
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		patient = Context.getPatientService().getPatient(2);
		question = Context.getConceptService().getConcept(5089);
		limitedType = new EncounterType("Limited", "Names a view privilege");
		limitedType.setViewPrivilege(privilege(VIEW));
		limitedType = Context.getEncounterService().saveEncounterType(limitedType);
		openType = Context.getEncounterService().saveEncounterType(new EncounterType("Open", "Names no view privilege"));
		limited = Context.getEncounterService().saveEncounter(encounter(limitedType));
		open = Context.getEncounterService().saveEncounter(encounter(openType));
		Context.flushSession();
	}

	@Test public void aHolderReadsBothTypes() throws Exception {
		for (String role : HOLDERS) {
			as(role);
			assertReadable(role, limited);
			assertReadable(role, open);
			assertLists(role, true);
		}
	}

	@Test public void aMatrixRoleWithoutThePrivilegeReadsOnlyTheOpenType() throws Exception {
		for (String role : MATRIX_WITHOUT) { assertOnlyOpen(role); }
	}

	@Test public void aRoleOutsideTheMatrixWithoutThePrivilegeReadsOnlyTheOpenType() throws Exception {
		for (String role : OUTSIDE_THE_MATRIX) { assertOnlyOpen(role); }
	}

	@Test public void aSuperUserReadsBothTypes() throws Exception {
		Context.clearSession();
		assertReadable("admin", limited);
		assertLists("admin", true);
		assertTrue(EncounterViewPrivilege.refusedTypes().isEmpty());
	}

	@Test public void aProxyForTheNamedPrivilegeIsHonouredWhileItLasts() throws Exception {
		as("Clinician");
		Context.addProxyPrivilege(VIEW);
		try {
			assertNotNull(Context.getEncounterService().getEncounterByUuid(limited.getUuid()));
			assertNotNull(Context.getObsService().getObsByUuid(top(limited).getUuid()));
		}
		finally {
			Context.removeProxyPrivilege(VIEW);
		}
		refused("after the proxy", () -> Context.getObsService().getObsByUuid(top(limited).getUuid()));
	}

	@Test public void aChangeToTheTypeAppliesToTheNextRead() throws Exception {
		as("Clinician");
		refused("before", () -> Context.getObsService().getObs(top(limited).getObsId()));
		setView(limitedType, null);
		assertNotNull(Context.getObsService().getObs(top(limited).getObsId()));
		setView(openType, VIEW);
		refused("after", () -> Context.getObsService().getObs(top(open).getObsId()));
	}

	@Test public void aHeldReadIsOmittedAndNotAnError() throws Exception {
		as("Clinician");
		ModuleAccessGuard.holdReads();
		try {
			assertNull(Context.getEncounterService().getEncounterByUuid(limited.getUuid()));
			assertNotNull(Context.getEncounterService().getEncounterByUuid(open.getUuid()));
		}
		finally {
			ModuleAccessGuard.releaseHeld();
		}
	}

	/** Core reads the encounter's observations while it saves. That read is not the caller's. */
	@Test public void savingIsDecidedByTheEditPrivilegeAsBefore() throws Exception {
		Encounter fresh = encounter(limitedType);
		as("Clinician", PrivilegeConstants.ADD_ENCOUNTERS, PrivilegeConstants.EDIT_ENCOUNTERS, PrivilegeConstants.ADD_OBS,
		    PrivilegeConstants.EDIT_OBS, PrivilegeConstants.EDIT_DIAGNOSES);
		assertNotNull(Context.getEncounterService().saveEncounter(fresh).getEncounterId());
		limited.setEncounterDatetime(new Date());
		assertNotNull(Context.getEncounterService().saveEncounter(limited));
	}

	@Test public void anObservationWithNoEncounterIsUnchanged() throws Exception {
		Obs alone = Context.getObsService().saveObs(observation(1.0), null);
		Obs member = observation(2.0);
		Obs group = new Obs(patient, question, new Date(), Context.getLocationService().getLocation(1));
		group.addGroupMember(member);
		group = Context.getObsService().saveObs(group, null);
		as("Clinician");
		assertNotNull(Context.getObsService().getObs(alone.getObsId()));
		assertNotNull(Context.getObsService().getObs(group.getObsId()));
		Map<String, Boolean> viewable = EncounterViewPrivilege.viewable(Arrays.asList(alone.getUuid(), patient.getUuid()));
		assertEquals(Collections.singletonMap(alone.getUuid(), true), viewable);
	}

	@Test public void aMemberStoredWithoutItsEncounterBelongsToItsParents() throws Exception {
		Obs member = member(limited);
		Context.getAdministrationService().executeSQL("update obs set encounter_id = null where obs_id = " + member.getObsId(),
		    false);
		as("Clinician");
		refused("member", () -> Context.getObsService().getObs(member.getObsId()));
		assertEquals(false, EncounterViewPrivilege.viewable(Collections.singleton(member.getUuid())).get(member.getUuid()));
	}

	@Test public void aPayloadIsDecidedForEveryRecordAtOnce() throws Exception {
		as("Clinician");
		assertEquals(Collections.singleton(limitedType.getUuid()), EncounterViewPrivilege.refusedTypes());
		for (Encounter encounter : new Encounter[] { limited, open }) {
			List<String> uuids = Arrays.asList(encounter.getUuid(), top(encounter).getUuid(), member(encounter).getUuid(),
			    encounter.getDiagnoses().iterator().next().getUuid(), patient.getUuid());
			Map<String, Boolean> viewable = EncounterViewPrivilege.viewable(uuids);
			assertEquals(new HashSet<>(uuids.subList(0, 4)), viewable.keySet());
			assertEquals(Collections.singleton(encounter == open), new HashSet<>(viewable.values()));
		}
	}

	/** Core's own queries grow with the list. This rule adds one, however long the list is. */
	@Test public void aListCostsOneMoreQueryWhateverItsLength() throws Exception {
		for (int i = 0; i < 20; i++) { Context.getEncounterService().saveEncounter(encounter(i % 2 == 0 ? limitedType : openType)); }
		long superUser = statementsToList();
		as("Clinician");
		assertEquals(superUser + 1, statementsToList());
	}

	private long statementsToList() {
		Context.flushSession();
		Context.clearSession();
		Statistics statistics = Context.getRegisteredComponents(SessionFactory.class).get(0).getStatistics();
		boolean enabled = statistics.isStatisticsEnabled();
		statistics.setStatisticsEnabled(true);
		try {
			EncounterViewPrivilege.refusedTypes();
			long before = statistics.getPrepareStatementCount();
			assertFalse(Context.getObsService().getObservationsByPersonAndConcept(patient, question).isEmpty());
			return statistics.getPrepareStatementCount() - before;
		}
		finally {
			statistics.setStatisticsEnabled(enabled);
		}
	}

	private void assertOnlyOpen(String role) throws Exception {
		as(role);
		for (boolean loaded : new boolean[] { false, true }) {
			if (!loaded) { Context.clearSession(); }
			refused(role + " encounter", () -> Context.getEncounterService().getEncounterByUuid(limited.getUuid()));
			for (Obs obs : Arrays.asList(top(limited), member(limited))) {
				refused(role + " obs", () -> Context.getObsService().getObs(obs.getObsId()));
				refused(role + " obs by uuid", () -> Context.getObsService().getObsByUuid(obs.getUuid()));
			}
			Diagnosis diagnosis = limited.getDiagnoses().iterator().next();
			refused(role + " diagnosis", () -> Context.getDiagnosisService().getDiagnosis(diagnosis.getDiagnosisId()));
			refused(role + " diagnosis by uuid", () -> Context.getDiagnosisService().getDiagnosisByUuid(diagnosis.getUuid()));
		}
		assertReadable(role, open);
		assertLists(role, false);
	}

	private void assertReadable(String role, Encounter encounter) {
		Context.clearSession();
		assertNotNull(role, Context.getEncounterService().getEncounterByUuid(encounter.getUuid()));
		assertNotNull(role, Context.getEncounterService().getEncounter(encounter.getEncounterId()));
		for (Obs obs : encounter.getAllObs()) {
			assertNotNull(role, Context.getObsService().getObs(obs.getObsId()));
			assertNotNull(role, Context.getObsService().getObsByUuid(obs.getUuid()));
		}
		Diagnosis diagnosis = encounter.getDiagnoses().iterator().next();
		assertNotNull(role, Context.getDiagnosisService().getDiagnosisByUuid(diagnosis.getUuid()));
	}

	private void assertLists(String role, boolean both) {
		Context.clearSession();
		assertListed(role + " encounters", both, limited, open, Context.getEncounterService().getEncountersByPatient(patient));
		List<Obs> all = Context.getObsService().getObservationsByPerson(patient);
		assertListed(role + " obs", both, top(limited), top(open), all);
		// For a matrix role, a group member outside the module model was already left out.
		if (!ModulePrivileges.matrixRole()) {
			assertListed(role + " group members", both, member(limited), member(open), all);
			assertListed(role + " obs by concept", both, member(limited), member(open),
			    Context.getObsService().getObservationsByPersonAndConcept(patient, question));
		}
		assertListed(role + " diagnoses", both, limited.getDiagnoses().iterator().next(),
		    open.getDiagnoses().iterator().next(), Context.getDiagnosisService().getDiagnoses(patient, null));
		assertListed(role + " unique diagnoses", both, limited.getDiagnoses().iterator().next(),
		    open.getDiagnoses().iterator().next(), Context.getDiagnosisService().getUniqueDiagnoses(patient, null));
	}

	private static void assertListed(String label, boolean both, BaseOpenmrsObject limited, BaseOpenmrsObject open,
	        Collection<? extends BaseOpenmrsObject> found) {
		Set<String> uuids = new TreeSet<>();
		for (BaseOpenmrsObject item : found) { uuids.add(item.getUuid()); }
		assertTrue(label + " keep the open type", uuids.contains(open.getUuid()));
		assertEquals(label + " of the limited type", both, uuids.contains(limited.getUuid()));
	}

	/** Refused by this rule, not for a missing generic privilege. */
	private static void refused(String label, Callable<?> read) throws Exception {
		Object result;
		try { result = read.call(); }
		catch (ContextAuthenticationException e) {
			assertEquals(label, "Module access denied", e.getMessage());
			return;
		}
		fail(label + " should have been refused, got " + result);
	}

	private void setView(EncounterType type, String privilege) throws Exception {
		User user = Context.getAuthenticatedUser();
		Context.authenticate("admin", "test");
		EncounterType stored = Context.getEncounterService().getEncounterTypeByUuid(type.getUuid());
		stored.setViewPrivilege(privilege == null ? null : privilege(privilege));
		Context.getEncounterService().saveEncounterType(stored);
		Context.flushSession();
		Context.clearSession();
		Context.authenticate(user.getUsername(), PASSWORD);
	}

	/** An encounter with one observation group of one member, and one diagnosis. */
	private Encounter encounter(EncounterType type) {
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(type);
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		Obs group = new Obs(patient, Context.getConceptService().getConcept(23), new Date(), encounter.getLocation());
		group.addGroupMember(observation(50.0));
		encounter.addObs(group);
		Diagnosis diagnosis = new Diagnosis(encounter, new CodedOrFreeText(null, null, type.getName() + System.nanoTime()),
		        ConditionVerificationStatus.CONFIRMED, 1, patient);
		encounter.setDiagnoses(new HashSet<>(Collections.singleton(diagnosis)));
		return encounter;
	}

	private Obs observation(double value) {
		Obs obs = new Obs(patient, question, new Date(), Context.getLocationService().getLocation(1));
		obs.setValueNumeric(value);
		return obs;
	}

	private static Obs top(Encounter encounter) { return encounter.getObsAtTopLevel(false).iterator().next(); }

	private static Obs member(Encounter encounter) { return top(encounter).getGroupMembers().iterator().next(); }

	/** Signs in a new user with this role's own privileges from roles-common.csv, and the generic reads. */
	private void as(String roleName, String... extra) throws Exception {
		Context.authenticate("admin", "test");
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		assertEquals(roleName + " in the role CSV", HOLDERS.contains(roleName), names.contains(VIEW));
		names.addAll(Arrays.asList(GENERIC));
		names.addAll(Arrays.asList(extra));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = roleName.toLowerCase().replace(' ', '-') + "-" + System.nanoTime();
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
