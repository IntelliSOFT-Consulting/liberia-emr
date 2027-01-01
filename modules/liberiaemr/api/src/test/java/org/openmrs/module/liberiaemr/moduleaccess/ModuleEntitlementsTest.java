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

import static org.junit.Assert.*;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;

public class ModuleEntitlementsTest {
	private static final String[] ROLES = { "Registrar", "Nurse", "Physician Assistant", "Lab Technician", "Pharmacist",
	        "Midwife", "Finance", "Systems Administrator", "Facility in-charge" };

	// Independent transcription of the approved matrix, module rows / role columns.
	private static final String[] MATRIX = { "WRRRRRRWW", "NWRRRRRWW", "NWWNNNNWW", "NNNNNNWWW", "NWWNNWNWW",
	        "NNWWNWNWW", "NWNNNWNWW", "NWWNWWNWW", "NWRNNWNWW", "NWRNNWNWW", "NWNNNWNWW", "RWWRRRRWR" };

	static Map<String, String[]> roles() throws Exception {
		Map<String, String[]> rows = new HashMap<>();
		InputStream in = ModuleEntitlementsTest.class.getResourceAsStream("/module-access-content/roles/roles-common.csv");
		assertNotNull("Real role CSV must be on test classpath", in);
		try (InputStream stream = in;
		        InputStreamReader chars = new InputStreamReader(stream, StandardCharsets.UTF_8);
		        BufferedReader reader = new BufferedReader(chars)) {
			reader.readLine();
			String line;
			while ((line = reader.readLine()) != null) {
				String[] row = line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
				assertEquals(6, row.length);
				assertNull("Duplicate role " + row[2], rows.put(row[2], row));
			}
		}
		return rows;
	}

	static Set<String> grants(String role, Map<String, String[]> rows, Set<String> visiting) {
		assertTrue("Inheritance cycle " + role, visiting.add(role));
		String[] row = rows.get(role);
		assertNotNull("Missing exact role " + role, row);
		Set<String> result = new HashSet<>();
		for (String p : row[4].split(";")) { if (!p.trim().isEmpty()) { result.add(p.trim()); } }
		for (String parent : row[5].split(";")) {
			if (!parent.trim().isEmpty()) { result.addAll(grants(parent.trim(), rows, visiting)); }
		}
		visiting.remove(role);
		return result;
	}

	@Test public void configuredEffectiveGrantsMatchAll99CellsIncludingReadAndWrite() throws Exception {
		Map<String, String[]> rows = roles();
		// The twelve rows of the matrix, then private consultations, which no role of the matrix holds (LE-351).
		assertEquals(13, ModuleAccess.values().length);
		assertEquals(ModuleAccess.PRIVATE_CONSULTATION, ModuleAccess.values()[12]);
		for (String role : ROLES) {
			assertEquals(role, Access.NONE, ModuleAccess.PRIVATE_CONSULTATION.access(grants(role, rows, new HashSet<String>())));
		}
		assertEquals(ModuleAccess.APPOINTMENTS, ModuleAccess.values()[11]);
		assertEquals("Labor & Delivery row", "NWRNNWNWW", MATRIX[8]);
		assertEquals("Appointments row", "RWWRRRRWR", MATRIX[11]);
		for (int r = 0; r < ROLES.length; r++) {
			Set<String> privileges = grants(ROLES[r], rows, new HashSet<String>());
			for (int m = 0; m < MATRIX.length; m++) {
				ModuleAccess module = ModuleAccess.values()[m];
				char cell = MATRIX[m].charAt(r);
				Access expected = cell == 'W' ? Access.WRITE : cell == 'R' ? Access.READ : Access.NONE;
				String label = ROLES[r] + " / " + module;
				assertEquals(label, expected, module.access(privileges));
				assertEquals(label + " read", cell != 'N', module.allows(privileges, Access.READ));
				assertEquals(label + " write", cell == 'W', module.allows(privileges, Access.WRITE));
			}
		}
	}

