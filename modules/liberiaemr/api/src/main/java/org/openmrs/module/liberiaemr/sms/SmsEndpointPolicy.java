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

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Where messages and the provider's credentials may be sent. The base address is a global property,
 * so the list of hosts comes from the deployment environment only, as for the MFL sync. There is no
 * default: until a host is named, nothing can be sent. It is checked before every request.
 */
final class SmsEndpointPolicy {

	/** Comma-separated host names, matched exactly. */
	static final String ENV_ALLOWED_HOSTS = "LIBERIAEMR_SMS_ALLOWED_HOSTS";

	/** "true" permits http:// to an allowed host on this machine only, for a stub provider in tests. */
	static final String ENV_ALLOW_INSECURE_HTTP = "LIBERIAEMR_SMS_ALLOW_INSECURE_HTTP";

	private static final Set<String> LOOPBACK = new LinkedHashSet<String>(Arrays.asList("localhost", "127.0.0.1"));

	private final Set<String> allowedHosts;

	private final boolean allowInsecureHttp;

	private SmsEndpointPolicy(Set<String> allowedHosts, boolean allowInsecureHttp) {
		this.allowedHosts = Collections.unmodifiableSet(allowedHosts);
		this.allowInsecureHttp = allowInsecureHttp;
	}

	static SmsEndpointPolicy fromEnvironment(Map<String, String> env) {
		Set<String> hosts = new LinkedHashSet<String>();
		String configured = env.get(ENV_ALLOWED_HOSTS);
		if (configured != null) {
			for (String host : configured.split(",")) {
				if (!host.trim().isEmpty()) {
					hosts.add(host.trim().toLowerCase(Locale.ROOT));
				}
			}
		}
		String insecure = env.get(ENV_ALLOW_INSECURE_HTTP);
		return new SmsEndpointPolicy(hosts, insecure != null && "true".equalsIgnoreCase(insecure.trim()));
	}

	/** @throws IllegalArgumentException for an address that is not a plain root: with a query or fragment */
	void checkBase(String url) {
		check(url);
		URI uri = URI.create(url);
		if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
			throw new IllegalArgumentException("The SMS address must not carry a query or fragment");
		}
	}

	/** @throws IllegalArgumentException with a message fit for an administrator */
	void check(String url) {
		URI uri;
		try {
			uri = new URI(url == null ? "" : url);
		}
		catch (URISyntaxException e) {
			throw new IllegalArgumentException("The SMS address is not a valid URL");
		}
		String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
		String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
		if (!"https".equals(scheme) && !(allowInsecureHttp && "http".equals(scheme) && LOOPBACK.contains(host))) {
			throw new IllegalArgumentException("The SMS address must start with https://");
		}
		if (uri.getRawUserInfo() != null) {
			throw new IllegalArgumentException("The SMS address must not carry a user name or password");
		}
		if (!allowedHosts.contains(host)) {
			throw new IllegalArgumentException("'" + host + "' is not an allowed SMS host. Allowed: " + allowedHosts
			        + ", set by " + ENV_ALLOWED_HOSTS + " in the deployment environment");
		}
	}
}
