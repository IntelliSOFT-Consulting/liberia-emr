/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.facilitylist;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.util.PrivilegeConstants;

/**
 * What the working lists of a facility share (open referrals, overdue antenatal contacts): which locations
 * are the facility's, and SQL with bound values. Who may read a list is decided by EncounterListAccess.
 */
public final class FacilityList {

	/** The facility root, as the indicator reports read it (LocationScopeResolver in liberiaemrreports). */
	static final String GP_FACILITY_LOCATION = "liberiaemr.facility.locationUuid";

	/** This server does not know which facility it is. */
	public static class UnknownFacilityException extends RuntimeException {

		public UnknownFacilityException() {
			super("This server does not know its own facility: " + GP_FACILITY_LOCATION + " is not set, or names no location");
		}
	}

	private FacilityList() {
	}

	/** Read as the system: no clinical role holds Get Global Properties. */
	public static String facilityLocationUuid() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			return StringUtils.trimToNull(Context.getAdministrationService().getGlobalProperty(GP_FACILITY_LOCATION));
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	/** The facility root and every location under it. */
	public static Set<Integer> locations(Connection connection, String rootUuid) throws SQLException {
		Map<Integer, List<Integer>> children = new HashMap<Integer, List<Integer>>();
		Integer root = null;
		try (PreparedStatement s = connection.prepareStatement("SELECT location_id, parent_location, uuid FROM location");
		        ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				int id = rs.getInt(1);
				int parent = rs.getInt(2);
				if (!rs.wasNull()) {
					children.computeIfAbsent(parent, key -> new ArrayList<Integer>()).add(id);
				}
				if (rs.getString(3).equals(rootUuid)) {
					root = id;
				}
			}
		}
		if (root == null) {
			throw new UnknownFacilityException();
		}
		Set<Integer> found = new LinkedHashSet<Integer>();
		List<Integer> pending = new ArrayList<Integer>(Collections.singletonList(root));
		while (!pending.isEmpty()) {
			Integer id = pending.remove(pending.size() - 1);
			if (found.add(id) && children.containsKey(id)) {
				pending.addAll(children.get(id));
			}
		}
		return found;
	}

	/** Every form on this server, and null for an encounter saved without one: what EncounterListAccess is asked about. */
	public static List<String> formUuids(Connection connection) throws SQLException {
		List<String> uuids = new ArrayList<String>();
		uuids.add(null);
		try (PreparedStatement s = connection.prepareStatement("SELECT uuid FROM form"); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				uuids.add(rs.getString(1));
			}
		}
		return uuids;
	}

	/** A concept this server does not hold matches no answer, so it closes nothing. */
	public static Integer concept(Connection connection, String variable) throws SQLException {
		Integer id = id(connection, "SELECT concept_id FROM concept WHERE uuid = ?", variable);
		return id == null ? Integer.valueOf(-1) : id;
	}

	public static Integer id(Connection connection, String sql, String variable) throws SQLException {
		try (PreparedStatement s = new Sql().add(sql, ContentUuids.get(variable)).prepare(connection);
		        ResultSet rs = s.executeQuery()) {
			return rs.next() ? rs.getInt(1) : null;
		}
	}

	/** SQL with its bound values, in order. */
	public static final class Sql {

		private final StringBuilder text = new StringBuilder();

		private final List<Object> params = new ArrayList<Object>();

		public Sql add(String sql, Object... values) {
			text.append(sql);
			Collections.addAll(params, values);
			return this;
		}

		public Sql addIn(String column, Collection<?> values) {
			text.append(column).append(" IN (").append(StringUtils.repeat("?", ", ", values.size())).append(")");
			params.addAll(values);
			return this;
		}

		public Sql add(Sql other) {
			text.append(other.text);
			params.addAll(other.params);
			return this;
		}

		public PreparedStatement prepare(Connection connection) throws SQLException {
			PreparedStatement statement = connection.prepareStatement(text.toString());
			for (int i = 0; i < params.size(); i++) {
				statement.setObject(i + 1, params.get(i));
			}
			return statement;
		}
	}
}
