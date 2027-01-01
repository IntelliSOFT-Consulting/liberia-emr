/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.notification;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

import org.openmrs.module.liberiaemr.identity.CpiCode;

/**
 * The number on a printed birth or death notification, such as BN-7Q2XK-9M4TB-V0C3D-R (LE-709).
 *
 * <p>It is worked out from the UUID of the record that is notified, so no counter and no connection is needed: two
 * facilities, and two users at the same moment, get different numbers for different records, and the same number for
 * the same record. That is still so after a server is restored from an older backup, where a counter would start
 * again. It has 75 bits of a SHA-256 digest: in ten million notifications, the chance that any two are the same is
 * about one in a thousand million. The last character is a check, as in {@link CpiCode}.
 */
public final class NotificationNumber {
	
	private static final int BITS = 75;
	
	private NotificationNumber() {
	}
	
	/** @param recordUuid the first version of the record. A corrected observation has a new UUID. */
	public static String of(NotificationKind kind, String recordUuid) {
		BigInteger value = new BigInteger(1, digest(kind.prefix + ":" + recordUuid)).shiftRight(256 - BITS);
		char[] digits = new char[BITS / 5];
		BigInteger rest = value;
		for (int i = digits.length - 1; i >= 0; i--) {
			digits[i] = CpiCode.ALPHABET.charAt(rest.intValue() & 31);
			rest = rest.shiftRight(5);
		}
		String body = new String(digits);
		return kind.prefix + "-" + body.substring(0, 5) + "-" + body.substring(5, 10) + "-" + body.substring(10) + "-"
		        + CpiCode.CHECK_ALPHABET.charAt(value.mod(BigInteger.valueOf(37)).intValue());
	}
	
	private static byte[] digest(String text) {
		try {
			return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}
}
