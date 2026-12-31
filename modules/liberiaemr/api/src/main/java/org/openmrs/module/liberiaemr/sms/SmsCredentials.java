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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Base64;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The provider account. It comes from the deployment environment only: global properties are readable
 * over REST. What the two parts are called differs by provider; docs/runbooks/sms-gateway.md has the
 * table. The secret is never logged, returned or put in a message.
 */
final class SmsCredentials {

	static final String ENV_USERNAME = "LIBERIAEMR_SMS_USERNAME";

	static final String ENV_SECRET = "LIBERIAEMR_SMS_SECRET";

	static final String ENV_SECRET_FILE = "LIBERIAEMR_SMS_SECRET_FILE";

	private static final Logger log = LoggerFactory.getLogger(SmsCredentials.class);

	private final String username;

	private final String secret;

	SmsCredentials(String username, String secret) {
		this.username = username == null ? "" : username.trim();
		this.secret = secret == null ? "" : secret;
	}

	/** The file (a path, read verbatim) wins over the plain variable, as for the MFL sync. */
	static SmsCredentials fromEnvironment(Map<String, String> env) {
		String path = env.get(ENV_SECRET_FILE);
		boolean fromFile = path != null && !path.trim().isEmpty();
		return new SmsCredentials(env.get(ENV_USERNAME), fromFile ? readSecretFile(path.trim()) : env.get(ENV_SECRET));
	}

	private static String readSecretFile(String path) {
		try {
			return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8).replaceAll("\\r?\\n$", "");
		}
		catch (IOException e) {
			log.error("{} is set but the file could not be read ({}); no SMS can be sent", ENV_SECRET_FILE,
			    e.getClass().getSimpleName());
			return null;
		}
	}

	boolean hasUsername() {
		return !username.isEmpty();
	}

	boolean hasSecret() {
		return !secret.isEmpty();
	}

	String getUsername() {
		return username;
	}

	String getSecret() {
		return secret;
	}

	String basic() {
		return "Basic " + Base64.getEncoder().encodeToString((username + ":" + secret).getBytes(StandardCharsets.UTF_8));
	}

	@Override
	public String toString() {
		return "SmsCredentials[" + (hasUsername() ? "username" : "no username") + ", "
		        + (hasSecret() ? "secret" : "no secret") + "]";
	}
}
