/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.reminders;

/** Why a reminder may or may not be sent. It names a rule, never an answer of the client's record beyond that. */
public enum ReminderReason {

	/** Every rule is met. The only one that lets a message go. */
	ALLOWED,

	/** The appointment is voided, or its status is not Scheduled. */
	APPOINTMENT_NOT_SCHEDULED,

	/** The appointment has started or is over. */
	APPOINTMENT_NOT_AHEAD,

	/** The appointment is not of this client. */
	DIFFERENT_PATIENT,

	PATIENT_VOIDED,

	PATIENT_DEAD,

	/** The service is not on the list of services that may be reminded, for example because it is sensitive. */
	SERVICE_NOT_ALLOWED,

	BIRTH_DATE_UNKNOWN,

	/** The birth date is estimated and the client may be younger than 18. */
	AGE_UNCERTAIN,

	/** Younger than 18 on the day of the appointment. */
	UNDER_18,

	/** No answer, or "Not asked". */
	NOT_ASKED,

	REFUSED,

	/**
	 * A record says that the client has died, or, for Antenatal Care, that the pregnancy is over. One reason for all
	 * of them, so that the count does not say which.
	 */
	CARE_ENDED,

	/** No telephone number, or more than one and it is not known which to use. */
	NO_PHONE,

	/** Something needed for the decision could not be read. */
	CHECK_FAILED
}
