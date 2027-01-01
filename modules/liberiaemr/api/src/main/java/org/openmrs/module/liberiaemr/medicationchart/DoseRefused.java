/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.medicationchart;

import java.util.Collections;
import java.util.Map;

/** Why a dose was not recorded, in words for the user. Nothing was saved. */
public class DoseRefused extends RuntimeException {
	private static final long serialVersionUID = 1L;

	public enum Kind {
		/** The caller may not do this. */
		FORBIDDEN,
		/** The client or the dose does not exist. */
		UNKNOWN,
		/** Something in the request is missing or wrong. */
		INVALID,
		/** The prescription, the stay or the dose has changed, or does not allow it. */
		CLOSED,
		/** The same medicine was recorded already. The nurse looks at the earlier records and confirms. */
		EARLIER
	}

	private final Kind kind;

	private final transient Map<String, Object> details;

	DoseRefused(Kind kind, String message) { this(kind, message, Collections.<String, Object> emptyMap()); }

	DoseRefused(Kind kind, String message, Map<String, Object> details) {
		super(message);
		this.kind = kind;
		this.details = details;
	}

	public Kind getKind() { return kind; }

	public Map<String, Object> getDetails() { return details; }
}
