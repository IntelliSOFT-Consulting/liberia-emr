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

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.SessionFactory;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.PasswordException;
import org.openmrs.api.UserService;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.LoginCredential;
import org.openmrs.util.PrivilegeConstants;
import org.openmrs.util.Security;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * How old a password may become, and which earlier passwords cannot be chosen again (LE-711).
 *
 * <p>OpenMRS keeps one password for an account, and no date that is only the password's: {@code users.date_changed} also
 * moves when the account is edited. So the last passwords are kept in {@code liberiaemr_password}, as the salted hashes
 * that OpenMRS made, with the date from which each is counted. The table is written past Hibernate, so the audit log does
 * not see it, and it is not in {@code eip.watchedTables}.
 *
 * <p>Nothing here marks an account. Whether a password is too old is asked when its owner signs in, so a clock that was
 * wrong leaves nothing behind. See {@link #settle} for the clock, and for passwords that were there before the limit.
 */
public final class PasswordAge {
	/** Days a password can be used. 0 turns the limit off. */
	public static final String GP_DAYS = "liberiaemr.password.expiryDays";
	/** Days before the end on which its owner is told. */
	public static final String GP_NOTICE = "liberiaemr.password.noticeDays";
	/** How many of the last passwords cannot be chosen again, the present one included. 0 turns it off. */
	public static final String GP_LAST = "liberiaemr.password.history";
	/** User names or system ids of accounts that services sign in with, divided by commas. Their passwords do not end. */
	public static final String GP_SERVICES = "liberiaemr.password.serviceAccounts";
	/** The methods of UserService that set a password. */
	static final Set<String> SETTERS;
	static {
		Set<String> setters = new HashSet<>(PasswordCharacters.SETTERS);
		setters.add("changeHashedPassword");
		SETTERS = Collections.unmodifiableSet(setters);
	}
	static final long HOUR = 3600_000L;
	static final long DAY = 24 * HOUR;
	/** A clock that moved on by more than this was wrong, or the server was off. */
	static final long GAP = 14 * DAY;
	/** A clock that went back is believed after this time. */
	static final long BELIEVED = 7 * DAY;
	/** More passwords than are ever kept for one user. */
	private static final int MANY = 100000;
	private static final Log log = LogFactory.getLog(PasswordAge.class);
	/** Changed by tests only. */
	static volatile LongSupplier clock = System::currentTimeMillis;

	private PasswordAge() { }

	/** The new password is one of the last ones. */
	public static final class UsedBefore extends PasswordException {
		private static final long serialVersionUID = 1L;

		public UsedBefore(int last) {
			super(last == 1 ? "The new password must be different from the present one. Please choose another password."
			        : "The new password must not be one of your last " + last + " passwords. Please choose another password.");
		}
	}

	/** Until when a password can be used. */
	public static final class Due {
		public final Date on;
		/** Begun days until then. 0 when it is over. */
		public final long daysLeft;
		public final boolean passed;
		/** Whether its owner is to be told. */
		public final boolean soon;

		Due(long from, int days, int notice, long today) {
			long end = from + days * DAY;
			on = new Date(end);
			passed = today >= end;
			daysLeft = passed ? 0 : (end - today + DAY - 1) / DAY;
			soon = !passed && daysLeft <= notice;
		}
	}

	/**
	 * Null when the password of this user does not end. A failure is logged and does not keep anybody from signing in.
	 */
	public static Due due(User user) {
		if (user == null || user.getUserId() == null) { return null; }
		try {
			int days = days();
			if (days == 0 || service(services(), user.getUsername(), user.getSystemId())) { return null; }
			return inTransaction(connection -> due(connection, user.getUserId(), days));
		}
		catch (RuntimeException e) {
			log.error("The age of the password of user " + user.getUserId() + " could not be read", e);
			return null;
		}
	}

	private static Due due(Connection connection, int user, int days) throws SQLException {
		long today = today(connection, days);
		Stored present = present(connection, user);
		if (present == null) { return null; }
		Stored kept = latest(connection, user, false);
		if (!present.same(kept)) {
			// Set past OpenMRS, or not seen before. Looked at again, because another sign-in may have noted it just now.
			if (state(connection, true) == null) { restore(connection); }
			kept = latest(connection, user, true);
			if (!present.same(kept)) {
				insert(connection, user, present, false, today);
				kept = latest(connection, user, true);
			}
		}
		return new Due(kept.from, days, notice(days), today);
	}

	/** Every account that can sign in, for an administrator. Holds no hash. */
	public static List<Map<String, Object>> accounts() {
		int days = days();
		Set<String> services = services();
		return inTransaction(connection -> {
			long today = days > 0 ? today(connection, days) : now();
			List<Map<String, Object>> accounts = new ArrayList<>();
			for (Account account : all(connection)) {
				boolean known = account.present.same(account.kept);
				boolean service = service(services, account.username, account.systemId);
				Map<String, Object> shown = new LinkedHashMap<>();
				shown.put("uuid", account.uuid);
				shown.put("username", account.username);
				shown.put("systemId", account.systemId);
				shown.put("serviceAccount", service);
				Date set = known ? account.kept.set : null;
				shown.put("dateSet", set);
				shown.put("ageInDays", set == null ? null : Math.max(0, (today - set.getTime()) / DAY));
				Due due = days > 0 && !service ? new Due(known ? account.kept.from : today, days, notice(days), today) : null;
				shown.put("mustChangeOn", due == null ? null : due.on);
				shown.put("daysLeft", due == null ? null : due.daysLeft);
				accounts.add(shown);
			}
			return accounts;
		});
	}

	// --- the settings -----------------------------------------------------------------------------------

	public static int days() { return number(GP_DAYS, 0, 90); }

	private static int last() { return number(GP_LAST, 0, 3); }

	/** The first day on which one of many passwords ends, whatever the notice is: services have to be named before that. */
	private static long start(int days) { return Math.max(1, Math.min(14, days - 1)) * DAY; }

	/** At least one day is left for the change itself. */
	private static int notice(int days) { return Math.min(number(GP_NOTICE, 14, 14), days - 1); }

	/** A value that is no number does not turn a rule off. */
	private static int number(String property, int unset, int unreadable) {
		String value = setting(property);
		if (value.isEmpty()) { return unset; }
		try { return Math.max(0, Math.min(36500, Integer.parseInt(value))); }
		catch (NumberFormatException e) {
			log.error(property + " is not a number. " + unreadable + " is used");
			return unreadable;
		}
	}

	private static Set<String> services() {
		Set<String> names = new HashSet<>();
		for (String name : setting(GP_SERVICES).split(",")) { names.add(name.trim().toLowerCase(Locale.ROOT)); }
		names.remove("");
		return names;
	}

	/** Whether a service signs in with this account, by {@link #GP_SERVICES}. */
	static boolean service(User user) { return service(services(), user.getUsername(), user.getSystemId()); }

	private static boolean service(Set<String> services, String username, String systemId) {
		return username != null && services.contains(username.toLowerCase(Locale.ROOT))
		        || systemId != null && services.contains(systemId.toLowerCase(Locale.ROOT));
	}

	static String setting(String property) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			String value = Context.getAdministrationService().getGlobalProperty(property, "");
			return value == null ? "" : value.trim();
		}
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
	}

	/** In whole seconds, as the tables keep it. */
	private static long now() { return clock.getAsLong() / 1000 * 1000; }

	// --- the day ------------------------------------------------------------------------------------------

	/** What the server has seen of the clock, and the limit it was applied with. */
	private static final class State {
		Long seen;
		Long back;
		int days;
	}

	/** The time that ages are counted to. */
	private static long today(Connection connection, int days) throws SQLException {
		long now = now();
		State state = state(connection, false);
		if (state == null) { restore(connection); }
		else if (state.days == days && state.seen != null) {
			if (state.back == null && now >= state.seen && now - state.seen < HOUR) { return now; }
			if (state.back != null && now >= state.back && now < state.seen && now - state.back < BELIEVED) { return state.seen; }
		}
		return settle(connection, state(connection, true), days, now);
	}

	/**
	 * Keeps a whole facility from being asked on one day. Passwords that the limit would end together only because the
	 * limit is new or shorter, because the server was off, or because its clock was wrong, get days of their own: one
	 * after the other, the first after 14 days, and closer when there are more of them than days in the limit. A
	 * password that had ended already stays as it is.
	 *
	 * <p>When the clock goes back, as on a server whose battery is empty, the last day that was seen goes on. After a
	 * week the clock is believed.
	 */
	private static long settle(Connection connection, State state, int days, long now) throws SQLException {
		long seen = state.seen == null ? now : state.seen;
		long today = now;
		Long back = null;
		boolean believed = false;
		if (now < seen) {
			back = state.back == null || now < state.back ? Long.valueOf(now) : state.back;
			if (now - back < BELIEVED) { today = seen; }
			else {
				back = null;
				believed = true;
			}
		}
		boolean changed = days != state.days;
		if (changed || believed || now - seen > GAP) {
			long soon = changed ? today + start(days) : today;
			List<Account> together = new ArrayList<>();
			for (Account account : all(connection)) {
				boolean known = account.present.same(account.kept);
				if (!known) {
					// Without a limit nothing was noted. Otherwise it is noted when its owner signs in.
					if (state.days == 0) { together.add(account); }
					continue;
				}
				boolean ended = state.days > 0 && account.kept.from + state.days * DAY <= seen;
				if (account.kept.from > today || !ended && account.kept.from + days * DAY <= soon) { together.add(account); }
			}
			long first = today + start(days);
			long step = Math.min(DAY, (today + days * DAY - first) / Math.max(1, together.size()));
			for (int i = 0; i < together.size(); i++) {
				Account account = together.get(i);
				long from = first + step * i - days * DAY;
				if (account.present.same(account.kept)) {
					update(connection, "UPDATE liberiaemr_password SET counted_from = ? WHERE password_id = ?", new Timestamp(from), account.kept.id);
				}
				else { insert(connection, account.id, account.present, false, from); }
			}
			if (!together.isEmpty()) { log.info(together.size() + " passwords were given days of their own within the limit of " + days + " days"); }
		}
		update(connection, "UPDATE liberiaemr_password_state SET last_seen = ?, back_since = ?, applied_days = ? WHERE state_id = 1",
		    new Timestamp(today), back == null ? null : new Timestamp(back), days);
		return today;
	}

	// --- a new password -------------------------------------------------------------------------------------

	/**
	 * Refuses one of the last passwords, and notes the new one, in the transaction of the change. It is compared after
	 * OpenMRS has accepted the change, so that only who may set a password learns anything. A refusal rolls it back.
	 */
	static final class Changed implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			int last = last();
			int days = days();
			if (last == 0 && days == 0) { return invocation.proceed(); }
			String method = invocation.getMethod().getName();
			Object[] sent = invocation.getArguments();
			User user = owner(method, sent);
			boolean exists = user != null && user.getUserId() != null;
			List<Stored> before = exists ? inTransaction(connection -> last(connection, user.getUserId(), Math.max(1, last)))
			        : Collections.<Stored> emptyList();
			Object result = invocation.proceed();
			User changed = "createUser".equals(method) ? (User) result : user;
			if (changed == null || changed.getUserId() == null) { return result; }
			LoginCredential credential = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
			        .get(LoginCredential.class, changed.getUserId());
			if (credential == null || credential.getHashedPassword() == null) { return result; }
			Stored present = new Stored(credential.getHashedPassword(), credential.getSalt());
			String typed = "changeHashedPassword".equals(method) ? null : (String) sent[sent.length - 1];
			for (int i = 0; i < Math.min(last, before.size()); i++) {
				if (typed == null ? before.get(i).same(present) : before.get(i).is(typed)) { throw new UsedBefore(last); }
			}
			inTransaction(connection -> {
				note(connection, changed.getUserId(), before.isEmpty() ? null : before.get(0), present, last, days);
				return null;
			});
			return result;
		}

		private static User owner(String method, Object[] sent) {
			if (sent[0] instanceof User) { return (User) sent[0]; }
			if (!"changePasswordUsingActivationKey".equals(method)) { return Context.getAuthenticatedUser(); }
			Context.addProxyPrivilege(PrivilegeConstants.GET_USERS);
			try { return Context.getService(UserService.class).getUserByActivationKey((String) sent[0]); }
			catch (APIException unknown) { return null; }
			finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_USERS); }
		}
	}

	/**
	 * Takes no lock on the rows of a user. On MariaDB a lock for a user without rows also covers the place where the rows
	 * of the next new user go, so two new users at the same moment would wait for each other.
	 */
	static void note(Connection connection, int user, Stored before, Stored present, int last, int days) throws SQLException {
		long today = days > 0 ? today(connection, days) : now();
		Stored kept = latest(connection, user, false);
		// The call that OpenMRS makes to itself has noted it.
		if (present.same(kept)) { return; }
		if (before != null && !before.same(kept)) { insert(connection, user, before, false, today); }
		insert(connection, user, present, true, today);
		List<Stored> all = kept(connection, user, MANY, false);
		for (Stored old : all.subList(Math.min(all.size(), Math.max(1, last)), all.size())) {
			update(connection, "DELETE FROM liberiaemr_password WHERE password_id = ?", old.id);
		}
	}

	// --- the tables ------------------------------------------------------------------------------------------

	/** A password as OpenMRS stores it. */
	static final class Stored {
		final String hash;
		final String salt;
		int id;
		long from;
		Date set;

		Stored(String hash, String salt) {
			this.hash = hash;
			this.salt = salt;
		}

		boolean same(Stored other) { return other != null && hash.equals(other.hash) && String.valueOf(salt).equals(String.valueOf(other.salt)); }

		boolean is(String typed) { return Security.hashMatches(hash, typed + salt); }
	}

	private static final class Account {
		int id;
		String uuid;
		String username;
		String systemId;
		Stored present;
		Stored kept;
	}

	interface Work<T> { T in(Connection connection) throws SQLException; }

	/** In the transaction of the caller, or in one of its own. Reads and writes without flushing the caller's edits. */
	static <T> T inTransaction(Work<T> work) {
		PlatformTransactionManager manager = Context.getRegisteredComponent("transactionManager", PlatformTransactionManager.class);
		SessionFactory factory = Context.getRegisteredComponents(SessionFactory.class).get(0);
		return new TransactionTemplate(manager).execute(status -> factory.getCurrentSession().doReturningWork(work::in));
	}

	private static State state(Connection connection, boolean lock) throws SQLException {
		try (PreparedStatement select = connection.prepareStatement(
		    "SELECT last_seen, back_since, applied_days FROM liberiaemr_password_state WHERE state_id = 1" + (lock ? " FOR UPDATE" : ""));
		        ResultSet row = select.executeQuery()) {
			if (!row.next()) { return null; }
			State state = new State();
			state.seen = time(row.getTimestamp(1));
			state.back = time(row.getTimestamp(2));
			state.days = row.getInt(3);
			return state;
		}
	}

	/** The one row was lost, for example with a restored table. It starts again as after an upgrade. */
	private static void restore(Connection connection) throws SQLException {
		log.warn("liberiaemr_password_state was empty. The row is made again");
		try { update(connection, "INSERT INTO liberiaemr_password_state (state_id, applied_days) VALUES (1, 0)"); }
		catch (SQLIntegrityConstraintViolationException another) { log.debug("Another request has made it"); }
	}

	private static Long time(Timestamp value) { return value == null ? null : value.getTime(); }

	static boolean isPresent(User user, String typed) {
		Stored present = inTransaction(connection -> present(connection, user.getUserId()));
		return present != null && present.is(typed);
	}

	/** The password that the user signs in with. Null for an account without one. */
	private static Stored present(Connection connection, int user) throws SQLException {
		try (PreparedStatement select = connection.prepareStatement("SELECT password, salt FROM users WHERE user_id = ?")) {
			select.setInt(1, user);
			try (ResultSet row = select.executeQuery()) {
				return row.next() && row.getString(1) != null && !row.getString(1).isEmpty() ? new Stored(row.getString(1), row.getString(2)) : null;
			}
		}
	}

	private static Stored latest(Connection connection, int user, boolean lock) throws SQLException {
		List<Stored> found = kept(connection, user, 1, lock);
		return found.isEmpty() ? null : found.get(0);
	}

	/** The newest first. */
	private static List<Stored> kept(Connection connection, int user, int count, boolean lock) throws SQLException {
		List<Stored> found = new ArrayList<>();
		try (PreparedStatement select = connection.prepareStatement("SELECT password_id, password_hash, salt, counted_from, date_set "
		        + "FROM liberiaemr_password WHERE user_id = ? ORDER BY password_id DESC LIMIT " + count + (lock ? " FOR UPDATE" : ""))) {
			select.setInt(1, user);
			try (ResultSet row = select.executeQuery()) {
				while (row.next()) { found.add(stored(row, 1)); }
			}
		}
		return found;
	}

	private static Stored stored(ResultSet row, int first) throws SQLException {
		Stored stored = new Stored(row.getString(first + 1), row.getString(first + 2));
		stored.id = row.getInt(first);
		stored.from = row.getTimestamp(first + 3).getTime();
		Timestamp set = row.getTimestamp(first + 4);
		stored.set = set == null ? null : new Date(set.getTime());
		return stored;
	}

	/** The present password and the ones before it. */
	private static List<Stored> last(Connection connection, int user, int count) throws SQLException {
		List<Stored> found = kept(connection, user, count, false);
		Stored present = present(connection, user);
		if (present != null && (found.isEmpty() || !present.same(found.get(0)))) { found.add(0, present); }
		return found;
	}

	private static List<Account> all(Connection connection) throws SQLException {
		List<Account> accounts = new ArrayList<>();
		try (PreparedStatement select = connection.prepareStatement("SELECT u.user_id, u.uuid, u.username, u.system_id, u.password, u.salt, "
		        + "p.password_id, p.password_hash, p.salt, p.counted_from, p.date_set FROM users u LEFT JOIN liberiaemr_password p "
		        + "ON p.password_id = (SELECT MAX(q.password_id) FROM liberiaemr_password q WHERE q.user_id = u.user_id) "
		        + "WHERE u.retired = ? AND u.password IS NOT NULL AND u.password <> '' ORDER BY u.user_id")) {
			select.setBoolean(1, false);
			try (ResultSet row = select.executeQuery()) {
				while (row.next()) {
					Account account = new Account();
					account.id = row.getInt(1);
					account.uuid = row.getString(2);
					account.username = row.getString(3);
					account.systemId = row.getString(4);
					account.present = new Stored(row.getString(5), row.getString(6));
					account.kept = row.getString(8) == null ? null : stored(row, 7);
					accounts.add(account);
				}
			}
		}
		return accounts;
	}

	private static void insert(Connection connection, int user, Stored password, boolean setNow, long from) throws SQLException {
		update(connection, "INSERT INTO liberiaemr_password (user_id, password_hash, salt, date_set, counted_from) VALUES (?, ?, ?, ?, ?)",
		    user, password.hash, password.salt, setNow ? new Timestamp(from) : null, new Timestamp(from));
	}

	static int update(Connection connection, String sql, Object... values) throws SQLException {
		try (PreparedStatement update = connection.prepareStatement(sql)) {
			for (int i = 0; i < values.length; i++) {
				if (values[i] == null) { update.setNull(i + 1, sql.startsWith("INSERT") && i == 2 ? java.sql.Types.VARCHAR : java.sql.Types.TIMESTAMP); }
				else { update.setObject(i + 1, values[i]); }
			}
			return update.executeUpdate();
		}
	}
}
