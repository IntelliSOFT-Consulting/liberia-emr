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

import java.nio.ByteBuffer;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** An authenticator app for tests: the codes of RFC 6238, as every such app makes them from a secret in Base32. */
public final class TestPhone extends SecondStepCodes {
	static final String SECRET = "JBSWY3DPEHPK3PXPJBSWY3DPEHPK3PXP";
	private static final String BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
	boolean missing;

	static String code(String secret, long time) {
		int buffer = 0;
		int bits = 0;
		ByteBuffer key = ByteBuffer.allocate(secret.length() * 5 / 8);
		for (char letter : secret.toCharArray()) {
			buffer = buffer << 5 | BASE32.indexOf(letter);
			bits += 5;
			if (bits >= 8) { key.put((byte) (buffer >> (bits -= 8))); }
		}
		try {
			Mac mac = Mac.getInstance("HmacSHA1");
			mac.init(new SecretKeySpec(key.array(), "HmacSHA1"));
			byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(time / 30_000).array());
			int from = hash[hash.length - 1] & 0xf;
			return String.format("%06d", (ByteBuffer.wrap(hash, from, 4).getInt() & 0x7fffffff) % 1_000_000);
		}
		catch (java.security.GeneralSecurityException e) { throw new IllegalStateException(e); }
	}

	@Override
	String newSecret() { return SECRET; }

	@Override
	String qrCode(String secret, String label) { return "data:image/png;base64,made-up"; }

	@Override
	boolean matches(String secret, String code, int halfMinutes) {
		for (int away = -halfMinutes; away <= halfMinutes; away++) {
			if (code.equals(code(secret, SecondStep.clock.getAsLong() + away * 30_000L))) { return true; }
		}
		return false;
	}

	@Override
	boolean use(boolean wanted) {
		if (missing && wanted) { throw new IllegalStateException("made up"); }
		return wanted;
	}
}
