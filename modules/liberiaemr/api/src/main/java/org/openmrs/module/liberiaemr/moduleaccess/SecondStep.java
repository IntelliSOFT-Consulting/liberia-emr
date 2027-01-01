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

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.function.LongSupplier;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.util.PrivilegeConstants;
import org.openmrs.util.Security;

/**
 * A code of an authenticator app after the password (LE-712), off unless {@link #GP_ENABLED} is true. The codes are those
 * of the OpenMRS authentication module ({@link SecondStepCodes}). What it does not have is here: a code works once, wrong
 * codes are limited, and there are recovery codes.
 *
 * <p>The tables {@code liberiaemr_second_step} and {@code liberiaemr_recovery_code} are written past Hibernate, so the
 * audit log does not see them, and they are not in {@code eip.watchedTables}. The secret is encrypted with a key that is
 * only in the settings of the server. Recovery codes are salted hashes. Neither a secret nor a code is ever logged.
 */
public final class SecondStep {
	/** Whether users can set up a second step, and are asked for it. */
	public static final String GP_ENABLED = "liberiaemr.secondStep.enabled";
	/** Names of roles, divided by commas. Who has one of them, also through another role, must set up a second step. */
	public static final String GP_ROLES = "liberiaemr.secondStep.roles";
	/** 16 or 32 bytes in Base64, or the file that holds them. */
	static final String ENV_KEY = "LIBERIAEMR_SECOND_STEP_KEY";
	static final String ENV_KEY_FILE = "LIBERIAEMR_SECOND_STEP_KEY_FILE";
	/** One minute either way, for a phone that is a little slow or fast. */
	static final int ACCEPTED = 2;
	/** Ten minutes either way. Such a code is right at another moment, so a clock is wrong or the code is old. */
	static final int RECOGNISED = 20;
	static final int WRONG_CODES = 5;
	static final int RECOVERY_CODES = 10;
	/** Characters of the hash of a used code that are kept, with a space after them. */
	private static final int MARK = 25;
	private static final long MINUTE = 60_000L;
	/** Without letters and digits that look alike. */
	private static final String LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
	private static final Log log = LogFactory.getLog(SecondStep.class);
	private static final SecureRandom RANDOM = new SecureRandom();
	/** What the request brings, and what came of it. */
	private static final ThreadLocal<Attempt> ATTEMPT = new ThreadLocal<>();
	/** Changed by tests only. */
	static volatile SecondStepCodes codes = new SecondStepCodes();
	static volatile Function<String, String> environment = System::getenv;
	static volatile LongSupplier clock = System::currentTimeMillis;

	private SecondStep() { }

	public enum Outcome { DONE, REQUIRED, WRONG, LATE, USED, LOCKED, UNAVAILABLE }

	/** One request, with the code it brings, if any. */
	public static final class Attempt {
		private final String code;
		private Outcome outcome;
		private long minutes;

		Attempt(String code) { this.code = code; }

		/** Null when no second step was asked for. */
		public Outcome outcome() { return outcome; }

		/** How long to wait, when it is locked. */
		public long minutes() { return minutes; }
	}

	/** Not an error of the program: the sign-in is refused as one with a wrong password is. */
	static final class Refused extends ContextAuthenticationException {
		private static final long serialVersionUID = 1L;

		Refused() { super("The second step of signing in is missing or was refused"); }
	}

	// --- a request ------------------------------------------------------------------------------------------

	public static boolean enabled() { return "true".equalsIgnoreCase(PasswordAge.setting(GP_ENABLED)); }

	/** Before a sign-in, so that it always follows the setting. False when the second step could not be asked for. */
	public static boolean prepare() {
		boolean enabled = enabled();
		try { return codes.use(enabled) == enabled; }
		catch (RuntimeException e) {
			log.error("The second step of signing in is on, and cannot be asked for", e);
			return false;
		}
	}

	public static Attempt begin(String code) {
		Attempt attempt = new Attempt(code == null ? "" : code.trim());
		ATTEMPT.set(attempt);
		return attempt;
	}

	public static void end() { ATTEMPT.remove(); }

	public static Attempt current() { return ATTEMPT.get(); }

	/** After the password was right. Returns when there is no second step, or when it is done. */
	static void check(User user) {
		if (!enabled()) { return; }
		Attempt attempt = ATTEMPT.get() == null ? new Attempt("") : ATTEMPT.get();
		attempt.outcome = null;
		PasswordAge.inTransaction(connection -> {
			Row row = row(connection, user.getUserId(), true);
			if (row != null) { verify(connection, row, attempt); }
			return null;
		});
		// Thrown here, when the count of wrong codes is stored.
		if (attempt.outcome != null && attempt.outcome != Outcome.DONE) { throw new Refused(); }
	}

