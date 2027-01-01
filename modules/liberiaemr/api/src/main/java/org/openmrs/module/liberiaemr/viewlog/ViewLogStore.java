/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.viewlog;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.Role;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.audit.AuditLogQuery;
import org.openmrs.module.liberiaemr.audit.AuditLogStore;
import org.openmrs.module.liberiaemr.audit.AuditLogWriter;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier;
import org.openmrs.notification.Alert;
import org.openmrs.util.PrivilegeConstants;
import org.openmrs.util.RoleConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The table of the log of opened records, {@code liberiaemr_view_log}. Lines are added, and the last one of a sitting
 * is brought up to date while it lasts ({@link ViewLogWriter}). Only the clean-up that the retention setting turns on
 * removes any.
 *
 * <p>A line with an encounter tells that the client has a record of a module with its own view privilege. Only a
 * reader who holds that privilege gets it. Nobody is told how many lines, or whether any, were left out.
 */
@Component("liberiaemr.ViewLogStore")
public class ViewLogStore {

	public static final String GP_RETENTION_DAYS = "liberiaemr.viewLog.retentionDays";

	public static final String READ_EVENT = "org.openmrs.module.liberiaemr.ViewLogRead";

	static final String CLEANUP_EVENT = "org.openmrs.module.liberiaemr.ViewLogCleanup";

	static final String GAP_EVENT = "org.openmrs.module.liberiaemr.ViewLogGap";

	static final String TABLE = "liberiaemr_view_log";

	private static final Logger log = LoggerFactory.getLogger(ViewLogStore.class);

	private static final int KEYS = 500;

	private static final int CLEANUP_BATCH = 5000;

	private static final String TYPE = " LEFT JOIN encounter_type t ON t.encounter_type_id = e.encounter_type AND t.view_privilege IS NOT NULL";

	/** uuid, client, and the encounter with its type where that type has its own view privilege. */
	private static final List<String> RECORDS = Arrays.asList(
	    "SELECT e.uuid, e.patient_id, CASE WHEN t.uuid IS NULL THEN NULL ELSE e.encounter_id END, t.encounter_type_id, t.view_privilege "
	            + "FROM encounter e" + TYPE + " WHERE e.uuid IN (?)",
	    "SELECT o.uuid, o.person_id, CASE WHEN t.uuid IS NULL THEN NULL ELSE e.encounter_id END, t.encounter_type_id, t.view_privilege "
	            + "FROM obs o LEFT JOIN obs g ON g.obs_id = o.obs_group_id "
	            + "LEFT JOIN encounter e ON e.encounter_id = COALESCE(o.encounter_id, g.encounter_id)" + TYPE + " WHERE o.uuid IN (?)",
	    "SELECT d.uuid, d.patient_id, CASE WHEN t.uuid IS NULL THEN NULL ELSE e.encounter_id END, t.encounter_type_id, t.view_privilege "
	            + "FROM encounter_diagnosis d LEFT JOIN encounter e ON e.encounter_id = d.encounter_id" + TYPE + " WHERE d.uuid IN (?)");

	private static final String CLIENTS = "SELECT p.uuid, a.patient_id, NULL, NULL, NULL FROM person p "
	        + "JOIN patient a ON a.patient_id = p.person_id WHERE p.uuid IN (?)";

	private static final List<String> OTHERS = Arrays.asList(CLIENTS,
	    "SELECT uuid, patient_id, NULL, NULL, NULL FROM visit WHERE uuid IN (?)",
	    "SELECT uuid, patient_id, NULL, NULL, NULL FROM orders WHERE uuid IN (?)",
	    "SELECT uuid, patient_id, NULL, NULL, NULL FROM allergy WHERE uuid IN (?)",
	    "SELECT uuid, patient_id, NULL, NULL, NULL FROM conditions WHERE uuid IN (?)",
	    "SELECT uuid, patient_id, NULL, NULL, NULL FROM patient_program WHERE uuid IN (?)");

