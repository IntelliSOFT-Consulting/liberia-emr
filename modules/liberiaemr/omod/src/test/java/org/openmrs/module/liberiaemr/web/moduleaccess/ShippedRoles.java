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

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;

/** For tests: the roles of roles-common.csv, with what they inherit, and a user who holds one of them alone. */
public final class ShippedRoles {
	public static final String PASSWORD = "Module-access-password1";

	private ShippedRoles() { }

	/** Role to privileges. A role that inherits one from another file, such as System Developer, is left out. */
	public static Map<String, Set<String>> all() throws Exception {
		Map<String, String[]> rows = new LinkedHashMap<>();
		try (BufferedReader reader = new BufferedReader(new InputStreamReader(
		        ShippedRoles.class.getResourceAsStream("/module-access-content/roles/roles-common.csv"), StandardCharsets.UTF_8))) {
			reader.readLine();
			String line;
			while ((line = reader.readLine()) != null) {
				String[] row = line.split(",(?=(?:[^\"]*\"[^\"]*\")*[^\"]*$)", -1);
				rows.put(row[2], row);
			}
		}
		Map<String, Set<String>> roles = new LinkedHashMap<>();
		for (String role : rows.keySet()) {
			Set<String> privileges = new TreeSet<>();
			if (collect(role, rows, privileges)) { roles.put(role, privileges); }
		}
		return roles;
	}

	private static boolean collect(String role, Map<String, String[]> rows, Set<String> privileges) {
		String[] row = rows.get(role);
		if (row == null) { return false; }
		for (String privilege : row[4].split(";")) { if (!privilege.trim().isEmpty()) { privileges.add(privilege.trim()); } }
		for (String parent : row[5].split(";")) {
			if (!parent.trim().isEmpty() && !collect(parent.trim(), rows, privileges)) { return false; }
		}
		return true;
	}

	/** What every signed-in user holds, as OpenMRS seeds it. Call it as an administrator. */
	public static void seedAuthenticated() {
		Role authenticated = Context.getUserService().getRole("Authenticated");
		for (String name : new String[] { PrivilegeConstants.GET_LOCATIONS, PrivilegeConstants.GET_GLOBAL_PROPERTIES,
		        PrivilegeConstants.GET_ENCOUNTER_TYPES, PrivilegeConstants.GET_VISIT_TYPES, PrivilegeConstants.GET_CONCEPTS,
		        PrivilegeConstants.GET_PERSONS, PrivilegeConstants.GET_IDENTIFIER_TYPES, PrivilegeConstants.GET_ORDER_TYPES }) {
			authenticated.addPrivilege(privilege(name));
		}
		Context.getUserService().saveRole(authenticated);
	}

	/** Signs in a new user who holds this role alone, and gives the username. */
	public static String signIn(String roleName, Set<String> privileges) throws Exception {
		Context.authenticate("admin", "test");
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		for (String name : privileges) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "shipped-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Shipped", null, "Role"));
		user.getPerson().setGender("F");
		user.setUsername(username);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(username, PASSWORD);
		return username;
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}
