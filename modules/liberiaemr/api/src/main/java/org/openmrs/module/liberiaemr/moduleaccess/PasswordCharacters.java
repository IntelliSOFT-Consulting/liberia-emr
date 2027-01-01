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

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.openmrs.api.InvalidCharactersPasswordException;

/**
 * Refuses a new password that its owner could not sign in with. The REST and FHIR modules read the user name and the
 * password from one text that a colon divides, so a password with a colon does not arrive whole. Every other character
 * does. This is checked only when a password is set, on each way that OpenMRS has for it.
 */
public final class PasswordCharacters {
	public static final String REFUSED = "The password must not contain a colon (:). Please choose another password.";
	/** The methods of UserService that set a password as it is typed. The password is the last argument of each. */
	static final Set<String> SETTERS = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("createUser", "changePassword",
	    "changePasswordUsingSecretAnswer", "changePasswordUsingActivationKey")));

	private PasswordCharacters() { }

	public static boolean canSignIn(String password) { return password == null || password.indexOf(':') < 0; }

	static final class Checked implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Object[] sent = invocation.getArguments();
			if (!canSignIn((String) sent[sent.length - 1])) { throw new InvalidCharactersPasswordException(REFUSED); }
			return invocation.proceed();
		}
	}
}
