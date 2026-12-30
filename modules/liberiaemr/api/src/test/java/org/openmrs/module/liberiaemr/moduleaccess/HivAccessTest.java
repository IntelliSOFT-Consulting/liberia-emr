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
import static org.junit.Assert.assertTrue;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessPolicy.Verdict;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership;

/** Who may open the HIV forms (LE-657), decided with the real role CSV. No database. */
public class HivAccessTest {
	private static final List<String> FORMS = Arrays.asList("hiv-testing", "hiv-care-visit");
	private static final Set<String> PERMITTED = new HashSet<>(Arrays.asList("Nurse", "Physician Assistant",
	        "Systems Administrator", "Facility in-charge"));
	private final ModuleRecordClassifier classifier = new ModuleRecordClassifier();

	private Ownership hiv(String name, boolean withForm) {
		String type = ContentUuids.get("var.encountertype." + name + ".uuid");
		return classifier.assessEncounterIdentity(withForm ? ContentUuids.get("var.form." + name + ".uuid") : null, type, type);
	}

	@Test public void onlyThePermittedRolesReadOrWriteAndEveryOtherRoleIsRefused() throws Exception {
		Map<String, String[]> rows = ModuleEntitlementsTest.roles();
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) { continue; }
			Set<String> grants = ModuleEntitlementsTest.grants(role, rows, new HashSet<String>());
			Verdict expected = PERMITTED.contains(role) ? Verdict.ALLOW : Verdict.DENY;
			for (String form : FORMS) {
				for (boolean withForm : new boolean[] { true, false }) {
					Ownership record = hiv(form, withForm);
					String label = role + " / " + form + (withForm ? "" : " without its form");
					assertEquals(label, expected, ModuleAccessPolicy.read(record, grants));
					assertEquals(label, expected, ModuleAccessPolicy.create(record, grants));
					assertEquals(label, expected, ModuleAccessPolicy.update(record, record, grants));
					assertEquals(label, expected, ModuleAccessPolicy.destroy(record, grants));
				}
			}
		}
	}

	/** HIV results are already on Mother PNC and in the laboratory. The new forms must not widen who sees them. */
	@Test public void everyPermittedRoleCouldAlreadyReadHivResults() throws Exception {
		Map<String, String[]> rows = ModuleEntitlementsTest.roles();
		assertTrue(ModulePrivileges.MATRIX_ROLES.containsAll(PERMITTED));
		for (String role : PERMITTED) {
			Set<String> grants = ModuleEntitlementsTest.grants(role, rows, new HashSet<String>());
			assertTrue(role, ModuleAccess.PNC.allows(grants, Access.READ) || ModuleAccess.LABORATORY.allows(grants, Access.READ));
		}
	}
}