	/** The numbers that the older pages use, as the uuid of the same record. */
	private static final Map<String, String> NUMBERS = new HashMap<String, String>();
	static {
		NUMBERS.put("patient", "SELECT uuid FROM person WHERE person_id = ?");
		NUMBERS.put("encounter", "SELECT uuid FROM encounter WHERE encounter_id = ?");
		NUMBERS.put("visit", "SELECT uuid FROM visit WHERE visit_id = ?");
		NUMBERS.put("obs", "SELECT uuid FROM obs WHERE obs_id = ?");
		NUMBERS.put("order", "SELECT uuid FROM orders WHERE order_id = ?");
	}

	/** What one answer opened: a client, or one record of a module with its own view privilege. */
	static final class Opened {

		final ViewEvent event;

		final int patient;

		final Integer encounter;

		final Integer encounterType;

		Opened(ViewEvent event, int patient, Integer encounter, Integer encounterType) {
			this.event = event;
			this.patient = patient;
			this.encounter = encounter;
			this.encounterType = encounterType;
		}
	}

	private static final class Found {

		int patient;

		Integer encounter;

		Integer type;

		String privilege;
	}

	@Autowired
	private DbSessionFactory sessionFactory;

	@Autowired
	private AuditLogWriter audit;

	// --- what was opened ---------------------------------------------------------------------------

