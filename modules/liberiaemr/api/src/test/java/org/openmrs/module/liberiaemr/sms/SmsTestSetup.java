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

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.HashMap;
import java.util.Map;

import org.openmrs.api.AdministrationService;

/** Settings and environment for an adapter under test. +231 99 is in no published range of Liberia. */
final class SmsTestSetup {

	static final String NUMBER = "+231990000001";

	static final String TEXT = "Hello \"you\" & {{secret}} = 100%+ é\nBye";

	static final String SECRET = "s3cret/+&key";

	final Map<String, String> properties = new HashMap<String, String>();

	final Map<String, String> environment = new HashMap<String, String>();

	SmsTestSetup(String provider, String url) {
		properties.put(SmsSettings.GP_ENABLED, "true");
		properties.put(SmsSettings.GP_PROVIDER, provider);
		properties.put(SmsSettings.GP_BASE_URL, url);
		properties.put(SmsSettings.GP_SENDER_NAME, "MOH Test");
		properties.put(SmsSettings.GP_TIMEOUT, "1");
		environment.put(SmsEndpointPolicy.ENV_ALLOWED_HOSTS, "127.0.0.1");
		environment.put(SmsEndpointPolicy.ENV_ALLOW_INSECURE_HTTP, "true");
		environment.put(SmsCredentials.ENV_USERNAME, "account");
		environment.put(SmsCredentials.ENV_SECRET, SECRET);
	}

	SmsSettings settings() {
		AdministrationService admin = mock(AdministrationService.class);
		when(admin.getGlobalProperty(anyString())).thenAnswer(call -> properties.get(call.getArgument(0)));
		return new SmsSettings(admin);
	}

	SmsProvider provider() {
		SmsSettings settings = settings();
		return SmsProviders.create(settings.getProvider(), new SmsProviders.Setup(settings, SmsCredentials
		        .fromEnvironment(environment), SmsEndpointPolicy.fromEnvironment(environment), new SmsTokens()));
	}

	SmsMessage message() {
		return new SmsMessage(NUMBER, TEXT, properties.get(SmsSettings.GP_SENDER_NAME), "ref-1");
	}
}
