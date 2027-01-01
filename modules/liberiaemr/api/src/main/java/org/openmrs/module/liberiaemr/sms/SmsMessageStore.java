/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sms;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.hibernate.jdbc.ReturningWork;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The send record, liberiaemr_sms_message (liquibase.xml): what was sent when, through whom and with
 * what outcome, with a masked number and never the text. Not in eip.watchedTables, so it is not synced.
 * <p>
 * Every write is its own transaction. The row must be saved before the request goes out, whatever the
 * caller's transaction does later: it is what stops a second message after a crash.
 */
@Component("liberiaemr.SmsMessageStore")
public class SmsMessageStore {

	/** A stored row. Public because Spring's proxy of this class is loaded by another class loader. */
	public static final class Row {

		int id;

		String uuid;

		String provider;

		String maskedNumber;

		SmsStatus status;

		String reason;

		String providerMessageId;

		int attempts;

		Date nextAttempt;
	}

	@Autowired
	private DbSessionFactory sessionFactory;

	/** @return the row of this key, or null */
	@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
	public Row find(final String keyHash) {
		return work(connection -> {
			try (PreparedStatement select = connection.prepareStatement("SELECT message_id, uuid, provider, "
			        + "masked_number, status, reason, provider_message_id, attempts, date_next_attempt "
			        + "FROM liberiaemr_sms_message WHERE message_key = ?")) {
				select.setString(1, keyHash);
				try (ResultSet found = select.executeQuery()) {
					if (!found.next()) {
						return null;
					}
					Row row = new Row();
					row.id = found.getInt(1);
					row.uuid = found.getString(2);
					row.provider = found.getString(3);
					row.maskedNumber = found.getString(4);
					row.status = SmsStatus.valueOf(found.getString(5));
					row.reason = found.getString(6);
					row.providerMessageId = found.getString(7);
					row.attempts = found.getInt(8);
					row.nextAttempt = found.getTimestamp(9);
					return row;
				}
			}
		});
	}

	/**
	 * Records a first attempt, before it is made. The unique key refuses a second row.
	 *
	 * @param requestedBy the user's id, or null for a job
	 */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void insert(final String keyHash, final String uuid, final SmsPurpose purpose, final String provider,
	        final String maskedNumber, final Integer requestedBy, final Date now) {
		work(connection -> {
			try (PreparedStatement insert = connection.prepareStatement("INSERT INTO liberiaemr_sms_message "
			        + "(uuid, message_key, purpose, provider, masked_number, status, attempts, requested_by, "
			        + "date_created, date_last_attempt) VALUES (?, ?, ?, ?, ?, ?, 1, ?, ?, ?)")) {
				insert.setString(1, uuid);
				insert.setString(2, keyHash);
				insert.setString(3, purpose.name());
				insert.setString(4, provider);
				insert.setString(5, maskedNumber);
				insert.setString(6, SmsStatus.SENDING.name());
				if (requestedBy == null) {
					insert.setNull(7, Types.INTEGER);
				} else {
					insert.setInt(7, requestedBy);
				}
				insert.setTimestamp(8, new Timestamp(now.getTime()));
				insert.setTimestamp(9, new Timestamp(now.getTime()));
				return insert.executeUpdate();
			}
		});
	}

