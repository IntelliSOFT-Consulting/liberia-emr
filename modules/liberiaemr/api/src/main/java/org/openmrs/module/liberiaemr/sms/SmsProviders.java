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

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The providers that liberiaemr.sms.provider can name. A provider that takes a plain HTTP request
 * needs no code: use "http" with a template. One that does needs an adapter class and a line here.
 */
final class SmsProviders {

	/** What an adapter gets to work with. */
	static final class Setup {

		final SmsSettings settings;

		final SmsCredentials credentials;

		final SmsEndpointPolicy policy;

		final SmsHttp http;

		final SmsTokens tokens;

		Setup(SmsSettings settings, SmsCredentials credentials, SmsEndpointPolicy policy, SmsTokens tokens) {
			this.settings = settings;
			this.credentials = credentials;
			this.policy = policy;
			this.http = new SmsHttp(policy, settings.getTimeoutSeconds() * 1000);
			this.tokens = tokens;
		}
	}

	private interface Factory {

		SmsProvider create(Setup setup);
	}

	/** Sends nothing. */
	static final String LOG = "log";

	private static final Map<String, Factory> FACTORIES;

	static {
		Map<String, Factory> factories = new LinkedHashMap<String, Factory>();
		factories.put(LOG, setup -> new LogOnlyProvider());
		factories.put("africastalking", AfricasTalkingProvider::new);
		factories.put("orange", OrangeProvider::new);
		factories.put("twilio", TwilioProvider::new);
		factories.put("infobip", InfobipProvider::new);
		factories.put("http", HttpTemplateProvider::new);
		FACTORIES = Collections.unmodifiableMap(factories);
	}

	private SmsProviders() {
	}

	static Set<String> ids() {
		return FACTORIES.keySet();
	}

	/** @return the adapter, or null for a name that is not in {@link #ids()} */
	static SmsProvider create(String id, Setup setup) {
		Factory factory = FACTORIES.get(id);
		return factory == null ? null : factory.create(setup);
	}
}
