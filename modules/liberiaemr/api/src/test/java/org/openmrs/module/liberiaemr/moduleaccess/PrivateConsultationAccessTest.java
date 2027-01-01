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
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessPolicy.Verdict;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership;

/** Who may open a private consultation (LE-351), decided with the real role CSV. No database. */
public class PrivateConsultationAccessTest {
	private static final String ROLE = "Private Consultation Provider";
	private static final String PRIVILEGE = "Manage Private Consultation";
	private final ModuleRecordClassifier classifier = new ModuleRecordClassifier();

	private Ownership record(boolean withForm) {
		String type = ContentUuids.get("var.encountertype.private-consultation.uuid");
		return classifier.assessEncounterIdentity(withForm ? ContentUuids.get("var.form.private-consultation.uuid") : null, type, type);
	}

	@Test public void onlyTheAdditionalRoleHoldsThePrivilegeAndItHoldsNothingElse() throws Exception {
		Map<String, String[]> rows = ModuleEntitlementsTest.roles();
		assertTrue(rows.containsKey(ROLE));
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) {
				assertFalse(rows.get(role)[4].contains(PRIVILEGE));
				continue;
			}
			Set<String> grants = ModuleEntitlementsTest.grants(role, rows, new HashSet<String>());
			if (ROLE.equals(role)) { assertEquals(Collections.singleton(PRIVILEGE), grants); }
			else { assertFalse(role, grants.contains(PRIVILEGE)); }
			assertFalse("no role brings it along", Arrays.asList(rows.get(role)[5].split(";\\s*")).contains(ROLE));
		}
	}

	@Test public void aJobRoleIsRefusedAloneAndAllowedWithTheAdditionalRole() throws Exception {
		Map<String, String[]> rows = ModuleEntitlementsTest.roles();
		for (String role : rows.keySet()) {
			if (ROLE.equals(role) || "Application: Has Super User Privileges".equals(role)) { continue; }
			Set<String> grants = ModuleEntitlementsTest.grants(role, rows, new HashSet<String>());
			decides(role, Verdict.DENY, grants);
			grants.addAll(ModuleEntitlementsTest.grants(ROLE, rows, new HashSet<String>()));
			decides(role + " with the additional role", Verdict.ALLOW, grants);
		}
	}

	private void decides(String label, Verdict expected, Set<String> grants) {
		for (boolean withForm : new boolean[] { true, false }) {
			Ownership record = record(withForm);
			assertEquals(label, expected, ModuleAccessPolicy.read(record, grants));
			assertEquals(label, expected, ModuleAccessPolicy.create(record, grants));
			assertEquals(label, expected, ModuleAccessPolicy.update(record, record, grants));
			assertEquals(label, expected, ModuleAccessPolicy.destroy(record, grants));
		}
	}
}
