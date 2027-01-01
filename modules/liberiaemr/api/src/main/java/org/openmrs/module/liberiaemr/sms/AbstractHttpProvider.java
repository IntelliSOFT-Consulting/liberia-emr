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

import java.util.ArrayList;
import java.util.List;

/** What the HTTP adapters share: the settings every one of them needs. */
abstract class AbstractHttpProvider implements SmsProvider {

	protected final SmsProviders.Setup setup;

	protected final String baseUrl;

	/** @param defaultUrl the provider's address, or empty when each account has its own */
	AbstractHttpProvider(SmsProviders.Setup setup, String defaultUrl) {
		this.setup = setup;
		this.baseUrl = setup.settings.getBaseUrl(defaultUrl);
	}

	@Override
	public List<String> problems() {
		List<String> problems = new ArrayList<String>();
		if (baseUrl.isEmpty()) {
			problems.add(SmsSettings.GP_BASE_URL + " is not set");
		} else {
			try {
				setup.policy.checkBase(baseUrl);
			}
			catch (IllegalArgumentException e) {
				problems.add(e.getMessage());
			}
		}
		return problems;
	}

	protected void needUsername(List<String> problems, String what) {
		if (!setup.credentials.hasUsername()) {
			problems.add(SmsCredentials.ENV_USERNAME + " is not set: " + what);
		}
	}

	protected void needSecret(List<String> problems, String what) {
		if (!setup.credentials.hasSecret()) {
			problems.add(SmsCredentials.ENV_SECRET_FILE + " or " + SmsCredentials.ENV_SECRET
			        + " is not set or not readable: " + what);
		}
	}
}
