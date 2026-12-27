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

/**
 * Deaths by coded cause, for the sheets that count them: NCD-001 to 004, MAL-018 and NUT-010. All
 * read {@code mamba_fact_ncd_death}, so only a death recorded with <i>Mark patient deceased</i> counts.
 */
final class DeathsByCause {

	private static final String NO_CONDITION = "1 = 1";

	/** Every age. */
	static final String ANY_AGE = NO_CONDITION;

	/** The NCD sheet's "between ages 30 and 70 years": 30 to 69 completed years at death. */
	static final String AGED_30_TO_69_YEARS = "d.age_years_at_death BETWEEN 30 AND 69";

	/** The Nutrition sheet's 6 to 59 completed months at death. */
	static final String AGED_6_TO_59_MONTHS = "d.age_months_at_death BETWEEN 6 AND 59";

	/**
	 * Numerator only: people who died in the period with a coded cause of death in the group,
	 * attributed to their last visit's location. A death with no visit has no location and is not
	 * counted. The proxy cause (the last diagnosis) is never used.
	 *
	 * @param causeGroup {@code mamba_fact_ncd_death.cause_group}
	 * @param age one of this class's age predicates
	 */
	static IndicatorQuery count(String code, String causeGroup, String age) {
		String num = column(code, "NUM");
		return IndicatorQuery.of(g -> IndicatorQuery.select(g, "d.facility_location_id",
		    Arrays.asList(IndicatorSql.countDistinct(num, "pd.person_key", NO_CONDITION)),
		    "FROM ${etl}.mamba_fact_ncd_death d" + Sql.joinPersonKey("d", "pd") + "\n" //
		            + "WHERE d.cause_group = '" + causeGroup + "'\n" //
		            + "  AND " + age + "\n" //
		            + "  AND " + Sql.inPeriod("d.death_date") + "\n" //
		            + "  AND " + g.inScope("d")),
		    num);
	}

	private DeathsByCause() {
	}
}
