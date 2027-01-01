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

import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** What the page sends about one dose. Everything is checked by {@link MedicationChart}. */
public class DoseEntry {
	String order;
	/** With its offset from UTC. */
	String time;
	Boolean given;
	Double amount;
	/** Only for a prescription without a dose unit. */
	String amountText;
	String route;
	String reason;
	String reasonText;
	/** For a correction. */
	String why;
	boolean remove;
	/** The doses of this medicine that the page showed when the nurse opened the form. */
	Set<String> seen = Collections.emptySet();
	/** The earlier doses that the nurse looked at and confirmed. */
	Set<String> confirmed = Collections.emptySet();

	public static DoseEntry of(Map<String, Object> body) {
		DoseEntry entry = new DoseEntry();
		if (body == null) { return entry; }
		entry.order = text(body, "order");
		entry.time = text(body, "time");
		entry.given = body.get("given") instanceof Boolean ? (Boolean) body.get("given") : null;
		entry.amount = body.get("amount") instanceof Number ? ((Number) body.get("amount")).doubleValue() : null;
		entry.amountText = text(body, "amountText");
		entry.route = text(body, "route");
		entry.reason = text(body, "reason");
		entry.reasonText = text(body, "reasonText");
		entry.why = text(body, "why");
		entry.remove = Boolean.TRUE.equals(body.get("remove"));
		entry.seen = uuids(body.get("seen"));
		entry.confirmed = uuids(body.get("confirmed"));
		return entry;
	}

	private static String text(Map<String, Object> body, String name) {
		return body.get(name) instanceof String ? (String) body.get(name) : null;
	}

	private static Set<String> uuids(Object sent) {
		Set<String> uuids = new HashSet<>();
		if (sent instanceof Collection) { for (Object uuid : (Collection<?>) sent) { uuids.add(String.valueOf(uuid)); } }
		return uuids;
	}
}
