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
import java.util.List;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** For development and CI: accepts every message and sends none. It logs the length, not the text. */
final class LogOnlyProvider implements SmsProvider {

	private static final Logger log = LoggerFactory.getLogger(LogOnlyProvider.class);

	@Override
	public List<String> problems() {
		return Collections.emptyList();
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		log.info("Log-only SMS provider: message {} of {} characters was NOT sent", message.getReference(), message
		        .getText().length());
		return SmsAnswer.accepted("log-" + UUID.randomUUID());
	}
}
