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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Pattern;

import org.openmrs.api.AdministrationService;

/**
 * The gateway's settings on this server, read at each use so that a change, above all switching off,
 * takes effect at once. They are global properties declared in config.xml and never seeded by a
 * content package, which would undo an edit at each start. The credentials and the allowed hosts are not
 * among them: {@link SmsCredentials}, {@link SmsEndpointPolicy}.
 */
final class SmsSettings {

	static final String PREFIX = "liberiaemr.sms.";

	static final String GP_ENABLED = PREFIX + "enabled";

	static final String GP_PROVIDER = PREFIX + "provider";

	static final String GP_BASE_URL = PREFIX + "baseUrl";

	static final String GP_SENDER_NAME = PREFIX + "senderName";

	static final String GP_TEMPLATE = PREFIX + "httpTemplate";

	static final String GP_ORANGE_SENDER = PREFIX + "orange.countrySenderNumber";

	static final String GP_COUNTRY = PREFIX + "defaultCountryCode";

	static final String GP_NATIONAL_LENGTH = PREFIX + "nationalNumberLength";

	static final String GP_TRUNK_PREFIX = PREFIX + "trunkPrefix";

	static final String GP_ALLOWED_COUNTRIES = PREFIX + "allowedCountryCodes";

	static final String GP_TIMEOUT = PREFIX + "timeoutSeconds";

	static final String GP_PER_MINUTE = PREFIX + "maxPerMinute";

	static final String GP_PER_DAY = PREFIX + "maxPerDay";

	static final String GP_ATTEMPTS = PREFIX + "maxAttempts";

	private static final Pattern SENDER = Pattern.compile("[A-Za-z0-9 +._-]{0,34}");

	private static final Pattern COUNTRY = Pattern.compile("[1-9][0-9]{0,2}");

	private final AdministrationService admin;

	private final List<String> problems = new ArrayList<String>();

	private final boolean enabled;

	private final String provider;

	private final String baseUrl;

	private final String senderName;

	private final String template;

	private final String orangeSender;

	private final SmsPhoneNumbers phoneNumbers;

	private final List<String> allowedCountries;

	private final int timeoutSeconds;

	private final int perMinute;

	private final int perDay;

	private final int attempts;

	SmsSettings(AdministrationService admin) {
		this.admin = admin;
		// Only the exact word turns it on: a typing mistake leaves it off.
		enabled = "true".equalsIgnoreCase(text(GP_ENABLED, "false"));
		provider = text(GP_PROVIDER, "");
		baseUrl = text(GP_BASE_URL, "").replaceAll("/+$", "");
		senderName = text(GP_SENDER_NAME, "");
		if (!SENDER.matcher(senderName).matches()) {
			problems.add(GP_SENDER_NAME + " may hold letters, digits, spaces and + . _ - only");
		}
		template = text(GP_TEMPLATE, "");
		orangeSender = text(GP_ORANGE_SENDER, "2310000");
		String country = text(GP_COUNTRY, "231");
		if (!COUNTRY.matcher(country).matches()) {
			problems.add(GP_COUNTRY + " must be a country code such as 231");
		}
		phoneNumbers = new SmsPhoneNumbers(country, number(GP_NATIONAL_LENGTH, 9, 4, 14), trunkPrefix());
		String countries = text(GP_ALLOWED_COUNTRIES, "");
		allowedCountries = countries.isEmpty() ? Collections.singletonList(country)
		        : Arrays.asList(countries.split("\\s*,\\s*"));
		for (String allowed : allowedCountries) {
			if (!COUNTRY.matcher(allowed).matches()) {
				problems.add(GP_ALLOWED_COUNTRIES + " must list country codes such as 231,232");
				break;
			}
		}
		timeoutSeconds = number(GP_TIMEOUT, 20, 1, 120);
		perMinute = number(GP_PER_MINUTE, 30, 0, 300);
		perDay = number(GP_PER_DAY, 500, 0, 100000);
		attempts = number(GP_ATTEMPTS, 3, 1, 5);
	}

	/** "none" stands for a country without a prefix: an empty setting means the default. */
	private String trunkPrefix() {
		String prefix = text(GP_TRUNK_PREFIX, "0");
		if ("none".equalsIgnoreCase(prefix)) {
			return "";
		}
		if (!prefix.matches("[0-9]{1,3}")) {
			problems.add(GP_TRUNK_PREFIX + " must be digits, or none");
		}
		return prefix;
	}

	private String text(String property, String defaultValue) {
		String value = admin.getGlobalProperty(property);
		return value == null || value.trim().isEmpty() ? defaultValue : value.trim();
	}

	private int number(String property, int defaultValue, int min, int max) {
		String value = text(property, String.valueOf(defaultValue));
		if (value.matches("[0-9]{1,6}")) {
			int number = Integer.parseInt(value);
			if (number >= min && number <= max) {
				return number;
			}
		}
		problems.add(property + " must be a whole number from " + min + " to " + max);
		return defaultValue;
	}

	/** @return what is wrong with the settings that every provider shares */
	List<String> getProblems() {
		return problems;
	}

	boolean isEnabled() {
		return enabled;
	}

	/** @return an id of {@link SmsProviders}, or empty */
	String getProvider() {
		return provider;
	}

	/** @return without a slash at the end; the default when it is not set */
	String getBaseUrl(String defaultUrl) {
		return baseUrl.isEmpty() ? defaultUrl : baseUrl;
	}

	String getSenderName() {
		return senderName;
	}

	String getTemplate() {
		return template;
	}

	String getOrangeSender() {
		return orangeSender;
	}

	SmsPhoneNumbers getPhoneNumbers() {
		return phoneNumbers;
	}

	boolean isCountryAllowed(String e164) {
		for (String country : allowedCountries) {
			if (e164.startsWith("+" + country)) {
				return true;
			}
		}
		return false;
	}

	int getTimeoutSeconds() {
		return timeoutSeconds;
	}

	int getPerMinute() {
		return perMinute;
	}

	int getPerDay() {
		return perDay;
	}

	int getAttempts() {
		return attempts;
	}
}
