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

import java.util.List;
import java.util.Map;

/**
 * One SMS provider. An adapter turns a message into that provider's request and its answer into an
 * {@link SmsAnswer}. It does not check consent, limits or repeats: {@link SmsGatewayService} does.
 * Adapters are listed in {@link SmsProviders}.
 */
public interface SmsProvider {

	/** @return what is missing or wrong in the settings, for an administrator; empty when it can send */
	List<String> problems();

	/** Makes one attempt. Never retries a send itself, except where the provider refused it unread. */
	SmsAnswer send(SmsMessage message);

	/**
	 * Asks the provider for the account's balance, which also proves the credentials without a message.
	 *
	 * @return its figures by name, or null when this adapter has no such call
	 * @throws SmsHttpException when the provider cannot be asked
	 */
	default Map<String, Object> balance() throws SmsHttpException {
		return null;
	}
}
