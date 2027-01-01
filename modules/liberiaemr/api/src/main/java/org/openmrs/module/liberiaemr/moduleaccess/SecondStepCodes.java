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

import java.util.Properties;
import org.openmrs.util.OpenmrsClassLoader;

/**
 * The codes of an authenticator app, as the OpenMRS authentication module makes and checks them. Its classes are looked up
 * by name, so that this module also builds and starts without it, and keeps its place in the order of modules and filters.
 */
class SecondStepCodes {
	static final String SCHEME = "org.openmrs.module.authentication.web.TotpAuthenticationScheme";
	static final String CONFIG = "org.openmrs.module.authentication.AuthenticationConfig";

	String newSecret() { return (String) call("generateSecret", new Class<?>[0], 0); }

	/** A picture as a data address. Nothing is sent anywhere to make it. */
	String qrCode(String secret, String label) {
		return (String) call("generateQrCodeUriForSecret", new Class<?>[] { String.class, String.class }, 0, secret, label);
	}

	/** Whether this is the code now, or was or will be within this many half minutes. */
	boolean matches(String secret, String code, int halfMinutes) {
		return (Boolean) call("verifyCode", new Class<?>[] { String.class, String.class }, halfMinutes, secret, code);
	}

	private static Object call(String method, Class<?>[] types, int halfMinutes, Object... values) {
		try {
			Class<?> type = OpenmrsClassLoader.getInstance().loadClass(SCHEME);
			Object scheme = type.getDeclaredConstructor().newInstance();
			Properties settings = new Properties();
			settings.setProperty("qrCodeIssuer", "LiberiaEMR");
			settings.setProperty("allowedDiscrepancy", String.valueOf(halfMinutes));
			type.getMethod("configure", String.class, Properties.class).invoke(scheme, "liberiaemr", settings);
			return type.getMethod(method, types).invoke(scheme, values);
		}
		catch (ReflectiveOperationException | LinkageError e) {
			throw new IllegalStateException("The authentication module could not be used", e);
		}
	}

	/**
	 * Makes OpenMRS ask {@link SecondStepScheme} at each sign-in, or no longer. Another scheme that somebody has set stays.
	 *
	 * @return whether the scheme is the one in use
	 */
	boolean use(boolean wanted) {
		String ours = "liberiaemr-second-step";
		try {
			Class<?> config = OpenmrsClassLoader.getInstance().loadClass(CONFIG);
			Object now = config.getMethod("getProperty", String.class).invoke(null, "authentication.scheme");
			boolean used = ours.equals(now);
			if (used == wanted || now != null && !used && !"".equals(now)) { return used; }
			java.lang.reflect.Method set = config.getMethod("setProperty", String.class, String.class);
			// The class first, so that no sign-in meets a scheme without one.
			set.invoke(null, "authentication.scheme." + ours + ".type", SecondStepScheme.class.getName());
			set.invoke(null, "authentication.scheme", wanted ? ours : null);
			return wanted;
		}
		catch (ReflectiveOperationException | LinkageError e) {
			if (!wanted) { return false; }
			throw new IllegalStateException("The authentication module could not be used", e);
		}
	}
}
