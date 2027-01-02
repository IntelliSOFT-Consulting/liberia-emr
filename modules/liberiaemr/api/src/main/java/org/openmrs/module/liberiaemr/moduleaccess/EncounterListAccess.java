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

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.util.PrivilegeConstants;

/**
 * For a list read with SQL, which {@link ModuleAccessGuard} does not see: which encounters of a type the
 * caller could also open one at a time. The guard decides an encounter from its type and form alone, so
 * asking it once for each form gives the same answer as asking it for each encounter.
 */
public final class EncounterListAccess {
	/** Held by Nurse and Midwife. */
	public static final String RECORD_DOSES = "Record Medication Doses";

	/** Both are held by Clinician and Physician Assistant (LE-716). */
	public static final String REQUEST_IMAGING = "Request Imaging";
	public static final String REPORT_IMAGING = "Report Imaging";

	private EncounterListAccess() { }

	/**
	 * The members of {@code forms} whose encounters of this type the caller may read, with their answers.
	 * A null member stands for an encounter saved without a form. Empty when the caller may read none.
	 */
	public static Set<String> readableForms(String encounterType, Collection<String> forms) {
		Set<String> readable = new LinkedHashSet<>();
		if (!Context.isAuthenticated() || EncounterViewPrivilege.refusedTypes().contains(encounterType)) { return readable; }
		if (!ModulePrivileges.matrixRole()) {
			// Outside the matrix the ordinary OpenMRS checks decide, and they do not look at the form.
			if (Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS) && Context.hasPrivilege(PrivilegeConstants.GET_OBS)) {
				readable.addAll(forms);
			}
			return readable;
		}
		ModuleAccessGuard guard = new ModuleAccessGuard();
		Set<String> privileges = ModulePrivileges.current();
		boolean generic = ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS) && ModulePrivileges.own(PrivilegeConstants.GET_OBS);
		Encounter encounter = new Encounter();
		encounter.setEncounterType(new EncounterType());
		encounter.getEncounterType().setUuid(encounterType);
		for (String uuid : forms) {
			Form form = uuid == null ? null : new Form();
			if (form != null) { form.setUuid(uuid); }
			encounter.setForm(form);
			if (guard.keepEncounter(encounter, privileges, generic)) { readable.add(uuid); }
		}
		return readable;
	}

	/**
	 * Whether the caller reads the medication chart (LE-710): the prescriptions of a patient, as on the medicines page of
	 * the chart, and the doses recorded for them.
	 */
	public static boolean readsDoses() {
		boolean orders = ModulePrivileges.matrixRole()
		        ? ModulePrivileges.own(PrivilegeConstants.GET_ORDERS) || ModulePrivileges.own(ModulePrivileges.READ_MODULE_ORDERS)
		        : Context.isAuthenticated() && Context.hasPrivilege(PrivilegeConstants.GET_ORDERS);
		return orders && !readableForms(ContentUuids.get("var.encountertype.medication-dose.uuid"), Collections.singleton(null)).isEmpty();
	}

	/** Whether the caller records doses. The privilege must be in the caller's own roles. */
	public static boolean recordsDoses() { return ModulePrivileges.own(RECORD_DOSES) && readsDoses(); }

	/** Whether the caller may read any laboratory result (LE-720). Each result is still asked about by itself. */
	public static boolean mayReadResults() {
		return Context.isAuthenticated() && Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS) && readsResults(Context.getAuthenticatedUser());
	}

	/** The same for another account, from its roles. */
	public static boolean readsResults(User user) {
		if (user == null || user.isSuperUser()) { return user != null; }
		boolean matrix = false;
		for (Role role : user.getAllRoles()) { matrix |= ModulePrivileges.MATRIX_ROLES.contains(role.getName()); }
		if (!matrix) { return user.hasPrivilege(PrivilegeConstants.GET_OBS); }
		for (String privilege : ModuleAccess.LABORATORY.readPrivileges()) { if (!user.hasPrivilege(privilege)) { return false; } }
		return true;
	}

	/** Whether the caller reads imaging requests and reports (LE-716). */
	public static boolean readsImaging() {
		return !readableForms(ContentUuids.get("var.encountertype.imaging.uuid"), Collections.singleton(null)).isEmpty();
	}

	/** Each needs the privilege in the caller's own roles. */
	public static boolean requestsImaging() { return ModulePrivileges.own(REQUEST_IMAGING) && readsImaging(); }

	public static boolean reportsImaging() { return ModulePrivileges.own(REPORT_IMAGING) && readsImaging(); }
}