	@Transactional(readOnly = true)
	public List<Opened> find(final List<ViewEvent> events) {
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			Set<String> asked = new HashSet<String>();
			Set<String> answered = new HashSet<String>();
			for (ViewEvent event : events) {
				for (String number : event.numbers) {
					asked.addAll(uuidOf(connection, number));
				}
				asked.addAll(event.asked);
				answered.addAll(event.answered);
			}
			Map<String, Found> others = look(connection, OTHERS, asked);
			Set<String> both = new HashSet<String>(asked);
			both.addAll(answered);
			both.removeAll(others.keySet());
			Map<String, Found> records = look(connection, RECORDS, both);
			List<Opened> opened = new ArrayList<Opened>();
			for (ViewEvent event : events) {
				opened.addAll(openedBy(connection, event, others, records));
			}
			return opened;
		});
	}

	private List<Opened> openedBy(Connection connection, ViewEvent event, Map<String, Found> others,
	        Map<String, Found> records) throws SQLException {
		Set<Integer> clients = new HashSet<Integer>();
		Map<Integer, Found> restricted = new LinkedHashMap<Integer, Found>();
		Set<String> asked = new HashSet<String>(event.asked);
		for (String number : event.numbers) {
			asked.addAll(uuidOf(connection, number));
		}
		for (String uuid : asked) {
			Found found = others.containsKey(uuid) ? others.get(uuid) : records.get(uuid);
			if (found != null) {
				clients.add(found.patient);
			}
		}
		if (event.unnamed) {
			for (Found found : restrictedOf(connection, clients)) {
				restricted.put(found.encounter, found);
			}
		}
		if (event.tree) {
			for (Found found : restrictedIn(connection, clients, event)) {
				restricted.put(found.encounter, found);
			}
		}
		if (clients.isEmpty() && event.clientInAnswer) {
			Set<Integer> shown = new HashSet<Integer>();
			for (Found found : look(connection, Collections.singletonList(CLIENTS), event.answered).values()) {
				shown.add(found.patient);
			}
			// Two, for a comparison. More is a list.
			if (shown.size() <= 2) {
				clients.addAll(shown);
			}
		}
		asked.addAll(event.answered);
		for (String uuid : asked) {
			Found found = records.get(uuid);
			if (found != null && found.encounter != null) {
				restricted.put(found.encounter, found);
			}
		}
		List<Opened> opened = new ArrayList<Opened>();
		for (Found found : restricted.values()) {
			// Without the privilege the server leaves the record out of the answer, whatever still names it.
			if (event.user.hasPrivilege(found.privilege)) {
				// No line for the client because of it: in a list, that line would tell who has such a record.
				opened.add(new Opened(event, found.patient, found.encounter, found.type));
			}
		}
		for (Integer client : clients) {
			opened.add(new Opened(event, client, null, null));
		}
		return opened;
	}

	private static Set<String> uuidOf(Connection connection, String number) throws SQLException {
		int colon = number.indexOf(':');
		try (PreparedStatement statement = connection.prepareStatement(NUMBERS.get(number.substring(0, colon)))) {
			statement.setInt(1, Integer.parseInt(number.substring(colon + 1)));
			try (ResultSet rs = statement.executeQuery()) {
				return rs.next() ? Collections.singleton(rs.getString(1)) : Collections.<String> emptySet();
			}
		}
	}

	private static List<Found> restrictedOf(Connection connection, Set<Integer> clients) throws SQLException {
		List<Found> found = new ArrayList<Found>();
		for (Integer client : clients) {
			try (PreparedStatement statement = connection.prepareStatement(
			    "SELECT e.uuid, e.patient_id, e.encounter_id, t.encounter_type_id, t.view_privilege FROM encounter e JOIN encounter_type t "
			            + "ON t.encounter_type_id = e.encounter_type WHERE t.view_privilege IS NOT NULL AND e.voided = ? AND e.patient_id = ?")) {
				statement.setBoolean(1, false);
				statement.setInt(2, client);
				found.addAll(read(statement).values());
			}
		}
		return found;
	}

	/** The restricted encounters that gave a tree of results its values: those with an answer to one of its concepts. */
	private static List<Found> restrictedIn(Connection connection, Set<Integer> clients, ViewEvent tree) throws SQLException {
		List<Found> found = new ArrayList<Found>();
		List<String> concepts = new ArrayList<String>(tree.answered);
		for (Integer client : clients) {
			for (int from = 0; from < concepts.size(); from += KEYS) {
				List<Object> values = new ArrayList<Object>(Arrays.<Object> asList(false, client));
				StringBuilder sql = new StringBuilder("SELECT DISTINCT e.uuid, e.patient_id, e.encounter_id, t.encounter_type_id, t.view_privilege "
				        + "FROM obs o JOIN concept c ON c.concept_id = o.concept_id LEFT JOIN obs g ON g.obs_id = o.obs_group_id "
				        + "JOIN encounter e ON e.encounter_id = COALESCE(o.encounter_id, g.encounter_id) "
				        + "JOIN encounter_type t ON t.encounter_type_id = e.encounter_type "
				        + "WHERE t.view_privilege IS NOT NULL AND o.voided = ? AND o.person_id = ?");
				if (tree.from != null) {
					sql.append(" AND o.obs_datetime >= ?");
					values.add(new Timestamp(tree.from.getTime()));
				}
				if (tree.to != null) {
					sql.append(" AND o.obs_datetime <= ?");
					values.add(new Timestamp(tree.to.getTime()));
				}
				List<String> some = concepts.subList(from, Math.min(concepts.size(), from + KEYS));
				sql.append(" AND c.uuid IN (").append(StringUtils.repeat("?", ", ", some.size())).append(")");
				values.addAll(some);
				try (PreparedStatement statement = connection.prepareStatement(sql.toString())) {
					for (int i = 0; i < values.size(); i++) {
						statement.setObject(i + 1, values.get(i));
					}
					found.addAll(read(statement).values());
				}
			}
		}
		return found;
	}

	private static Map<String, Found> look(Connection connection, List<String> queries, Collection<String> uuids)
	        throws SQLException {
		Map<String, Found> found = new HashMap<String, Found>();
		List<String> all = new ArrayList<String>(uuids);
		for (String query : queries) {
			for (int from = 0; from < all.size(); from += KEYS) {
				List<String> some = all.subList(from, Math.min(all.size(), from + KEYS));
				String sql = query.replace("(?)", "(" + StringUtils.repeat("?", ", ", some.size()) + ")");
				try (PreparedStatement statement = connection.prepareStatement(sql)) {
					for (int i = 0; i < some.size(); i++) {
						statement.setString(i + 1, some.get(i));
					}
					found.putAll(read(statement));
				}
			}
		}
		return found;
	}

	private static Map<String, Found> read(PreparedStatement statement) throws SQLException {
		Map<String, Found> rows = new LinkedHashMap<String, Found>();
		try (ResultSet rs = statement.executeQuery()) {
			while (rs.next()) {
				Found found = new Found();
				found.patient = rs.getInt(2);
				// Observations of a person who is not a client.
				if (rs.wasNull()) {
					continue;
				}
				found.encounter = number(rs, 3);
				found.type = number(rs, 4);
				found.privilege = rs.getString(5);
				rows.put(rs.getString(1), found);
			}
		}
		return rows;
	}

	private static Integer number(ResultSet rs, int column) throws SQLException {
		int value = rs.getInt(column);
		return rs.wasNull() ? null : value;
	}

	// --- writing -----------------------------------------------------------------------------------

	@Transactional
	public void save(final List<ViewLine> lines) {
		final String facility = FacilityList.facilityLocationUuid();
		sessionFactory.getCurrentSession().doReturningWork(connection -> {
			for (ViewLine line : lines) {
				if ((line.written || line.tried) && update(connection, line)) {
					continue;
				}
				insert(connection, line, facility);
			}
			return null;
		});
	}

	private static boolean update(Connection connection, ViewLine line) throws SQLException {
		try (PreparedStatement statement = connection
		        .prepareStatement("UPDATE " + TABLE + " SET last_seen = ?, ways = ?, answers = ? WHERE uuid = ?")) {
			statement.setTimestamp(1, seconds(line.last));
			statement.setInt(2, line.ways);
			statement.setInt(3, line.answers);
			statement.setString(4, line.uuid);
			// A line that the clean-up removed is not written again.
			return statement.executeUpdate() > 0 || line.written;
		}
	}

	private static void insert(Connection connection, ViewLine line, String facility) throws SQLException {
		try (PreparedStatement statement = connection.prepareStatement("INSERT INTO " + TABLE
		        + " (uuid, user_id, patient_id, encounter_id, encounter_type_id, roles, location_id, facility_id, ways, answers, "
		        + "first_seen, last_seen) VALUES (?, ?, ?, ?, ?, ?, ?, (SELECT location_id FROM location WHERE uuid = ?), ?, ?, ?, ?)")) {
			statement.setString(1, line.uuid);
			statement.setInt(2, line.user);
			statement.setInt(3, line.patient);
			set(statement, 4, line.encounter);
			set(statement, 5, line.encounterType);
			statement.setString(6, line.roles);
			set(statement, 7, line.location);
			statement.setString(8, facility);
			statement.setInt(9, line.ways);
			statement.setInt(10, line.answers);
			statement.setTimestamp(11, seconds(line.first));
			statement.setTimestamp(12, seconds(line.last));
			statement.executeUpdate();
		}
	}

	private static void set(PreparedStatement statement, int index, Integer value) throws SQLException {
		if (value == null) {
			statement.setNull(index, Types.INTEGER);
		} else {
			statement.setInt(index, value);
		}
	}

	/** The column holds whole seconds, and a database can round up. */
	private static Timestamp seconds(long millis) {
		return new Timestamp(millis / 1000 * 1000);
	}

	/** Whether the database and the table can be used. */
	@Transactional(readOnly = true)
	public boolean answers() {
		try {
			return sessionFactory.getCurrentSession().doReturningWork(connection -> {
				try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM " + TABLE + " WHERE view_log_id = 0")) {
					statement.executeQuery().close();
					return true;
				}
			});
		}
		catch (RuntimeException e) {
			return false;
		}
	}

	/** A whole number above zero from a setting, or what holds without it. */
	public int number(String property, int otherwise) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		String value;
		try {
			value = StringUtils.trimToNull(Context.getAdministrationService().getGlobalProperty(property));
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
		if (value == null) {
			return otherwise;
		}
		if (value.matches("[1-9][0-9]{0,4}")) {
			return Integer.parseInt(value);
		}
		if (!"0".equals(value)) {
			log.warn("{} is not a whole number. {} is used", property, otherwise);
		}
		return otherwise;
	}

	/**
	 * Tells the administrators, as an alert and in the audit log.
	 *
	 * @param count the answers that are missing, or 0 when writing fails and is tried again
	 */
	@Transactional
	public void tell(long count, Date since) {
		String text = count > 0 ? "The log of opened records misses " + count + " answers since " + format(since) + "."
		        : "The log of opened records cannot be written since " + format(since) + ". It is tried again.";
		String[] needed = { PrivilegeConstants.MANAGE_ALERTS, PrivilegeConstants.GET_USERS, PrivilegeConstants.GET_ROLES };
		for (String privilege : needed) {
			Context.addProxyPrivilege(privilege);
		}
		try {
			Alert alert = new Alert(text, Context.getUserService().getUsersByRole(new Role(RoleConstants.SUPERUSER)));
			alert.setSatisfiedByAny(true);
			alert.setCreator(Context.getUserService().getUserByUuid(Daemon.getDaemonUserUuid()));
			Context.getAlertService().saveAlert(alert);
		}
		finally {
			for (String privilege : needed) {
				Context.removeProxyPrivilege(privilege);
			}
		}
		// The audit log is a module of its own, and can be missing on a server.
		if (Context.getRegisteredComponent("liberiaemr.AuditLogStore", AuditLogStore.class).isAvailable()) {
			Map<String, Object> details = new LinkedHashMap<String, Object>();
			details.put("missing", count);
			details.put("since", format(since));
			audit.record(GAP_EVENT, TABLE, null, details, new Date());
		}
	}

	// --- clean-up ----------------------------------------------------------------------------------

	/**
	 * Removes some lines that ended before the given day.
	 *
	 * @return how many; the caller goes on until there are none
	 */
	@Transactional
	public int clean(final Date before) {
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			// A server whose clock is far ahead would remove everything.
			try (PreparedStatement newer = connection.prepareStatement("SELECT 1 FROM " + TABLE + " WHERE first_seen >= ? LIMIT 1")) {
				newer.setTimestamp(1, seconds(before.getTime()));
				try (ResultSet rs = newer.executeQuery()) {
					if (!rs.next()) {
						return 0;
					}
				}
			}
			List<Long> old = new ArrayList<Long>();
			try (PreparedStatement select = connection.prepareStatement("SELECT view_log_id FROM " + TABLE
			        + " WHERE first_seen < ? AND last_seen < ? ORDER BY first_seen LIMIT " + CLEANUP_BATCH)) {
				select.setTimestamp(1, seconds(before.getTime()));
				select.setTimestamp(2, seconds(before.getTime()));
				try (ResultSet rs = select.executeQuery()) {
					while (rs.next()) {
						old.add(rs.getLong(1));
					}
				}
			}
			try (PreparedStatement delete = connection.prepareStatement("DELETE FROM " + TABLE + " WHERE view_log_id = ?")) {
				for (Long id : old) {
					delete.setLong(1, id);
					delete.addBatch();
				}
				if (!old.isEmpty()) {
					delete.executeBatch();
				}
			}
			return old.size();
		});
	}

	/** Written before the first line goes. If it cannot be, nothing is removed. */
	@Transactional
	public void noteCleanup(Date before, int days) {
		Map<String, Object> details = new LinkedHashMap<String, Object>();
		details.put("endedBefore", format(before));
		details.put("retentionDays", days);
		audit.record(CLEANUP_EVENT, TABLE, null, details, new Date());
	}

	// --- reading -----------------------------------------------------------------------------------

	/**
	 * One page, newest first. That somebody looked is written to the audit log first; if it cannot be, nothing is shown.
	 *
	 * @param client a uuid or a whole identifier of a client, or null
	 */
	@Transactional
	public Map<String, Object> list(final AuditLogQuery query, final String client) {
		if (!Context.isAuthenticated() || !Context.hasPrivilege(AuditLogStore.PRIVILEGE)) {
			throw new APIAuthenticationException(AuditLogStore.PRIVILEGE + " is required to read the log of opened records");
		}
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			// An identifier of before a merge is voided, and still leads to the client.
			List<Object[]> named = client == null ? null : rows(connection, "SELECT p.person_id, p.uuid FROM person p "
			        + "JOIN patient a ON a.patient_id = p.person_id WHERE p.uuid = ? UNION SELECT p.person_id, p.uuid FROM person p "
			        + "JOIN patient_identifier i ON i.patient_id = p.person_id WHERE i.identifier = ?", client, client);
			List<Object[]> clients = named == null ? null : withMerged(connection, named);
			List<Object[]> users = query.getUser() == null ? null : rows(connection,
			    "SELECT user_id, uuid FROM users WHERE username = ? OR system_id = ? OR uuid = ?", query.getUser(), query.getUser(),
			    query.getUser());
			noteReading(query, named, clients, users);

			List<Object> values = new ArrayList<Object>();
			StringBuilder where = new StringBuilder(" WHERE (v.encounter_id IS NULL");
			List<Integer> types = readableTypes(connection);
			if (!types.isEmpty()) {
				where.append(" OR v.encounter_type_id IN (").append(StringUtils.join(types, ", ")).append(")");
			}
			where.append(")");
			only(where, "v.patient_id", clients);
			only(where, "v.user_id", users);
			if (query.getToExclusive() != null) {
				where.append(" AND v.first_seen < ?");
				values.add(Timestamp.valueOf(query.getToExclusive()));
			}
			if (query.getFrom() != null) {
				where.append(" AND v.last_seen >= ?");
				values.add(Timestamp.valueOf(query.getFrom()));
			}
			values.add(query.getLimit() + 1);
			values.add(query.getStartIndex());
			List<Map<String, Object>> lines = lines(connection, where.toString(), values);
			Map<String, Object> page = new LinkedHashMap<String, Object>();
			page.put("startIndex", query.getStartIndex());
			page.put("limit", query.getLimit());
			page.put("hasMore", lines.size() > query.getLimit());
			page.put("results", lines.subList(0, Math.min(lines.size(), query.getLimit())));
			return page;
		});
	}

	/** These clients, and the records that were merged into theirs, also over several merges. */
	private static List<Object[]> withMerged(Connection connection, List<Object[]> clients) throws SQLException {
		Map<Object, Object[]> all = new LinkedHashMap<Object, Object[]>();
		Deque<Object[]> open = new ArrayDeque<Object[]>(clients);
		while (!open.isEmpty()) {
			Object[] next = open.remove();
			if (all.put(next[0], next) == null) {
				open.addAll(rows(connection, "SELECT p.person_id, p.uuid FROM person_merge_log m JOIN person p "
				        + "ON p.person_id = m.loser_person_id WHERE m.voided = ? AND m.winner_person_id = ?", false, next[0]));
			}
		}
		return new ArrayList<Object[]>(all.values());
	}

	/** Who looked for what, by uuid. What was typed is not kept. */
	private void noteReading(AuditLogQuery query, List<Object[]> named, List<Object[]> clients, List<Object[]> users) {
		Map<String, Object> details = new LinkedHashMap<String, Object>();
		details.put("clients", clients == null ? "all" : uuids(clients));
		details.put("users", users == null ? "all" : uuids(users));
		details.put("from", String.valueOf(query.getFrom()));
		details.put("to", String.valueOf(query.getToExclusive()));
		details.put("startIndex", query.getStartIndex());
		audit.record(READ_EVENT, named != null && named.size() == 1 ? (String) named.get(0)[1] : TABLE,
		    Context.getAuthenticatedUser(), details, new Date());
	}

	private static List<Object> uuids(List<Object[]> rows) {
		List<Object> uuids = new ArrayList<Object>();
		for (Object[] row : rows) {
			uuids.add(row[1]);
		}
		return uuids;
	}

	private static void only(StringBuilder where, String column, List<Object[]> rows) {
		if (rows == null) {
			return;
		}
		List<Object> ids = new ArrayList<Object>();
		for (Object[] row : rows) {
			ids.add(row[0]);
		}
		// Numbers from our own query above.
		where.append(" AND ").append(column).append(" IN (").append(ids.isEmpty() ? "-1" : StringUtils.join(ids, ", ")).append(")");
	}

	/** The types of the records that this reader may view. A type that has lost its view privilege is not among them. */
	private static List<Integer> readableTypes(Connection connection) throws SQLException {
		List<Integer> types = new ArrayList<Integer>();
		for (Object[] row : rows(connection,
		    "SELECT encounter_type_id, view_privilege FROM encounter_type WHERE view_privilege IS NOT NULL")) {
			if (Context.hasPrivilege((String) row[1])) {
				types.add((Integer) row[0]);
			}
		}
		return types;
	}

	private static List<Object[]> rows(Connection connection, String sql, Object... values) throws SQLException {
		List<Object[]> rows = new ArrayList<Object[]>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < values.length; i++) {
				statement.setObject(i + 1, values[i]);
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					rows.add(new Object[] { rs.getInt(1), rs.getString(2) });
				}
			}
		}
		return rows;
	}

	private static List<Map<String, Object>> lines(Connection connection, String where, List<Object> values) throws SQLException {
		String sql = "SELECT v.uuid, u.uuid, u.username, u.system_id, p.uuid, e.uuid, t.uuid, t.name, v.roles, l.name, f.name, "
		        + "v.ways, v.answers, v.first_seen, v.last_seen FROM " + TABLE + " v LEFT JOIN users u ON u.user_id = v.user_id "
		        + "LEFT JOIN person p ON p.person_id = v.patient_id LEFT JOIN encounter e ON e.encounter_id = v.encounter_id "
		        + "LEFT JOIN encounter_type t ON t.encounter_type_id = v.encounter_type_id "
		        + "LEFT JOIN location l ON l.location_id = v.location_id LEFT JOIN location f ON f.location_id = v.facility_id" + where
		        + " ORDER BY v.first_seen DESC, v.view_log_id DESC LIMIT ? OFFSET ?";
		ModuleRecordClassifier classifier = new ModuleRecordClassifier();
		List<Map<String, Object>> lines = new ArrayList<Map<String, Object>>();
		try (PreparedStatement statement = connection.prepareStatement(sql)) {
			for (int i = 0; i < values.size(); i++) {
				statement.setObject(i + 1, values.get(i));
			}
			try (ResultSet rs = statement.executeQuery()) {
				while (rs.next()) {
					Map<String, Object> user = new LinkedHashMap<String, Object>();
					user.put("uuid", rs.getString(2));
					user.put("username", rs.getString(3));
					user.put("systemId", rs.getString(4));
					Map<String, Object> line = new LinkedHashMap<String, Object>();
					line.put("uuid", rs.getString(1));
					line.put("user", user);
					line.put("patientUuid", rs.getString(5));
					line.put("encounterUuid", rs.getString(6));
					line.put("record", rs.getString(8));
					line.put("module", module(classifier, rs.getString(7)));
					line.put("roles", rs.getString(9));
					line.put("location", rs.getString(10));
					line.put("facility", rs.getString(11));
					line.put("ways", ways(rs.getInt(12)));
					line.put("answers", rs.getInt(13));
					line.put("first", format(rs.getTimestamp(14)));
					line.put("last", format(rs.getTimestamp(15)));
					lines.add(line);
				}
			}
		}
		return lines;
	}

	private static String module(ModuleRecordClassifier classifier, String type) {
		for (ModuleAccess module : type == null ? new ModuleAccess[0] : ModuleAccess.values()) {
			if (classifier.encounterTypes(module).contains(type)) {
				return module.name();
			}
		}
		return null;
	}

	private static List<String> ways(int sum) {
		List<String> ways = new ArrayList<String>();
		String[] names = { "PAGE", "REST", "FHIR", "EXPORT", "OLDER" };
		for (int i = 0; i < names.length; i++) {
			if ((sum & (1 << i)) != 0) {
				ways.add(names[i]);
			}
		}
		return ways;
	}

	private static String format(Date date) {
		return date == null ? null : new SimpleDateFormat(AuditLogStore.DATE_FORMAT).format(date);
	}
}
