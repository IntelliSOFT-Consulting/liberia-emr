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

import java.util.regex.Pattern;

/**
 * Brings a number as it was written down into E.164, and hides it for the send record.
 * <p>
 * It checks the country code and the length, not the operator's prefix: those change (the LTA opened
 * new ones in 2023 and 2024), and refusing a valid number is worse than one refused by the provider.
 * Lengths and the leading 0 for Liberia: ITU numbering plan notices for +231, and libphonenumber.
 */
final class SmsPhoneNumbers {

	private static final Pattern SEPARATORS = Pattern.compile("[\\s\\u00A0().\\-/]");

	private static final Pattern E164 = Pattern.compile("\\+[1-9][0-9]{6,14}");

	private static final Pattern DIGITS = Pattern.compile("[0-9]+");

	private final String countryCode;

	private final int nationalLength;

	private final String trunkPrefix;

	/**
	 * @param countryCode of a number written without one, for example 231
	 * @param nationalLength the digits after the country code in that country, for example 9
	 * @param trunkPrefix what is dialled before a national number inside the country, for example 0; may
	 *            be empty
	 */
	SmsPhoneNumbers(String countryCode, int nationalLength, String trunkPrefix) {
		this.countryCode = countryCode;
		this.nationalLength = nationalLength;
		this.trunkPrefix = trunkPrefix;
	}

	/** @return E.164 with the plus sign, or null when this is not certainly one phone number */
	String normalise(String written) {
		if (written == null) {
			return null;
		}
		String number = SEPARATORS.matcher(written).replaceAll("");
		boolean international = number.startsWith("+") || number.startsWith("00");
		if (international) {
			number = number.substring(number.startsWith("+") ? 1 : 2);
		}
		if (!DIGITS.matcher(number).matches()) {
			return null;
		}
		String result;
		if (number.startsWith(countryCode) && (international || number.length() == countryCode.length() + nationalLength)) {
			result = national(number.substring(countryCode.length()));
		} else if (international) {
			result = "+" + number;
		} else {
			result = national(number);
		}
		return result != null && E164.matcher(result).matches() ? result : null;
	}

	private String national(String number) {
		String rest = number;
		if (!trunkPrefix.isEmpty() && rest.startsWith(trunkPrefix)
		        && rest.length() == trunkPrefix.length() + nationalLength) {
			rest = rest.substring(trunkPrefix.length());
		}
		return rest.length() == nationalLength ? "+" + countryCode + rest : null;
	}

	/** @return only the last two digits and the length: "+*********01" */
	static String mask(String e164) {
		StringBuilder masked = new StringBuilder("+");
		for (int i = 1; i < e164.length() - 2; i++) {
			masked.append('*');
		}
		return masked.append(e164.substring(e164.length() - 2)).toString();
	}
}