	/** Checks a code of this user again, for a change of the second step itself. Wrong ones count as at a sign-in. */
	public static Attempt confirm(User user, String code) {
		Attempt attempt = new Attempt(code == null ? "" : code.trim());
		PasswordAge.inTransaction(connection -> {
			Row row = row(connection, user.getUserId(), true);
			if (row == null) { attempt.outcome = Outcome.WRONG; }
			else { verify(connection, row, attempt); }
			return null;
		});
		return attempt;
	}

	private static void verify(Connection connection, Row row, Attempt attempt) throws SQLException {
		long now = clock.getAsLong();
		if (attempt.code.isEmpty()) {
			attempt.outcome = Outcome.REQUIRED;
			return;
		}
		// A clock that went back must not lock for longer than any lock lasts.
		if (row.lockedUntil > now && row.lockedUntil - now <= minutes(Integer.MAX_VALUE) * MINUTE) {
			attempt.outcome = Outcome.LOCKED;
			attempt.minutes = (row.lockedUntil - now + MINUTE - 1) / MINUTE;
			return;
		}
		String typed = attempt.code.replaceAll("[\\s-]", "").toUpperCase(Locale.ROOT);
		attempt.outcome = typed.matches("\\d{6}") ? app(row, typed, now) : recovery(connection, row.user, typed, now) ? Outcome.DONE : Outcome.WRONG;
		if (attempt.outcome == Outcome.DONE) {
			boolean app = typed.length() == 6;
			PasswordAge.update(connection, "UPDATE liberiaemr_second_step SET wrong_codes = 0, locks = 0, locked_until = 0, used_codes = ?, "
			        + "last_code_at = ? WHERE user_id = ?", app ? used(row, now) + mark(typed, row.salt) : row.usedCodes, app ? now : row.lastCodeAt, row.user);
		}
		else if (attempt.outcome == Outcome.WRONG || attempt.outcome == Outcome.LATE) {
			boolean lock = row.wrong + 1 >= WRONG_CODES;
			if (lock) {
				attempt.outcome = Outcome.LOCKED;
				attempt.minutes = minutes(row.locks);
				log.warn("Too many wrong codes for user " + row.user + ". No code is taken for " + attempt.minutes + " minutes");
			}
			PasswordAge.update(connection, "UPDATE liberiaemr_second_step SET wrong_codes = ?, locks = ?, locked_until = ? WHERE user_id = ?",
			    lock ? 0 : row.wrong + 1, lock ? row.locks + 1 : row.locks, lock ? now + attempt.minutes * MINUTE : 0L, row.user);
		}
	}

	/** Five minutes, and twice as long each time, up to about five hours. */
	private static long minutes(int locks) { return 5L << Math.min(locks, 6); }

	private static Outcome app(Row row, String code, long now) {
		String secret;
		try { secret = decrypt(row.secret, row.user); }
		catch (GeneralSecurityException | RuntimeException e) {
			log.error("The second step of user " + row.user + " cannot be read with the key of this server. Recovery codes still work");
			return Outcome.UNAVAILABLE;
		}
		if (codes.matches(secret, code, ACCEPTED)) {
			return used(row, now).contains(mark(code, row.salt)) ? Outcome.USED : Outcome.DONE;
		}
		return codes.matches(secret, code, RECOGNISED) ? Outcome.LATE : Outcome.WRONG;
	}

	/** The codes that were used and could still be in time. More than nine cannot be. */
	private static String used(Row row, long now) {
		if (row.usedCodes == null || Math.abs(now - row.lastCodeAt) >= 5 * MINUTE) { return ""; }
		return row.usedCodes.substring(Math.max(0, row.usedCodes.length() - 9 * MARK));
	}

	private static String mark(String code, String salt) { return hash(code, salt).substring(0, MARK - 1) + " "; }

	private static boolean recovery(Connection connection, int user, String code, long now) throws SQLException {
		try (PreparedStatement select = connection.prepareStatement(
		    "SELECT code_id, code_hash, salt FROM liberiaemr_recovery_code WHERE user_id = ? AND date_used IS NULL")) {
			select.setInt(1, user);
			try (ResultSet row = select.executeQuery()) {
				while (row.next()) {
					if (!hash(code, row.getString(3)).equals(row.getString(2))) { continue; }
					PasswordAge.update(connection, "UPDATE liberiaemr_recovery_code SET date_used = ? WHERE code_id = ?", new Timestamp(now), row.getInt(1));
					log.info("User " + user + " signed in with a recovery code");
					return true;
				}
			}
		}
		return false;
	}

