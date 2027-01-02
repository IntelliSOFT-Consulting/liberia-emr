/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.imaging;

/** Why an imaging request or result was not saved, in words for the user. Nothing was saved. */
public class ImagingRefused extends RuntimeException {
	private static final long serialVersionUID = 1L;

	/** As in {@code DoseRefused}: not allowed, not there, something missing or wrong, or changed meanwhile. */
	public enum Kind { FORBIDDEN, UNKNOWN, INVALID, CLOSED }

	private final Kind kind;

	ImagingRefused(Kind kind, String message) {
		super(message);
		this.kind = kind;
	}

	public Kind getKind() { return kind; }
}
