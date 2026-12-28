/*
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemrreports.reports;

import static org.openmrs.module.liberiaemrreports.reporting.IndicatorSql.column;

import java.util.Arrays;

import org.openmrs.module.liberiaemrreports.reporting.IndicatorQuery;
import org.openmrs.module.liberiaemrreports.reporting.IndicatorSql;

/** Births, one per baby, for RMNCAH-027 and NUT-019, from {@code mamba_fact_rmncah_birth}. */
final class Births {

	/**
	 * Counts babies on Third Stage forms in the period: NUM, DEN and PCT, and {@code _DEN_MISSING}, the
	 * rows the denominator leaves out because the answer was not recorded. A row repeated on another
	 * form of the same delivery is not counted.
	 *
	 * @param numerator a predicate on {@code b}, true only where {@code denominator} is
	 */
	static IndicatorQuery ratio(String code, String numerator, String denominator, String missing) {
		return IndicatorQuery.of(g -> IndicatorQuery.select(g, "b.facility_location_id",
		    Arrays.asList(IndicatorSql.count(column(code, "NUM"), numerator),
		        IndicatorSql.count(column(code, "DEN"), denominator),
		        IndicatorSql.percent(column(code, "PCT"), "SUM(CASE WHEN " + numerator + " THEN 1 ELSE 0 END)",
		            "SUM(CASE WHEN " + denominator + " THEN 1 ELSE 0 END)"),
		        IndicatorSql.count(column(code, "DEN_MISSING"), missing)),
		    "FROM ${etl}.mamba_fact_rmncah_birth b\n" //
		            + "WHERE b.is_repeat = 0\n" //
		            + "  AND " + Sql.inPeriod("b.encounter_datetime") + "\n" //
		            + "  AND " + g.inScope("b")),
		    column(code, "NUM"), column(code, "DEN"), column(code, "PCT"), column(code, "DEN_MISSING"));
	}

	private Births() {
	}
}