	// --- setting it up ---------------------------------------------------------------------------------------

	/** Whether it can be set up on this server: it is on, has its key, and the authentication module answers. */
	public static boolean available() {
		if (!enabled()) { return false; }
		try { return key() != null && codes.use(true); }
		catch (RuntimeException e) {
			log.error("The second step of signing in is on, and cannot be set up", e);
			return false;
		}
	}

	public static boolean enrolled(User user) {
		return PasswordAge.inTransaction(connection -> row(connection, user.getUserId(), false) != null);
	}

	/**
	 * Whether this user has to set it up before anything else. Accounts of services are left out, and so is everybody while it
	 * cannot be set up on this server: then the role would only keep people from their work.
	 */
	public static boolean required(User user) {
		if (user == null || !enabled()) { return false; }
		Set<String> roles = new HashSet<>();
		for (String role : PasswordAge.setting(GP_ROLES).split(",")) { roles.add(role.trim().toLowerCase(Locale.ROOT)); }
		roles.remove("");
		return !roles.isEmpty() && user.getAllRoles().stream().anyMatch(role -> roles.contains(role.getRole().toLowerCase(Locale.ROOT)))
		        && !PasswordAge.service(user) && !enrolled(user) && available();
	}

	/** A secret for a new phone. It is not stored before a code has confirmed it. */
	public static final class Offer {
		public final String secret;
		public final String qrCode;

		Offer(String secret, String qrCode) {
			this.secret = secret;
			this.qrCode = qrCode;
		}
	}

	public static Offer offer(User user) {
		String secret = codes.newSecret();
		String name = user.getUsername() == null || user.getUsername().isEmpty() ? user.getSystemId() : user.getUsername();
		return new Offer(secret, codes.qrCode(secret, name));
	}

	/**
	 * Stores the secret when the code shows that the phone has it, in place of an earlier one.
	 *
	 * @return the recovery codes, which cannot be read again, or null when the code is not the one of this secret
	 */
	public static List<String> enrol(User user, String secret, String code) {
		String typed = code == null ? "" : code.replaceAll("\\s", "");
		if (!typed.matches("\\d{6}") || !codes.matches(secret, typed, ACCEPTED)) { return null; }
		int id = user.getUserId();
		String encrypted;
		try { encrypted = encrypt(secret, id); }
		catch (GeneralSecurityException e) { throw new IllegalStateException("The secret could not be encrypted", e); }
		String salt = Security.getRandomToken();
		long now = clock.getAsLong();
		return PasswordAge.inTransaction(connection -> {
			remove(connection, id);
			PasswordAge.update(connection, "INSERT INTO liberiaemr_second_step (user_id, secret, salt, date_enrolled, used_codes, last_code_at, "
			        + "wrong_codes, locks, locked_until) VALUES (?, ?, ?, ?, ?, ?, 0, 0, 0)", id, encrypted, salt, new Timestamp(now), mark(typed, salt), now);
			return recoveryCodes(connection, id);
		});
	}

	/** New ones. The earlier ones no longer work. */
	public static List<String> newRecoveryCodes(User user) {
		return PasswordAge.inTransaction(connection -> row(connection, user.getUserId(), true) == null ? null : recoveryCodes(connection, user.getUserId()));
	}

	public static int recoveryCodesLeft(User user) {
		return PasswordAge.inTransaction(connection -> {
			try (PreparedStatement select = connection.prepareStatement(
			    "SELECT COUNT(*) FROM liberiaemr_recovery_code WHERE user_id = ? AND date_used IS NULL")) {
				select.setInt(1, user.getUserId());
				try (ResultSet row = select.executeQuery()) {
					row.next();
					return row.getInt(1);
				}
			}
		});
	}

	/** Takes the second step away. {@code audit} runs first, in the same transaction. */
	public static boolean reset(User user, Runnable audit) {
		return PasswordAge.inTransaction(connection -> {
			if (row(connection, user.getUserId(), true) == null) { return false; }
			audit.run();
			remove(connection, user.getUserId());
			return true;
		});
	}