	/** @return whether this caller may make the next attempt; false when the row is no longer TRY_LATER */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public boolean startNextAttempt(final int id, final String provider, final String maskedNumber, final Date now) {
		return work(connection -> {
			try (PreparedStatement update = connection.prepareStatement("UPDATE liberiaemr_sms_message SET status = ?, "
			        + "attempts = attempts + 1, provider = ?, masked_number = ?, reason = NULL, date_last_attempt = ?, "
			        + "date_next_attempt = NULL WHERE message_id = ? AND status = ?")) {
				update.setString(1, SmsStatus.SENDING.name());
				update.setString(2, provider);
				update.setString(3, maskedNumber);
				update.setTimestamp(4, new Timestamp(now.getTime()));
				update.setInt(5, id);
				update.setString(6, SmsStatus.TRY_LATER.name());
				return update.executeUpdate() == 1;
			}
		});
	}

	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public void finish(final String uuid, final SmsStatus status, final String reason, final String providerMessageId,
	        final Date nextAttempt) {
		work(connection -> {
			try (PreparedStatement update = connection.prepareStatement("UPDATE liberiaemr_sms_message SET status = ?, "
			        + "reason = ?, provider_message_id = ?, date_next_attempt = ? WHERE uuid = ?")) {
				update.setString(1, status.name());
				update.setString(2, reason == null || reason.length() <= 100 ? reason : reason.substring(0, 100));
				update.setString(3, providerMessageId);
				update.setTimestamp(4, nextAttempt == null ? null : new Timestamp(nextAttempt.getTime()));
				update.setString(5, uuid);
				return update.executeUpdate();
			}
		});
	}

	/** @param purpose null counts every purpose */
	@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
	public int countSince(final Date since, final SmsPurpose purpose) {
		return work(connection -> {
			try (PreparedStatement count = connection.prepareStatement("SELECT COUNT(*) FROM liberiaemr_sms_message "
			        + "WHERE date_last_attempt > ?" + (purpose == null ? "" : " AND purpose = ?"))) {
				count.setTimestamp(1, new Timestamp(since.getTime()));
				if (purpose != null) {
					count.setString(2, purpose.name());
				}
				try (ResultSet result = count.executeQuery()) {
					result.next();
					return result.getInt(1);
				}
			}
		});
	}

	/** Nobody knows what became of a message that a stopped server was sending. */
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	public int markInterrupted() {
		return work(connection -> {
			try (PreparedStatement update = connection
			        .prepareStatement("UPDATE liberiaemr_sms_message SET status = ?, reason = ? WHERE status = ?")) {
				update.setString(1, SmsStatus.UNKNOWN.name());
				update.setString(2, "server-stopped");
				update.setString(3, SmsStatus.SENDING.name());
				return update.executeUpdate();
			}
		});
	}

	/** @return the newest records first, for an administrator */
	@Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
	public List<Map<String, Object>> latest(final int limit) {
		return work(connection -> {
			try (PreparedStatement select = connection.prepareStatement("SELECT m.uuid, m.purpose, m.provider, "
			        + "m.masked_number, m.status, m.reason, m.provider_message_id, m.attempts, u.username, u.system_id, "
			        + "m.date_created, m.date_last_attempt, m.date_next_attempt FROM liberiaemr_sms_message m "
			        + "LEFT JOIN users u ON u.user_id = m.requested_by ORDER BY m.message_id DESC LIMIT ?")) {
				select.setInt(1, limit);
				List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
				try (ResultSet found = select.executeQuery()) {
					while (found.next()) {
						Map<String, Object> row = new LinkedHashMap<String, Object>();
						row.put("uuid", found.getString(1));
						row.put("purpose", found.getString(2));
						row.put("provider", found.getString(3));
						row.put("to", found.getString(4));
						row.put("status", found.getString(5));
						row.put("reason", found.getString(6));
						row.put("providerMessageId", found.getString(7));
						row.put("attempts", found.getInt(8));
						String username = found.getString(9);
						row.put("requestedBy", username == null || username.isEmpty() ? found.getString(10) : username);
						row.put("created", millis(found.getTimestamp(11)));
						row.put("lastAttempt", millis(found.getTimestamp(12)));
						row.put("nextAttempt", millis(found.getTimestamp(13)));
						rows.add(row);
					}
				}
				return rows;
			}
		});
	}

	private static Long millis(Timestamp time) {
		return time == null ? null : time.getTime();
	}

	private <T> T work(ReturningWork<T> work) {
		return sessionFactory.getCurrentSession().doReturningWork(work);
	}
}
