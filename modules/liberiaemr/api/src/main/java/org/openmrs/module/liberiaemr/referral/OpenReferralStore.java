/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.referral;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterListAccess;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The facility's open referrals, one row for each Referral encounter (docs/metadata-specs/referral.md,
 * section 3). A referral is open until it holds both an outcome and a closing date that are not voided, so
 * it leaves the list when feedback closes it and returns when either answer is removed. It is read from
 * the live tables on every call; nothing is stored.
 *
 * <p>The caller must be able to open the referral in the chart: see {@link EncounterListAccess}. The
 * reason for referral and the other clinical text are never read here.
 */
@Component("liberiaemr.OpenReferralStore")
public class OpenReferralStore {

	public static final int DEFAULT_LIMIT = 20;

	public static final int MAX_LIMIT = 100;

	/** The facility root, as the indicator reports read it (LocationScopeResolver in liberiaemrreports). */
	static final String GP_FACILITY_LOCATION = "liberiaemr.facility.locationUuid";

	/** This server does not know which facility it is. */
	public static class UnknownFacilityException extends RuntimeException {

		public UnknownFacilityException() {
			super("This server does not know its own facility: " + GP_FACILITY_LOCATION + " is not set, or names no location");
		}
	}

	public enum Sort {
		DAYS_OPEN, URGENCY
	}

	@Autowired
	private DbSessionFactory sessionFactory;

	void setSessionFactory(DbSessionFactory sessionFactory) {
		this.sessionFactory = sessionFactory;
	}

