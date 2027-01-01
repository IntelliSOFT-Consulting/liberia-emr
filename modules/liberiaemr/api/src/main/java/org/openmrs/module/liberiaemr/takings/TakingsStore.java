/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.takings;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList.Sql;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.liberiaemr.moduleaccess.PaymentWriteInterceptor;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The takings of one day, to compare with the money counted (docs/metadata-specs/billing.md, "End of day").
 * They are read from the billing module's tables on every call; nothing is stored.
 *
 * <p>The cashier of a payment is the user who recorded it ({@code creator}), which the server writes. The
 * bill's cashier is the person who made the bill, and the provider on a payment is optional.
 *
 * <p>A user who takes payments reads their own takings. {@value #ALL_PRIVILEGE} reads those of every cashier.
 * The rows are limited in the query, so every total is a total of rows that the caller may read.
 *
 * <p>Clients are not named. The reason of a cancelled payment is free text and is shown as it was entered; that of a
 * refund is not read.
 */
@Component("liberiaemr.TakingsStore")
public class TakingsStore {

	/** Held by the roles that take payments. */
	public static final String OWN_PRIVILEGE = "Manage Cashier Bills";

	public static final String ALL_PRIVILEGE = "View All Cashier Takings";

	static final String GP_CURRENCY = "billing.currencySymbol";

	private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

	@Autowired
	private DbSessionFactory sessionFactory;

	void setSessionFactory(DbSessionFactory sessionFactory) {
		this.sessionFactory = sessionFactory;
	}

	/**
	 * @param day a day in the server's time zone, which is the facility's
	 * @param cashierUuid one cashier's user, or null for all that the caller may read
	 * @throws APIAuthenticationException when the caller may not read takings, or not this cashier's
	 * @throws IllegalArgumentException when a caller who may read every cashier names an unknown user
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> day(final LocalDate day, final String cashierUuid) {
		final User user = Context.getAuthenticatedUser();
		final boolean all = ModulePrivileges.own(ALL_PRIVILEGE);
		if (user == null || !all && !ModulePrivileges.own(OWN_PRIVILEGE)) {
			throw new APIAuthenticationException("You may not read takings");
		}
		if (!all && cashierUuid != null && !cashierUuid.equals(user.getUuid())) {
			throw new APIAuthenticationException("You may read your own takings only");
		}
		final String facility = FacilityList.facilityLocationUuid();
		final String currency = currency();
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			String chosen = all ? cashierUuid : user.getUuid();
			Map<String, String> cashiers = new LinkedHashMap<String, String>();
			if (chosen != null) {
				cashiers.put(chosen, cashierName(connection, chosen));
			}
			// Null only for a caller who may read every cashier: the list to choose from needs them all.
			Integer only = all ? null : user.getUserId();
			List<Map<String, Object>> payments = payments(connection, day, only);
			List<Map<String, Object>> refunds = refunds(connection, day, only);
			for (List<Map<String, Object>> rows : Arrays.asList(payments, refunds)) {
				for (Map<String, Object> row : rows) {
					cashiers.put((String) row.get("cashierUuid"), (String) row.get("cashier"));
				}
			}
			if (chosen != null) {
				payments.removeIf(row -> !chosen.equals(row.get("cashierUuid")));
				refunds.removeIf(row -> !chosen.equals(row.get("cashierUuid")));
			}
			List<Map<String, Object>> taken = new ArrayList<Map<String, Object>>();
			List<Map<String, Object>> voided = new ArrayList<Map<String, Object>>();
			for (Map<String, Object> row : payments) {
				(Boolean.TRUE.equals(row.remove("voided")) ? voided : taken).add(row);
			}

			Map<String, Object> result = new LinkedHashMap<String, Object>();
			result.put("date", day.toString());
			result.put("today", LocalDate.now().toString());
			result.put("readAt", MINUTE.format(LocalDateTime.now()));
			result.put("scope", all ? "all" : "own");
			// For the page, which offers the action. PaymentWriteInterceptor decides again when it is used.
			result.put("mayCancel", ModulePrivileges.own(PaymentWriteInterceptor.CANCEL_PRIVILEGE));
			result.put("facility", facilityName(connection, facility));
			result.put("currency", currency);
			result.put("cashier", chosen);
			result.put("cashiers", options(cashiers));
			result.put("total", total(taken));
			result.put("groups", grouped(taken, "cashPoint", "cashierUuid", "cashier", "mode"));
			result.put("byMode", grouped(taken, "mode"));
			result.put("byCashier", grouped(taken, "cashierUuid", "cashier"));
			result.put("payments", taken);
			result.put("voidedTotal", total(voided));
			result.put("voided", voided);
			result.put("refundedTotal", total(refunds));
			result.put("refunds", refunds);
			return result;
		});
	}

	// --- the queries ------------------------------------------------------------------------------

	/**
	 * The payments recorded on the day, and those that were voided on it. A payment on a voided bill is voided
	 * too. Where there is no voiding date, the date of the last change stands in for it.
	 */
	private static List<Map<String, Object>> payments(Connection connection, LocalDate day, Integer creator)
	        throws SQLException {
		String voidedAt = "CASE WHEN p.voided = 1 THEN COALESCE(p.date_voided, p.date_changed)"
		        + " WHEN b.voided = 1 THEN COALESCE(b.date_voided, b.date_changed) END";
		Timestamp from = Timestamp.valueOf(day.atStartOfDay());
		Timestamp to = Timestamp.valueOf(day.plusDays(1).atStartOfDay());
		Sql sql = new Sql().add("SELECT p.bill_payment_id, p.uuid AS payment_uuid, b.uuid AS bill_uuid, p.date_created, p.amount_tendered, b.receipt_number,"
		        + " CASE WHEN p.voided = 1 OR b.voided = 1 THEN 1 ELSE 0 END AS is_void, " + voidedAt + " AS voided_at,"
		        + " CASE WHEN p.voided = 1 THEN p.void_reason ELSE b.void_reason END AS void_reason,"
		        + " (SELECT v.uuid FROM users v WHERE v.user_id = CASE WHEN p.voided = 1 THEN p.voided_by ELSE b.voided_by END)"
		        + " AS voided_by,"
		        + " CASE WHEN b.adjusted_bill_id IS NOT NULL OR b.status = 'ADJUSTED' THEN 1 ELSE 0 END AS adjusted,"
		        + " cp.name AS cash_point, pm.name AS mode, " + USER_COLUMNS
		        + " FROM cashier_bill_payment p JOIN cashier_bill b ON b.bill_id = p.bill_id"
		        + " JOIN cashier_cash_point cp ON cp.cash_point_id = b.cash_point_id"
		        + " JOIN cashier_payment_mode pm ON pm.payment_mode_id = p.payment_mode_id"
		        + " JOIN users u ON u.user_id = p.creator" + USER_NAME
		        + " WHERE ((p.date_created >= ? AND p.date_created < ?)"
		        + " OR (" + voidedAt + " >= ? AND " + voidedAt + " < ?))", from, to, from, to);
		if (creator != null) {
			sql.add(" AND p.creator = ?", creator);
		}
		sql.add(" ORDER BY p.date_created, p.bill_payment_id");
		Map<Integer, String> references = references(connection, from, to, creator);
		List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				Map<String, Object> row = row(rs, "date_created", "amount_tendered");
				row.put("uuid", rs.getString("payment_uuid"));
				row.put("bill", rs.getString("bill_uuid"));
				row.put("mode", rs.getString("mode"));
				row.put("reference", references.get(rs.getInt("bill_payment_id")));
				row.put("billAdjusted", rs.getInt("adjusted") == 1);
				boolean isVoid = rs.getInt("is_void") == 1;
				row.put("voided", isVoid);
				if (isVoid) {
					String voidedBy = rs.getString("voided_by");
					row.put("voidedAt", minute(rs.getTimestamp("voided_at")));
					row.put("voidedBy", voidedBy == null ? null : cashierName(connection, voidedBy));
					row.put("voidReason", StringUtils.trimToNull(rs.getString("void_reason")));
				}
				rows.add(row);
			}
		}
		return rows;
	}

	/** What was typed in the fields of a payment mode, such as a mobile money reference. Most modes have none. */
	private static Map<Integer, String> references(Connection connection, Timestamp from, Timestamp to, Integer creator)
	        throws SQLException {
		Sql sql = new Sql().add("SELECT a.bill_payment_id, t.name, a.value_reference FROM cashier_bill_payment_attribute a"
		        + " JOIN cashier_payment_mode_attribute_type t"
		        + " ON t.payment_mode_attribute_type_id = a.payment_mode_attribute_type_id"
		        + " JOIN cashier_bill_payment p ON p.bill_payment_id = a.bill_payment_id"
		        + " WHERE p.date_created >= ? AND p.date_created < ?", from, to);
		if (creator != null) {
			sql.add(" AND p.creator = ?", creator);
		}
		sql.add(" ORDER BY a.bill_payment_id, t.attribute_order");
		Map<Integer, String> found = new LinkedHashMap<Integer, String>();
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				String value = StringUtils.trimToNull(rs.getString("value_reference"));
				if (value != null) {
					found.merge(rs.getInt("bill_payment_id"), rs.getString("name") + ": " + value, (a, b) -> a + "; " + b);
				}
			}
		}
		return found;
	}

	/** Refunds paid out on the day, by the user who completed them. The module does not record how they were paid. */
	private static List<Map<String, Object>> refunds(Connection connection, LocalDate day, Integer completer)
	        throws SQLException {
		Sql sql = new Sql().add("SELECT r.date_completed, r.refund_amount, b.receipt_number, cp.name AS cash_point, "
		        + USER_COLUMNS + " FROM bill_refund r JOIN cashier_bill b ON b.bill_id = r.bill_id"
		        + " JOIN cashier_cash_point cp ON cp.cash_point_id = b.cash_point_id"
		        + " JOIN users u ON u.user_id = COALESCE(r.completer_id, r.changed_by, r.creator)" + USER_NAME
		        + " WHERE r.voided = 0 AND r.refund_status = 'COMPLETED' AND r.date_completed >= ? AND r.date_completed < ?",
		    Timestamp.valueOf(day.atStartOfDay()), Timestamp.valueOf(day.plusDays(1).atStartOfDay()));
		if (completer != null) {
			sql.add(" AND u.user_id = ?", completer);
		}
		sql.add(" ORDER BY r.date_completed, r.bill_refund_id");
		List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
		try (PreparedStatement s = sql.prepare(connection); ResultSet rs = s.executeQuery()) {
			while (rs.next()) {
				rows.add(row(rs, "date_completed", "refund_amount"));
			}
		}
		return rows;
	}

	private static final String USER_COLUMNS = "u.uuid AS user_uuid, u.username, u.system_id, pn.given_name, pn.family_name";

	private static final String USER_NAME = " LEFT JOIN person_name pn ON pn.person_name_id = (SELECT n.person_name_id"
	        + " FROM person_name n WHERE n.person_id = u.person_id AND n.voided = 0"
	        + " ORDER BY n.preferred DESC, n.person_name_id LIMIT 1)";

	private static Map<String, Object> row(ResultSet rs, String time, String amount) throws SQLException {
		Map<String, Object> row = new LinkedHashMap<String, Object>();
		row.put("receiptNumber", rs.getString("receipt_number"));
		row.put("time", minute(rs.getTimestamp(time)));
		row.put("cashPoint", rs.getString("cash_point"));
		row.put("cashierUuid", rs.getString("user_uuid"));
		row.put("cashier", name(rs));
		row.put("amount", rs.getBigDecimal(amount).setScale(2, RoundingMode.HALF_UP));
		return row;
	}

	private static String cashierName(Connection connection, String uuid) throws SQLException {
		try (PreparedStatement s = new Sql().add("SELECT " + USER_COLUMNS + " FROM users u" + USER_NAME + " WHERE u.uuid = ?",
		    uuid).prepare(connection); ResultSet rs = s.executeQuery()) {
			if (!rs.next()) {
				throw new IllegalArgumentException("cashier names no user");
			}
			return name(rs);
		}
	}

	/** The user name is added because two cashiers can share a name. A cashier needs no provider record to be named. */
	private static String name(ResultSet rs) throws SQLException {
		String login = StringUtils.defaultIfBlank(rs.getString("username"), rs.getString("system_id"));
		String name = StringUtils.normalizeSpace(StringUtils.defaultString(rs.getString("given_name")) + " "
		        + StringUtils.defaultString(rs.getString("family_name")));
		return name.isEmpty() ? login : name + " (" + login + ")";
	}

	private static String facilityName(Connection connection, String uuid) throws SQLException {
		try (PreparedStatement s = new Sql().add("SELECT name FROM location WHERE uuid = ?", uuid).prepare(connection);
		        ResultSet rs = s.executeQuery()) {
			return rs.next() ? rs.getString(1) : null;
		}
	}

	/** The currency of the receipts. Read as the system: a cashier does not hold Get Global Properties. */
	private static String currency() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			return StringUtils.defaultIfBlank(Context.getAdministrationService().getGlobalProperty(GP_CURRENCY), "LRD").trim();
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	// --- totals -----------------------------------------------------------------------------------

	private static Map<String, Object> total(Collection<Map<String, Object>> rows) {
		Map<String, Object> total = new LinkedHashMap<String, Object>();
		total.put("count", rows.size());
		total.put("amount", rows.stream().map(row -> (BigDecimal) row.get("amount")).reduce(new BigDecimal("0.00"),
		    BigDecimal::add));
		return total;
	}

	/** One total for each different set of these values, in the order of the values. */
	private static List<Map<String, Object>> grouped(List<Map<String, Object>> rows, String... keys) {
		Map<String, List<Map<String, Object>>> groups = new TreeMap<String, List<Map<String, Object>>>();
		for (Map<String, Object> row : rows) {
			StringBuilder key = new StringBuilder();
			for (String name : keys) {
				key.append(row.get(name)).append('\n');
			}
			groups.computeIfAbsent(key.toString(), k -> new ArrayList<Map<String, Object>>()).add(row);
		}
		List<Map<String, Object>> totals = new ArrayList<Map<String, Object>>();
		for (List<Map<String, Object>> group : groups.values()) {
			Map<String, Object> entry = new LinkedHashMap<String, Object>();
			for (String name : keys) {
				entry.put(name, group.get(0).get(name));
			}
			entry.putAll(total(group));
			totals.add(entry);
		}
		return totals;
	}

	private static List<Map<String, Object>> options(Map<String, String> cashiers) {
		List<Map<String, Object>> options = new ArrayList<Map<String, Object>>();
		cashiers.forEach((uuid, name) -> {
			Map<String, Object> option = new LinkedHashMap<String, Object>();
			option.put("uuid", uuid);
			option.put("name", name);
			options.add(option);
		});
		options.sort(Comparator.comparing(option -> String.valueOf(option.get("name")), String.CASE_INSENSITIVE_ORDER));
		return options;
	}

	private static String minute(Timestamp time) {
		return time == null ? null : MINUTE.format(time.toLocalDateTime());
	}
}