	private static List<String> recoveryCodes(Connection connection, int user) throws SQLException {
		PasswordAge.update(connection, "DELETE FROM liberiaemr_recovery_code WHERE user_id = ?", user);
		List<String> shown = new ArrayList<>();
		for (int i = 0; i < RECOVERY_CODES; i++) {
			StringBuilder code = new StringBuilder();
			for (int letter = 0; letter < 10; letter++) { code.append(LETTERS.charAt(RANDOM.nextInt(LETTERS.length()))); }
			String salt = Security.getRandomToken();
			PasswordAge.update(connection, "INSERT INTO liberiaemr_recovery_code (user_id, code_hash, salt) VALUES (?, ?, ?)", user,
			    hash(code.toString(), salt), salt);
			shown.add(code.insert(5, '-').toString());
		}
		return shown;
	}

	// --- the tables ---------------------------------------------------------------------------------------------

	private static final class Row {
		int user;
		String secret;
		String salt;
		String usedCodes;
		long lastCodeAt;
		int wrong;
		int locks;
		long lockedUntil;
	}

	private static Row row(Connection connection, int user, boolean lock) throws SQLException {
		try (PreparedStatement select = connection.prepareStatement("SELECT secret, salt, used_codes, last_code_at, wrong_codes, locks, locked_until "
		        + "FROM liberiaemr_second_step WHERE user_id = ?" + (lock ? " FOR UPDATE" : ""))) {
			select.setInt(1, user);
			try (ResultSet found = select.executeQuery()) {
				if (!found.next()) { return null; }
				Row row = new Row();
				row.user = user;
				row.secret = found.getString(1);
				row.salt = found.getString(2);
				row.usedCodes = found.getString(3);
				row.lastCodeAt = found.getLong(4);
				row.wrong = found.getInt(5);
				row.locks = found.getInt(6);
				row.lockedUntil = found.getLong(7);
				return row;
			}
		}
	}

	private static void remove(Connection connection, int user) throws SQLException {
		PasswordAge.update(connection, "DELETE FROM liberiaemr_recovery_code WHERE user_id = ?", user);
		PasswordAge.update(connection, "DELETE FROM liberiaemr_second_step WHERE user_id = ?", user);
	}

	private static String hash(String code, String salt) { return Security.encodeString(code + salt); }

	// --- the secret ----------------------------------------------------------------------------------------------

	/** Null when the server has none. OpenMRS has a key of its own, which is the same on every server unless it is changed. */
	private static SecretKeySpec key() {
		String value = environment.apply(ENV_KEY);
		String file = environment.apply(ENV_KEY_FILE);
		try {
			if (file != null && !file.trim().isEmpty()) { value = new String(Files.readAllBytes(Paths.get(file.trim())), StandardCharsets.UTF_8); }
			byte[] bytes = Base64.getDecoder().decode(value == null ? "" : value.trim());
			if (bytes.length == 16 || bytes.length == 32) { return new SecretKeySpec(bytes, "AES"); }
		}
		catch (IOException | IllegalArgumentException e) { log.debug("No readable key", e); }
		log.error(ENV_KEY + " is missing, or is not 16 or 32 bytes in Base64. Nobody can set up the second step of signing in");
		return null;
	}

	private static String encrypt(String secret, int user) throws GeneralSecurityException {
		byte[] start = new byte[12];
		RANDOM.nextBytes(start);
		byte[] sealed = cipher(Cipher.ENCRYPT_MODE, start, user).doFinal(secret.getBytes(StandardCharsets.UTF_8));
		return Base64.getEncoder().encodeToString(ByteBuffer.allocate(start.length + sealed.length).put(start).put(sealed).array());
	}

	private static String decrypt(String stored, int user) throws GeneralSecurityException {
		byte[] all = Base64.getDecoder().decode(stored);
		byte[] start = Arrays.copyOf(all, 12);
		return new String(cipher(Cipher.DECRYPT_MODE, start, user).doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
	}

	/** Bound to the user, so that a row copied to another account does not open it. */
	private static Cipher cipher(int mode, byte[] start, int user) throws GeneralSecurityException {
		SecretKeySpec key = key();
		if (key == null) { throw new GeneralSecurityException("no key"); }
		Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
		cipher.init(mode, key, new GCMParameterSpec(128, start));
		cipher.updateAAD(("user " + user).getBytes(StandardCharsets.UTF_8));
		return cipher;
	}

	/** Who may edit an account, and holds everything that the account holds, may take its second step away. Nobody does it for themselves. */
	public static boolean mayReset(User user) {
		User caller = Context.getAuthenticatedUser();
		if (caller == null || caller.getUserId().equals(user.getUserId()) || !Context.hasPrivilege(PrivilegeConstants.EDIT_USERS)) { return false; }
		if (caller.isSuperUser()) { return true; }
		if (user.isSuperUser()) { return false; }
		return user.getPrivileges().stream().allMatch(privilege -> caller.hasPrivilege(privilege.getPrivilege()));
	}
}
