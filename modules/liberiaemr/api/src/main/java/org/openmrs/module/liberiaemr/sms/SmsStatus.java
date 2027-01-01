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

/** What became of a request to send. */
public enum SmsStatus {

	/** The gateway did not try: see the reason. Nothing is recorded, and the same key may be used again. */
	NOT_SENT,

	/** Being sent at this moment. Left behind by a server that stopped, it becomes UNKNOWN at the next start. */
	SENDING,

	/** The provider took the message. This is not a proof that it reached the phone. */
	ACCEPTED,

	/** The provider refused it for good, or the settings are wrong. It is not tried again. */
	REFUSED,

	/** Nothing was sent. The caller may offer the same key again, from the time in the result. */
	TRY_LATER,

	/** As TRY_LATER, but every permitted attempt has been used. */
	GAVE_UP,

	/** It may or may not have been sent, for example after a time-out. It is never sent again. */
	UNKNOWN
}
