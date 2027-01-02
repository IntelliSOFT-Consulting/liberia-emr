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

import org.openmrs.api.context.Authenticated;
import org.openmrs.api.context.AuthenticationScheme;
import org.openmrs.api.context.Credentials;
import org.openmrs.api.context.UsernamePasswordAuthenticationScheme;

/**
 * Signs a user in as OpenMRS does, and then asks for the second step where one is set up. The user is not signed in before
 * both are done. A user without a second step notices nothing, on whatever way the sign-in comes. See {@link SecondStep}.
 */
public class SecondStepScheme implements AuthenticationScheme {
	@Override
	public Authenticated authenticate(Credentials credentials) {
		Authenticated signedIn = new UsernamePasswordAuthenticationScheme().authenticate(credentials);
		SecondStep.check(signedIn.getUser());
		return signedIn;
	}
}