	@Test public void writeImpliesReadExplicitlyAndReadNeverImpliesWrite() {
		for (ModuleAccess module : Arrays.asList(ModuleAccess.TB_SCREENING, ModuleAccess.LABOR_AND_DELIVERY,
		        ModuleAccess.IMMUNIZATION)) {
			assertTrue(module.allows(module.writePrivileges(), Access.READ));
			assertFalse(module.writePrivileges().containsAll(module.readPrivileges()));
			assertFalse(module.allows(module.readPrivileges(), Access.WRITE));
		}
		for (ModuleAccess module : ModuleAccess.values()) {
			assertFalse(module.allows(Collections.<String>emptySet(), Access.READ));
			assertFalse(module.allows(Collections.<String>emptySet(), Access.WRITE));
			assertFalse(module.allows(module.writePrivileges(), Access.NONE));
			assertEquals(Access.NONE, module.access(null));
		}
	}

	@Test public void registrationAndBillingRequireCompleteBundlesInTheMatrix() {
		for (ModuleAccess module : Arrays.asList(ModuleAccess.REGISTRATION, ModuleAccess.BILLING)) {
			for (String missing : module.writePrivileges()) {
				Set<String> partial = new HashSet<>(module.writePrivileges());
				partial.remove(missing);
				assertFalse(missing, module.allows(partial, Access.WRITE));
			}
		}
		assertFalse(ModuleAccess.REGISTRATION.allows(Collections.singleton("Get Patients"), Access.READ));
		assertFalse(ModuleAccess.BILLING.allows(Collections.singleton("View Cashier Bills"), Access.READ));
	}

	@Test public void financeCanBillAndNurseCannot() throws Exception {
		Map<String, String[]> rows = roles();
		assertTrue(ModuleAccess.BILLING.allows(grants("Finance", rows, new HashSet<String>()), Access.WRITE));
		assertTrue(ModuleAccess.BILLING.allows(grants("Systems Administrator", rows, new HashSet<String>()), Access.WRITE));
		assertTrue(ModuleAccess.BILLING.allows(grants("Facility in-charge", rows, new HashSet<String>()), Access.WRITE));
		assertFalse(ModuleAccess.BILLING.allows(grants("Nurse", rows, new HashSet<String>()), Access.READ));
		assertFalse(ModuleAccess.BILLING.allows(grants("Nurse", rows, new HashSet<String>()), Access.WRITE));
		assertEquals(4, ModuleAccessInstaller.SERVICES.length);
		for (Class<?> service : ModuleAccessInstaller.SERVICES) {
			assertFalse(service.getName(), service.getName().toLowerCase().contains("bill"));
			assertFalse(service.getName(), service.getName().toLowerCase().contains("patient"));
			assertFalse(service.getName(), service.getName().toLowerCase().contains("appointment"));
		}
	}

	/** Four roles record allergies, two read them, and no other facility role holds a right to them (LE-690, LE-705). */
	@Test public void fourRolesRecordAllergiesAndTwoReadThem() throws Exception {
		Map<String, String[]> rows = roles();
		Set<String> names = new HashSet<>(Arrays.asList(ROLES));
		names.addAll(Arrays.asList("Clinician", "Records Officer", "Remote History Service"));
		for (String role : names) {
			Set<String> held = grants(role, rows, new HashSet<String>());
			held.removeIf(privilege -> !privilege.contains("Allergies"));
			Set<String> expected = new HashSet<>();
			if (Arrays.asList("Clinician", "Physician Assistant", "Nurse", "Midwife").contains(role)) {
				// Add Allergies covers a correction. The chart corrects a wrong allergen by removing the entry.
				expected.addAll(Arrays.asList("Get Allergies", "Add Allergies", "Remove Allergies"));
			}
			else if (Arrays.asList("Pharmacist", "Facility in-charge").contains(role)) { expected.add("Get Allergies"); }
			assertEquals(role, expected, held);
		}
	}