	/**
	 * One page of open referrals and the number there are.
	 *
	 * @param descending longest open first, or emergency first; equal urgency is always longest open first
	 * @throws APIAuthenticationException when the caller may not read referrals
	 * @throws UnknownFacilityException when the facility is not configured
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> list(final Sort sort, final boolean descending, final int startIndex, final int limit) {
		final Set<String> forms = readableForms();
		if (forms.isEmpty()) {
			throw new APIAuthenticationException("You may not read referrals");
		}
		final String facility = facilityLocationUuid();
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			Sql open = openReferrals(connection, forms, facility);
			Map<String, Object> result = new LinkedHashMap<String, Object>();
			result.put("totalCount", open == null ? 0L : count(connection, open));
			result.put("startIndex", startIndex);
			result.put("limit", limit);
			result.put("results", open == null ? Collections.emptyList()
			        : page(connection, open, sort, descending, startIndex, limit));
			return result;
		});
	}

	// --- who and where ----------------------------------------------------------------------------

	private Set<String> readableForms() {
		if (!Context.isAuthenticated() || !Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS)) {
			return Collections.emptySet();
		}
		List<String> forms = sessionFactory.getCurrentSession().doReturningWork(connection -> {
			List<String> uuids = new ArrayList<String>();
			uuids.add(null);
			try (PreparedStatement s = connection.prepareStatement("SELECT uuid FROM form"); ResultSet rs = s.executeQuery()) {
				while (rs.next()) {
					uuids.add(rs.getString(1));
				}
			}
			return uuids;
		});
		return EncounterListAccess.readableForms(ContentUuids.get("var.encountertype.referral.uuid"), forms);
	}

	/** Read as the system: no clinical role holds Get Global Properties. */
	private static String facilityLocationUuid() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			return StringUtils.trimToNull(Context.getAdministrationService().getGlobalProperty(GP_FACILITY_LOCATION));
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	/** The facility root and every location under it. */
	private static Set<Integer> facilityLocations(Connection connection, String rootUuid) throws SQLException {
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

	// --- the query --------------------------------------------------------------------------------

	/** SQL with its bound values, in order. */
	private static final class Sql {

		private final StringBuilder text = new StringBuilder();

		private final List<Object> params = new ArrayList<Object>();

		Sql add(String sql, Object... values) {
			text.append(sql);
			Collections.addAll(params, values);
			return this;
		}

		Sql addIn(String column, Collection<?> values) {
			text.append(column).append(" IN (").append(StringUtils.repeat("?", ", ", values.size())).append(")");
			params.addAll(values);
			return this;
		}

		Sql add(Sql other) {
			text.append(other.text);
			params.addAll(other.params);
			return this;
		}

		PreparedStatement prepare(Connection connection) throws SQLException {
			PreparedStatement statement = connection.prepareStatement(text.toString());
			for (int i = 0; i < params.size(); i++) {
				statement.setObject(i + 1, params.get(i));
			}
			return statement;
		}
	}

	/** FROM and WHERE. Driven by encounter's encounter_type index; each answer is found by obs.encounter_id. */
	private static Sql openReferrals(Connection connection, Set<String> forms, String facility) throws SQLException {
		Integer type = id(connection, "SELECT encounter_type_id FROM encounter_type WHERE uuid = ?",
		    "var.encountertype.referral.uuid");
		if (type == null) {
			return null;
		}
		Sql sql = new Sql();
		// A voided or merged record is left out. Merging moves its referrals to the record that is kept.
		sql.add(" FROM encounter e JOIN patient p ON p.patient_id = e.patient_id AND p.voided = 0"
		        + " JOIN person per ON per.person_id = e.patient_id AND per.voided = 0"
		        + " WHERE e.voided = 0 AND e.encounter_type = ?", type);

		Set<String> named = new LinkedHashSet<String>(forms);
		boolean withoutForm = named.remove(null);
		sql.add(" AND (").add(withoutForm ? "e.form_id IS NULL" : "1 = 0");
		if (!named.isEmpty()) {
			sql.addIn(" OR e.form_id IN (SELECT f.form_id FROM form f WHERE f.uuid", named).add(")");
		}
		// An encounter with no location was still recorded on this server, so it is listed.
		sql.addIn(") AND (e.location_id IS NULL OR e.location_id", facilityLocations(connection, facility)).add(")");

		Integer outcome = concept(connection, "var.concept.national.referral-outcome.uuid");
		Integer closed = concept(connection, "var.concept.national.referral-closed-date.uuid");
		return sql.add(" AND NOT (").add(answered(outcome)).add(" AND ").add(answered(closed)).add(")");
	}

	private static Sql answered(Integer question) {
		return new Sql().add("EXISTS (SELECT 1 FROM obs a WHERE a.encounter_id = e.encounter_id AND a.voided = 0"
		        + " AND a.concept_id = ?)", question);
	}

	private static long count(Connection connection, Sql open) throws SQLException {
		try (PreparedStatement s = new Sql().add("SELECT COUNT(*)").add(open).prepare(connection); ResultSet rs = s.executeQuery()) {
			return rs.next() ? rs.getLong(1) : 0;
		}
	}

	/**
	 * The page is chosen first, so names, identifiers and destinations are looked up for its rows only. It is
	 * ordered by the day, not by encounter_datetime: MariaDB would follow that column's index through every
	 * encounter on the server when few referrals are open.
	 */
	private static List<Map<String, Object>> page(Connection connection, Sql open, Sort sort, boolean descending,
	        int startIndex, int limit) throws SQLException {
		String order = " ORDER BY " + (sort == Sort.URGENCY
		        ? "urgency " + (descending ? "DESC" : "ASC") + ", referral_date ASC"
		        : "referral_date " + (descending ? "ASC" : "DESC")) + ", encounter_id";
		Integer urgency = concept(connection, "var.concept.national.referral-urgency.uuid");
		Sql sql = new Sql();
		sql.add("SELECT r.*, pn.given_name, pn.middle_name, pn.family_name, pi.identifier, d.value_text AS destination FROM (")
		        .add("SELECT e.encounter_id, e.uuid AS encounter_uuid, e.patient_id,"
		                + " CAST(e.encounter_datetime AS DATE) AS referral_date,"
		                + " per.uuid AS patient_uuid, per.dead, CASE WHEN ")
		        .add(urgencyIs(urgency, concept(connection, "var.concept.ciel.queue-emergency.uuid"))).add(" THEN 2 WHEN ")
		        .add(urgencyIs(urgency, concept(connection, "var.concept.national.queue-routine.uuid")))
		        .add(" THEN 1 ELSE 0 END AS urgency").add(open).add(order + " LIMIT ? OFFSET ?", limit, startIndex)
		        .add(") r LEFT JOIN person_name pn ON pn.person_name_id = (SELECT n.person_name_id FROM person_name n"
		                + " WHERE n.person_id = r.patient_id AND n.voided = 0 ORDER BY n.preferred DESC, n.person_name_id LIMIT 1)")
		        .add(" LEFT JOIN patient_identifier pi ON pi.patient_identifier_id = (SELECT i.patient_identifier_id"
		                + " FROM patient_identifier i WHERE i.patient_id = r.patient_id AND i.voided = 0"
		                + " ORDER BY i.preferred DESC, i.patient_identifier_id LIMIT 1)")
		        .add(" LEFT JOIN obs d ON d.obs_id = (SELECT MAX(o.obs_id) FROM obs o WHERE o.encounter_id = r.encounter_id"
		                + " AND o.voided = 0 AND o.concept_id = ?)",
		            concept(connection, "var.concept.national.referral-receiving-facility.uuid"))
		        .add(order);
		LocalDate today = LocalDate.now();
		List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				LocalDate referred = rs.getDate("referral_date").toLocalDate();
				int level = rs.getInt("urgency");
				Map<String, Object> row = new LinkedHashMap<String, Object>();
				row.put("encounterUuid", rs.getString("encounter_uuid"));
				row.put("patientUuid", rs.getString("patient_uuid"));
				row.put("name", StringUtils.normalizeSpace(StringUtils.join(new String[] { rs.getString("given_name"),
				        rs.getString("middle_name"), rs.getString("family_name") }, " ")));
				row.put("identifier", rs.getString("identifier"));
				row.put("deceased", rs.getBoolean("dead"));
				row.put("referralDate", referred.toString());
				row.put("daysOpen", Math.max(0, ChronoUnit.DAYS.between(referred, today)));
				row.put("urgency", level == 2 ? "EMERGENCY" : level == 1 ? "ROUTINE" : null);
				row.put("destination", rs.getString("destination"));
				rows.add(row);
			}
		}
		return rows;
	}

	private static Sql urgencyIs(Integer question, Integer answer) {
		return new Sql().add("EXISTS (SELECT 1 FROM obs u WHERE u.encounter_id = e.encounter_id AND u.voided = 0"
		        + " AND u.concept_id = ? AND u.value_coded = ?)", question, answer);
	}

	/** A concept this server does not hold matches no answer, so a referral it would close stays listed. */
	private static Integer concept(Connection connection, String variable) throws SQLException {
		Integer id = id(connection, "SELECT concept_id FROM concept WHERE uuid = ?", variable);
		return id == null ? Integer.valueOf(-1) : id;
	}

	private static Integer id(Connection connection, String sql, String variable) throws SQLException {
		try (PreparedStatement s = new Sql().add(sql, ContentUuids.get(variable)).prepare(connection);
		        ResultSet rs = s.executeQuery()) {
			return rs.next() ? rs.getInt(1) : null;
		}
	}
}
