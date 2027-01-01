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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.File;
import java.nio.file.Files;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

public class SmsSettingsTest {

	private static SmsSettings with(String... pairs) {
		SmsTestSetup setup = new SmsTestSetup("log", "");
		setup.properties.clear();
		for (int i = 0; i < pairs.length; i += 2) {
			setup.properties.put(pairs[i], pairs[i + 1]);
		}
		return setup.settings();
	}

	@Test
	public void theDefaultsAreOffAndForLiberia() {
		SmsSettings settings = with();
		assertFalse(settings.isEnabled());
		assertEquals("", settings.getProvider());
		assertEquals(Collections.emptyList(), settings.getProblems());
		assertEquals("+231990000001", settings.getPhoneNumbers().normalise("0990000001"));
		assertTrue(settings.isCountryAllowed("+231990000001"));
		assertFalse(settings.isCountryAllowed("+232990000001"));
		assertEquals(3, settings.getAttempts());
	}

	@Test
	public void onlyTheWordTrueTurnsItOn() {
		for (String value : new String[] { "yes", "1", "on", "tru", "" }) {
			assertFalse(value, with(SmsSettings.GP_ENABLED, value).isEnabled());
		}
		assertTrue(with(SmsSettings.GP_ENABLED, " TRUE ").isEnabled());
	}

	@Test
	public void aWrongValueIsNamed() {
		for (String[] wrong : new String[][] { { SmsSettings.GP_SENDER_NAME, "a\nb" }, { SmsSettings.GP_COUNTRY, "+231" },
		        { SmsSettings.GP_NATIONAL_LENGTH, "x" }, { SmsSettings.GP_TRUNK_PREFIX, "abc" },
		        { SmsSettings.GP_ALLOWED_COUNTRIES, "231,all" }, { SmsSettings.GP_TIMEOUT, "0" },
		        { SmsSettings.GP_PER_MINUTE, "-1" }, { SmsSettings.GP_PER_DAY, "9999999" },
		        { SmsSettings.GP_ATTEMPTS, "50" } }) {
			assertTrue(wrong[0], with(wrong).getProblems().toString().contains(wrong[0]));
		}
	}

	@Test
	public void phoneNumbers() {
		SmsPhoneNumbers liberia = new SmsPhoneNumbers("231", 9, "0");
		for (String written : new String[] { "990000001", "0990000001", "231990000001", "+231990000001", "00231990000001",
		        "+231 (0) 99 000 0001", "099-000-0001", " 0990 000 001 " }) {
			assertEquals(written, "+231990000001", liberia.normalise(written));
		}
		assertEquals("+4412345678", liberia.normalise("+44 1234 5678"));
		for (String written : new String[] { null, "", "none", "99000001", "09900000012", "+23199000001", "+2319900000012",
		        "0990000001/0990000002", "0990000001 or mother", "+", "+0990000001", "4412345678", "٠٩٩٠٠٠٠٠٠١" }) {
			assertNull(written, liberia.normalise(written));
		}
		assertEquals("+22501020304", new SmsPhoneNumbers("225", 8, "").normalise("01020304"));
		assertEquals("+**********01", SmsPhoneNumbers.mask("+231990000001"));
	}

	private static void refused(SmsEndpointPolicy policy, String url) {
		try {
			policy.checkBase(url);
		}
		catch (IllegalArgumentException e) {
			return;
		}
		fail(url);
	}

	@Test
	public void addresses() {
		Map<String, String> env = new HashMap<String, String>();
		refused(SmsEndpointPolicy.fromEnvironment(env), "https://api.orange.com");
		env.put(SmsEndpointPolicy.ENV_ALLOWED_HOSTS, "api.orange.com, LOCALHOST");
		SmsEndpointPolicy policy = SmsEndpointPolicy.fromEnvironment(env);
		policy.checkBase("https://API.orange.com");
		for (String url : new String[] { "http://api.orange.com", "http://localhost", "https://api.orange.com.evil.example",
		        "https://evil.example/api.orange.com", "https://api.orange.com@evil.example", "https://u:p@api.orange.com",
		        "https://api.orange.com?x=1", "https://api.orange.com#x", "file:///etc/passwd", "", null, "https://a b" }) {
			refused(policy, url);
		}
		env.put(SmsEndpointPolicy.ENV_ALLOW_INSECURE_HTTP, "true");
		SmsEndpointPolicy insecure = SmsEndpointPolicy.fromEnvironment(env);
		insecure.checkBase("http://localhost:8080");
		refused(insecure, "http://api.orange.com");
	}

	@Test
	public void theSecretFileWins() throws Exception {
		File file = File.createTempFile("sms", "secret");
		try {
			Files.write(file.toPath(), "from file\n".getBytes("UTF-8"));
			Map<String, String> env = new HashMap<String, String>();
			env.put(SmsCredentials.ENV_USERNAME, "me");
			env.put(SmsCredentials.ENV_SECRET, "plain");
			assertEquals("plain", SmsCredentials.fromEnvironment(env).getSecret());
			env.put(SmsCredentials.ENV_SECRET_FILE, file.getPath());
			SmsCredentials credentials = SmsCredentials.fromEnvironment(env);
			assertEquals("from file", credentials.getSecret());
			assertEquals("SmsCredentials[username, secret]", credentials.toString());
			env.put(SmsCredentials.ENV_SECRET_FILE, "/nowhere/at/all");
			assertFalse("no fallback", SmsCredentials.fromEnvironment(env).hasSecret());
		}
		finally {
			file.delete();
		}
	}
}