	/** Get Orders also covers orders of no module, and opens the laboratory work list (LE-668, LE-694). */
	@Test public void twoRolesReadOrdersThroughTheirModules() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : ROLES) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertEquals(role, "Physician Assistant".equals(role) || "Facility in-charge".equals(role),
			    privileges.contains(ModulePrivileges.READ_MODULE_ORDERS));
		}
		assertFalse(grants("Physician Assistant", rows, new HashSet<String>()).contains("Get Orders"));
		assertFalse(grants("Facility in-charge", rows, new HashSet<String>()).contains("Get Orders"));
	}

	@Test public void registrarCanRegisterAndNurseRegistrationIsReadOnly() throws Exception {
		Map<String, String[]> rows = roles();
		assertEquals(Access.WRITE, ModuleAccess.REGISTRATION.access(grants("Registrar", rows, new HashSet<String>())));
		assertEquals(Access.READ, ModuleAccess.REGISTRATION.access(grants("Nurse", rows, new HashSet<String>())));
		assertFalse(grants("Nurse", rows, new HashSet<String>()).contains("Add Patients"));
	}

	@Test public void incompatibleInheritanceIsRemovedWithoutLosingExistingCorePrivileges() throws Exception {
		Map<String, String[]> rows = roles();
		// The Nurse row on main before this change. Clinician and Midwife inherited it.
		Set<String> nurseBefore = new HashSet<>(Arrays.asList("Get Patients", "Get Visits", "Add Visits", "Get Encounters",
		        "Add Encounters", "Edit Encounters", "Get Observations", "Add Observations", "Get Concepts", "Get Forms"));
		Set<String> clinicianBefore = new HashSet<>(nurseBefore);
		clinicianBefore.addAll(Arrays.asList("Get Orders", "Add Orders", "Edit Orders", "Get Order Types", "Get Care Settings",
		        "Get Patient Programs", "Add Patient Programs", "Edit Patient Programs", "Get Diagnoses", "Edit Diagnoses"));
		assertEquals("", rows.get("Clinician")[5]);
		Set<String> clinician = grants("Clinician", rows, new HashSet<String>());
		assertTrue(clinician.containsAll(clinicianBefore));
		// Main grants these through Nurse inheritance (queue, visit, bed, and remote history).
		// Inheritance stays removed so Clinician does not gain Nurse's module-matrix privileges.
		for (String privilege : Arrays.asList("Get People", "Edit Visits", "Get Visit Types", "Get Visit Attribute Types",
		        "Get Beds", "Get Admission Locations", "Get Locations", "Get Queues", "Get Queue Entries",
		        "Manage Queue Entries", "View Remote History")) {
			assertTrue("Clinician " + privilege, clinician.contains(privilege));
		}
		for (String privilege : Arrays.asList("Write TB Screening", "Read TB Screening", "Manage General Consultation",
		        "Manage ANC", "Manage Laboratory", "Manage PNC", "Manage Pharmacy", "Read Labor and Delivery",
		        "Write Labor and Delivery", "Read Immunization", "Write Immunization", "Manage Family Planning",
		        "View Appointments", "View Appointment Services", "Manage Appointments")) {
			assertFalse("Clinician must not gain " + privilege, clinician.contains(privilege));
		}
		assertTrue(grants("Nurse", rows, new HashSet<String>()).containsAll(nurseBefore));
		// Authenticated already holds Get Locations. Main still grants it on the queue roles.
		for (String role : new String[] { "Registrar", "Physician Assistant", "Finance", "Systems Administrator",
		        "Facility in-charge" }) {
			assertFalse(role, grants(role, rows, new HashSet<String>()).contains("Get Locations"));
		}
		for (String role : new String[] { "Nurse", "Midwife", "Pharmacist", "Lab Technician", "Clinician" }) {
			assertTrue(role, grants(role, rows, new HashSet<String>()).contains("Get Locations"));
		}
		assertEquals("", rows.get("Midwife")[5]);
		Set<String> midwife = grants("Midwife", rows, new HashSet<String>());
		assertTrue(midwife.containsAll(nurseBefore));
		assertTrue(midwife.containsAll(Arrays.asList("Get Patient Programs", "Add Patient Programs", "Edit Patient Programs")));
		for (String role : new String[] { "Registrar", "Physician Assistant", "Finance", "Systems Administrator", "Facility in-charge" }) {
			Set<String> configured = grants(role, rows, new HashSet<String>());
			for (String p : Arrays.asList("Get Encounters", "Add Encounters", "Edit Encounters", "Add Observations")) {
				assertFalse(role + " unexpectedly gains generic clinical access", configured.contains(p));
			}
			assertEquals(role + " Get Observations", "Physician Assistant".equals(role) || "Facility in-charge".equals(role),
			    configured.contains("Get Observations"));
		}
	}

	@Test public void formLauncherPrivilegesDoNotGrantGenericClinicalAccess() throws Exception {
		Map<String, String[]> rows = roles();
		String[] supporting = { "Get Visits", "Add Visits", "Get Visit Attribute Types", "Get Forms", "Get Concepts" };
		String[] generic = { "Get Encounters", "Add Encounters", "Edit Encounters", "Add Observations",
		        "Edit Observations", "Get Orders", "Add Orders", "Edit Orders" };
		for (String role : new String[] { "Physician Assistant", "Systems Administrator", "Facility in-charge" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			for (String privilege : supporting) {
				assertTrue(role + " " + privilege, privileges.contains(privilege));
			}
			for (String privilege : generic) {
				assertFalse(role + " must not gain " + privilege, privileges.contains(privilege));
			}
		}
		assertFalse("Finance", grants("Finance", rows, new HashSet<String>()).contains("Get Visits"));
		// Main gives the pharmacy and laboratory queues Get Visits. They do not check patients in.
		for (String role : new String[] { "Lab Technician", "Pharmacist" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertTrue(role, privileges.contains("Get Visits"));
			assertFalse(role, privileges.contains("Add Visits"));
			assertFalse(role, privileges.contains("Get Visit Attribute Types"));
		}
	}

	@Test public void queueWriteFollowsMainCheckInRolesAndPhysicianAssistantStaysReadOnly() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Nurse", "Midwife", "Lab Technician", "Pharmacist" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertTrue(role, privileges.contains("Get Queues"));
			assertTrue(role, privileges.contains("Get Queue Entries"));
			assertTrue(role, privileges.contains("Manage Queue Entries"));
			for (String extra : Arrays.asList("Manage Queues", "Purge Queues", "Purge Queue Entries", "Get Queue Rooms",
			        "Manage Queue Rooms")) {
				assertFalse(role + " " + extra, privileges.contains(extra));
			}
		}
		Set<String> assistant = grants("Physician Assistant", rows, new HashSet<String>());
		assertTrue(assistant.contains("Get Queues"));
		assertTrue(assistant.contains("Get Queue Entries"));
		assertFalse(assistant.contains("Manage Queue Entries"));
		for (String role : new String[] { "Finance", "Systems Administrator", "Facility in-charge" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			for (String privilege : Arrays.asList("Get Queues", "Get Queue Entries", "Manage Queues", "Manage Queue Entries",
			        "Get Queue Rooms", "Manage Queue Rooms", "Purge Queues", "Purge Queue Entries")) {
				assertFalse(role + " " + privilege, privileges.contains(privilege));
			}
		}
		Set<String> clinician = grants("Clinician", rows, new HashSet<String>());
		assertTrue(clinician.contains("Get Queues"));
		assertTrue(clinician.contains("Get Queue Entries"));
		assertTrue(clinician.contains("Manage Queue Entries"));
		Set<String> nurse = grants("Nurse", rows, new HashSet<String>());
		assertTrue(nurse.contains("Write Labor and Delivery"));
		assertFalse(nurse.contains("Get Users"));
		assertFalse(nurse.contains("Edit Users"));
	}

	/**
	 * The approved matrix role description says Registrar creates a visit and queues the patient.
	 * These are the privileges those two calls actually check. Get Queues and Get Queue Entries
	 * are the reads; Manage Queue Entries is the create. Clinical read stays closed, and
	 * appointment status stays closed: Manage Appointments and Manage Own Appointments are not
	 * granted, so the separate status-change call remains forbidden.
	 * Edit Visits is required because {@code VisitServiceImpl.saveVisit} demands it once the
	 * visit has an id, which is how the queue number is stored. Get Queue Entries is required
	 * because the queue module's visit validator lists that visit's entries on the same save.
	 * Get Concepts is required because a queue's REST representation includes its allowed
	 * priorities and statuses, which are concepts; without it the queue list fails and check-in
	 * shows no services.
	 */
	@Test public void registrarCanStartAVisitAndQueueWithoutClinicalAccess() throws Exception {
		Map<String, String[]> rows = roles();
		Set<String> privileges = grants("Registrar", rows, new HashSet<String>());
		for (String privilege : Arrays.asList("Get Visits", "Add Visits", "Edit Visits", "Get Visit Types",
		        "Get Visit Attribute Types", "Get Beds", "Get Admission Locations", "Get Queues", "Get Queue Entries",
		        "Manage Queue Entries", "Get Concepts")) {
			assertTrue(privilege, privileges.contains(privilege));
		}
		for (String privilege : Arrays.asList("Manage Queues", "Purge Queues",
		        "Purge Queue Entries", "Get Queue Rooms", "Manage Queue Rooms", "Get Encounters", "Get Observations",
		        "Get Conditions", "Get Forms", "Add Encounters", "Add Observations", "Edit Encounters", "Edit Observations",
		        "Get Orders", "Add Orders", "Manage Appointments", "Manage Own Appointments")) {
			assertFalse(privilege, privileges.contains(privilege));
		}
		assertFalse(ModulePrivileges.anyClinicalRead(privileges));
		for (String role : new String[] { "Nurse", "Records Officer", "Finance", "Physician Assistant", "Pharmacist",
		        "Lab Technician" }) {
			assertFalse(role + " inherited Registrar", rows.get(role)[5].contains("Registrar"));
		}
	}

	@Test public void conceptSourcesSupportPharmacyMedicationRequestReadsOnly() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Nurse", "Physician Assistant", "Pharmacist", "Midwife", "Systems Administrator",
		        "Facility in-charge" }) {
			assertTrue(role, grants(role, rows, new HashSet<String>()).contains("Get Concept Sources"));
		}
		for (String role : new String[] { "Registrar", "Lab Technician", "Finance" }) {
			assertFalse(role, grants(role, rows, new HashSet<String>()).contains("Get Concept Sources"));
		}
	}

	@Test public void appointmentsReadNeverIncludesManageAndDoesNotCountAsClinicalRead() throws Exception {
		Map<String, String[]> rows = roles();
		String[] readOnly = { "Registrar", "Lab Technician", "Pharmacist", "Midwife", "Finance", "Facility in-charge" };
		String[] write = { "Nurse", "Physician Assistant", "Systems Administrator" };
		String[] notGranted = { "Manage Own Appointments", "Manage Appointment Services", "Manage Appointment Specialities",
		        "Reset Appointment Status", "Appointments: Invite Providers", "app:appointments:manageServices",
		        "app:appointments:manageServiceAvailability" };
		for (String role : readOnly) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertEquals(role, Access.READ, ModuleAccess.APPOINTMENTS.access(privileges));
			assertFalse(role, privileges.contains("Manage Appointments"));
			for (String privilege : notGranted) {
				assertFalse(role + " " + privilege, privileges.contains(privilege));
			}
		}
		for (String role : write) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertEquals(role, Access.WRITE, ModuleAccess.APPOINTMENTS.access(privileges));
			assertTrue(role, privileges.contains("Manage Appointments"));
			assertTrue(role, privileges.contains("View Appointments"));
			assertTrue(role, privileges.contains("View Appointment Services"));
			for (String privilege : notGranted) {
				assertFalse(role + " " + privilege, privileges.contains(privilege));
			}
		}
		assertFalse(ModulePrivileges.anyClinicalRead(grants("Registrar", rows, new HashSet<String>())));
		assertFalse(ModulePrivileges.anyClinicalRead(ModuleAccess.APPOINTMENTS.readPrivileges()));
		assertFalse(ModuleAccess.APPOINTMENTS.allows(ModuleAccess.APPOINTMENTS.readPrivileges(), Access.WRITE));
	}

	@Test public void onlyTheTwelveApprovedPrivilegesAndTheAdditionalOneAreCreated() throws Exception {
		Set<String> expected = new HashSet<>(Arrays.asList("Read TB Screening", "Write TB Screening", "Manage General Consultation",
		        "Manage ANC", "Manage Laboratory", "Manage PNC", "Manage Pharmacy", "Read Labor and Delivery",
		        "Write Labor and Delivery", "Read Immunization", "Write Immunization", "Manage Family Planning",
		        "Manage Private Consultation"));
		Set<String> actual = new HashSet<>();
		InputStream in = getClass().getResourceAsStream("/module-access-content/privileges/privileges-module-access-common.csv");
		assertNotNull(in);
		try (InputStream stream = in;
		        InputStreamReader chars = new InputStreamReader(stream, StandardCharsets.UTF_8);
		        BufferedReader reader = new BufferedReader(chars)) {
			reader.readLine();
			String line;
			while ((line = reader.readLine()) != null) { assertTrue(actual.add(line.split(",", -1)[2])); }
		}
		assertEquals(expected, actual);
	}

	/**
	 * The pinned form engine lists encounter roles while saving an encounter, and OpenMRS
	 * allows that read only with Get Encounter Roles (LE-617). Nurse, Clinician, and Midwife
	 * are the roles that both open forms and add encounters, and they do not inherit a broader role.
	 * Physician Assistant and Facility in-charge save the forms of their modules through the module's
	 * call-scoped privileges, not Add Encounters. The engine lists the roles for them too before it shows
	 * a form, so they hold Get Encounter Roles as well (LE-662). It names the roles a provider can have in
	 * an encounter, and holds no patient data. The other roles still do not hold it.
	 */
	@Test public void encounterFormSubmittersCanReadEncounterRoles() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Nurse", "Clinician", "Midwife" }) {
			assertEquals(role + " inheritance", "", rows.get(role)[5]);
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertTrue(role, privileges.contains("Get Encounter Roles"));
			// Nurse and Midwife are matrix roles, so the module proxies their provider lookup.
			// Clinician is outside MATRIX_ROLES: without Get Providers every encounter and order
			// save fails with "Privileges required: Get Providers" (LE-645).
			assertEquals(role + " Get Providers", "Clinician".equals(role), privileges.contains("Get Providers"));
			assertFalse(role + " Manage Forms", privileges.contains("Manage Forms"));
			assertFalse(role + " Manage FormEntry XSN", privileges.contains("Manage FormEntry XSN"));
		}
		// These roles are in this CSV and cannot add an encounter. RefApp roles that inherit
		// System Developer are not in the file, so they are not walked here.
		for (String role : new String[] { "Records Officer", "Remote History Service", "Pharmacist", "Registrar",
		        "Finance", "Systems Administrator" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertFalse(role + " Add Encounters", privileges.contains("Add Encounters"));
			assertFalse(role + " must not gain Get Encounter Roles", privileges.contains("Get Encounter Roles"));
		}
	}

	/**
	 * The exact difference for LE-662 and LE-645. Get Observations is for the vitals of the Physician Assistant, and for
	 * the laboratory results of the Facility in-charge (LE-694).
	 * Neither role holds Get Encounters: the module reads the encounters of their modules for them, and with it
	 * they would also read the encounters that belong to no module.
	 */
	@Test public void physicianAssistantAndFacilityInChargeOpenFormsWithoutWiderClinicalAccess() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Physician Assistant", "Facility in-charge" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertTrue(role, privileges.contains("Get Encounter Roles"));
			assertTrue(role, privileges.contains("Get Observations"));
			for (String refused : Arrays.asList("Get Encounters", "Add Encounters", "Edit Encounters", "Add Observations",
			        "Edit Observations", "Delete Observations", "Get Orders", "Add Orders", "Edit Orders", "Delete Orders",
			        "Get Medication Dispense", "Edit Medication Dispense", "Get Diagnoses", "Get Providers", "Manage Forms", "Add Patient Programs",
			        "Edit Patient Programs")) {
				assertFalse(role + " " + refused, privileges.contains(refused));
			}
		}
	}

	/**
	 * Found in UAT on 17 December. The module filters orders to the modules a role may read, but an
	 * order list came back empty without Get Orders, even for a role that can place the order. Enrolling in ANC
	 * needs the patient program privileges, and the billing screens read coded patient attributes.
	 */
	@Test public void rolesCanReadWhatTheirMatrixRowLetsThemUse() throws Exception {
		Map<String, String[]> rows = roles();
		Set<String> nurse = grants("Nurse", rows, new HashSet<String>());
		assertTrue(nurse.containsAll(Arrays.asList("Get Orders", "Get Diagnoses", "Get Programs", "Get Patient Programs",
		        "Add Patient Programs", "Edit Patient Programs")));
		assertFalse(nurse.contains("Add Orders"));
		assertEquals(Access.NONE, ModuleAccess.LABORATORY.access(nurse));
		assertTrue(grants("Midwife", rows, new HashSet<String>()).containsAll(Arrays.asList("Get Orders", "Get Diagnoses")));
		assertTrue(grants("Finance", rows, new HashSet<String>()).contains("Get Concepts"));
	}

	/**
	 * The antenatal forms are offered to a woman enrolled in the ANC programme, so a role that records antenatal
	 * visits must be able to see the enrolment (LE-662). These two do not enrol.
	 */
	@Test public void rolesThatRecordAntenatalVisitsSeeProgrammesWithoutEnrolling() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Physician Assistant", "Facility in-charge" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertEquals(role, Access.WRITE, ModuleAccess.ANC.access(privileges));
			assertTrue(role, privileges.containsAll(Arrays.asList("Get Programs", "Get Patient Programs")));
			for (String write : Arrays.asList("Add Patient Programs", "Edit Patient Programs", "Delete Patient Programs")) {
				assertFalse(role + " " + write, privileges.contains(write));
			}
		}
		for (String role : new String[] { "Registrar", "Lab Technician", "Pharmacist", "Finance", "Systems Administrator",
		        "Records Officer" }) {
			assertFalse(role, grants(role, rows, new HashSet<String>()).contains("Get Patient Programs"));
		}
	}

	/** Clinical roles see whether a patient has paid. They must not bill, and get no billing module access. */
	@Test public void clinicalRolesSeeTheBillStatusOnly() throws Exception {
		Map<String, String[]> rows = roles();
		for (String role : new String[] { "Nurse", "Midwife", "Clinician", "Physician Assistant" }) {
			Set<String> privileges = grants(role, rows, new HashSet<String>());
			assertTrue(role, privileges.contains("View Cashier Bills"));
			assertFalse(role, privileges.contains("Manage Cashier Bills"));
			assertFalse(role, privileges.contains("View Cashier Metadata"));
			assertEquals(role, Access.NONE, ModuleAccess.BILLING.access(privileges));
		}
	}
}
