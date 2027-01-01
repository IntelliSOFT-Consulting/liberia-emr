/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.takings;

import java.util.List;
import java.util.Map;

import org.openmrs.module.liberiaemr.audit.AuditLogCsv;

/**
 * The takings of a day as CSV, from the same rows as the page. One line for each payment, voided payment and
 * refund, and no total lines: the lines with {@code counted} yes add up to the total on the page.
 */
public final class TakingsCsv {

	static final String[] COLUMNS = { "date", "facility", "type", "counted", "time", "cash_point", "cashier",
	        "payment_mode", "receipt_number", "amount", "currency", "reference", "voided_at", "bill_adjusted",
	        "voided_by", "void_reason" };

	private TakingsCsv() {
	}

	@SuppressWarnings("unchecked")
	public static String of(Map<String, Object> day) {
		StringBuilder csv = new StringBuilder(AuditLogCsv.line(COLUMNS));
		lines(csv, day, "payment", true, (List<Map<String, Object>>) day.get("payments"));
		lines(csv, day, "voided", false, (List<Map<String, Object>>) day.get("voided"));
		lines(csv, day, "refund", false, (List<Map<String, Object>>) day.get("refunds"));
		return csv.toString();
	}

	private static void lines(StringBuilder csv, Map<String, Object> day, String type, boolean counted,
	        List<Map<String, Object>> rows) {
		for (Map<String, Object> row : rows) {
			csv.append(AuditLogCsv.line(new String[] { text(day.get("date")), text(day.get("facility")), type,
			        counted ? "yes" : "no", text(row.get("time")), text(row.get("cashPoint")), text(row.get("cashier")),
			        text(row.get("mode")), text(row.get("receiptNumber")), text(row.get("amount")), text(day.get("currency")),
			        text(row.get("reference")), text(row.get("voidedAt")),
			        Boolean.TRUE.equals(row.get("billAdjusted")) ? "yes" : "", text(row.get("voidedBy")),
			        text(row.get("voidReason")) }));
		}
	}

	private static String text(Object value) {
		return value == null ? "" : value.toString();
	}
}
