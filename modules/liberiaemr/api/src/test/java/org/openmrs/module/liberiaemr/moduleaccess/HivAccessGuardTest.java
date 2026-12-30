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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/** The HIV records (LE-657) at the service, for users holding the privileges in the real role CSV. */
public class HivAccessGuardTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	/** The privilege encountertypes-hiv-national.csv names for view and for edit. */
	private static final String ENTRY = "Manage General Consultation";
	private static final String DENIED = "Module access denied";
	private static final List<String> PERMITTED = Arrays.asList("Nurse", "Physician Assistant", "Systems Administrator",
	        "Facility in-charge");
	private static final List<String> REFUSED = Arrays.asList("Midwife", "Lab Technician", "Pharmacist", "Registrar", "Finance");
	private static final List<String> OUTSIDE_THE_MATRIX = Arrays.asList("Clinician", "Records Officer");
	private Map<String, String[]> rows;
	private Patient patient;
	private Concept question;
	private Encounter stored;
	private Integer obsId;

	@Before public void hivRecord() throws Exception {
		ModuleAccessInstaller.install();
		rows = ModuleEntitlementsTest.roles();
		// OpenMRS core seeds Authenticated with both; the test dataset does not.
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		patient = Context.getPatientService().getPatient(2);
		question = Context.getConceptService().getConcept(5089);
		for (String name : new String[] { "hiv-testing", "hiv-care-visit" }) {
			EncounterType type = new EncounterType(name, name);
			type.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid"));
			type.setViewPrivilege(privilege(ENTRY));
			type.setEditPrivilege(privilege(ENTRY));
			type = Context.getEncounterService().saveEncounterType(type);
			Form form = new Form();
			form.setName(name);
			form.setVersion("1.0");
			form.setEncounterType(type);
			form.setUuid(ContentUuids.get("var.form." + name + ".uuid"));
			Context.getFormService().saveForm(form);
		}
		// The dataset admin is a super user, so these checks do not stop the set-up.
		stored = record("hiv-care-visit");
		Obs obs = new Obs(patient, question, new Date(), Context.getLocationService().getLocation(1));
		obs.setValueNumeric(50.0);
		stored.addObs(obs);
		stored = Context.getEncounterService().saveEncounter(stored);
		obsId = stored.getAllObs().iterator().next().getObsId();
		Context.flushSession();
	}

	@Test public void permittedRolesReadAndWrite() throws Exception {
		for (String role : PERMITTED) {
			Encounter fresh = record("hiv-testing");
			as(role);
			assertNotNull(role, Context.getEncounterService().getEncounter(stored.getEncounterId()));
			assertNotNull(role, Context.getObsService().getObs(obsId));
			assertNotNull(role, Context.getEncounterService().saveEncounter(fresh).getEncounterId());
			Context.authenticate("admin", "test");
		}
	}

	@Test public void otherMatrixRolesAreRefusedEvenWithEveryGenericPrivilege() throws Exception {
		String[] generic = { PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.ADD_ENCOUNTERS, PrivilegeConstants.EDIT_ENCOUNTERS,
		        PrivilegeConstants.GET_OBS, PrivilegeConstants.ADD_OBS, PrivilegeConstants.EDIT_OBS, PrivilegeConstants.GET_PATIENTS };
		for (String role : REFUSED) {
			Encounter testing = record("hiv-testing");
			Encounter care = record("hiv-care-visit");
			as(role, generic);
			// Core refuses this one first, from the encounter type.
			refused("Encounter.error.privilege.required.view", role + " reads the encounter",
			    () -> Context.getEncounterService().getEncounter(stored.getEncounterId()));
			refused(DENIED, role + " reads it by uuid", () -> Context.getEncounterService().getEncounterByUuid(stored.getUuid()));
			refused(DENIED, role + " reads an answer", () -> Context.getObsService().getObs(obsId));
			refused(DENIED, role + " records a test", () -> Context.getEncounterService().saveEncounter(testing));
			refused(DENIED, role + " records a visit", () -> Context.getEncounterService().saveEncounter(care));
			refused(DENIED, role + " voids a visit", () -> Context.getEncounterService().voidEncounter(stored, "refused"));
			assertEquals(role + " lists answers", Collections.emptyList(),
			    Context.getObsService().getObservationsByPersonAndConcept(patient, question).stream()
			            .filter(o -> obsId.equals(o.getObsId())).collect(java.util.stream.Collectors.toList()));
			assertTrue(role + " lists encounters", notListed());
			Context.authenticate("admin", "test");
		}
	}

	@Test public void rolesOutsideTheMatrixCannotOpenListOrSaveAnHivEncounter() throws Exception {
		for (String role : OUTSIDE_THE_MATRIX) {
			Encounter fresh = record("hiv-testing");
			as(role, PrivilegeConstants.ADD_ENCOUNTERS);
			refused("Encounter.error.privilege.required.view", role + " opens the encounter",
			    () -> Context.getEncounterService().getEncounter(stored.getEncounterId()));
			refused("Encounter.error.privilege.required.edit", role + " records a test",
			    () -> Context.getEncounterService().saveEncounter(fresh));
			assertTrue(role + " lists encounters", notListed());
			Context.authenticate("admin", "test");
		}
	}

	private boolean notListed() {
		for (Encounter found : Context.getEncounterService().getEncountersByPatient(patient)) {
			if (stored.getEncounterId().equals(found.getEncounterId())) { return false; }
		}
		return true;
	}

	/** Refused for this reason, not for a missing generic privilege. Core may answer with the message or its key. */
	private static void refused(String reason, String label, java.util.concurrent.Callable<?> call) throws Exception {
		String translated = Context.getMessageSourceService().getMessage(reason);
		String start = translated.contains("{") ? translated.substring(0, translated.indexOf('{')) : translated;
		Object result;
		try { result = call.call(); }
		catch (org.openmrs.api.APIException e) {
			assertTrue(label + ": " + e, String.valueOf(e.getMessage()).contains(reason) || e.getMessage().startsWith(start));
			return;
		}
		fail(label + ": should have been refused, got " + result);
	}

	private Encounter record(String name) {
		Encounter encounter = new Encounter();
		encounter.setPatient(patient);
		encounter.setEncounterType(Context.getEncounterService().getEncounterTypeByUuid(
		    ContentUuids.get("var.encountertype." + name + ".uuid")));
		encounter.setForm(Context.getFormService().getFormByUuid(ContentUuids.get("var.form." + name + ".uuid")));
		encounter.setEncounterDatetime(new Date());
		encounter.setLocation(Context.getLocationService().getLocation(1));
		return encounter;
	}

	/** Signs in a new user with this role's own privileges from roles-common.csv, and any extra ones. */
	private void as(String roleName, String... extra) throws Exception {
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		names.addAll(Arrays.asList(extra));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) {
			role = new Role(roleName, roleName);
		}
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = roleName.toLowerCase().replace(' ', '-') + "-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Hiv", null, "Access"));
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
