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

import static org.junit.Assert.assertFalse;
import static org.openmrs.module.liberiaemrreports.EtlTestSupport.FACILITY_TWO;

import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.module.liberiaemrreports.scope.InstanceRole;
import org.openmrs.module.liberiaemrreports.uuid.ReportSheet;

/**
 * NUT-005, 008, 009, 010 and 019 in Q3 2026. The ETL facts carry the child's age in months and person
 * key; key {@code cpi:va} is one child with a record at each facility.
 */
public class NutritionReportManagerTest extends IndicatorReportTestBase {

	@Before
	public void loadFacts() throws Exception {
		String vitaminA = "mamba_fact_nutrition_vitamin_a (event_id, client_id, person_key, event_datetime, location_id,"
		        + " facility_location_id, dose_iu, age_months)";
		etl(vitaminA, "(1, 70, 'patient:70', '2026-07-10 09:00:00', " + F1_OPD + ", " + F1 + ", 100000, 6)",
		    "(2, 70, 'patient:70', '2026-08-10 09:00:00', " + F1 + ", " + F1 + ", 100000, 7)", // once per child
		    "(3, 71, 'patient:71', '2026-07-10 09:00:00', " + F1 + ", " + F1 + ", 100000, 5)",
		    "(4, 72, 'patient:72', '2026-07-10 09:00:00', " + F1 + ", " + F1 + ", 100000, 12)",
		    "(5, 73, 'patient:73', '2026-07-10 09:00:00', " + F1 + ", " + F1 + ", 200000, 8)", // Red, not Blue
		    "(6, 74, 'patient:74', '2026-07-10 09:00:00', " + F2 + ", " + F2 + ", 100000, 11)",
		    "(7, 76, 'cpi:va', '2026-07-10 09:00:00', " + F2 + ", " + F2 + ", 100000, 9)",
		    "(8, 77, 'cpi:va', '2026-08-10 09:00:00', " + F1 + ", " + F1 + ", 100000, 10)",
		    "(9, 78, 'patient:78', '2026-06-30 23:59:59', " + F1 + ", " + F1 + ", 100000, 8)"); // before Q3

		String anthropometry = "mamba_fact_nutrition_anthropometry (encounter_id, client_id, person_key,"
		        + " encounter_datetime, location_id, facility_location_id, age_months, muac_cm, whz)";
		etl(anthropometry, "(1, 80, 'patient:80', '2026-07-05 09:00:00', " + F1 + ", " + F1 + ", 24, 11.0, NULL)",
		    "(2, 80, 'patient:80', '2026-08-05 09:00:00', " + F1 + ", " + F1 + ", 25, 12.1, NULL)", // latest
		    "(3, 81, 'patient:81', '2026-07-15 09:00:00', " + F1_OPD + ", " + F1 + ", 30, 11.4, NULL)",
		    "(4, 81, 'patient:81', '2026-09-01 09:00:00', " + F1 + ", " + F1 + ", 31, NULL, -1.0)", // no MUAC
		    "(5, 82, 'patient:82', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 60, 10.0, NULL)",
		    "(6, 83, 'patient:83', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 4, 10.0, NULL)",
		    "(7, 84, 'patient:84', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 12, 11.5, NULL)",
		    "(8, 85, 'patient:85', '2026-07-15 09:00:00', " + F2 + ", " + F2 + ", 40, 11.2, NULL)",
		    "(9, 86, 'patient:86', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 30, NULL, -2.50)",
		    "(10, 87, 'patient:87', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 20, NULL, -3.00)",
		    "(11, 88, 'patient:88', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 20, NULL, -2.00)",
		    "(12, 89, 'patient:89', '2026-07-15 09:00:00', " + F2 + ", " + F2 + ", 50, NULL, -2.40)",
		    "(13, 90, 'patient:90', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 5, NULL, -2.50)",
		    "(14, 91, 'patient:91', '2026-07-15 09:00:00', " + F1 + ", " + F1 + ", 20, NULL, -3.90)");

		String death = "mamba_fact_ncd_death (client_id, death_date, age_years_at_death, age_months_at_death, cause_group,"
		        + " location_id, facility_location_id)";
		etl(death, "(170, '2026-07-10 00:00:00', 0, 6, 'sam', " + F1 + ", " + F1 + ")",
		    "(171, '2026-09-30 10:00:00', 4, 59, 'sam', " + F1_OPD + ", " + F1 + ")",
		    "(172, '2026-07-10 00:00:00', 0, 5, 'sam', " + F1 + ", " + F1 + ")",
		    "(173, '2026-07-10 00:00:00', 5, 60, 'sam', " + F1 + ", " + F1 + ")",
		    "(174, '2026-07-10 00:00:00', 2, 30, 'diarrhoea', " + F1 + ", " + F1 + ")",
		    "(175, '2026-07-10 00:00:00', 2, 30, 'sam', " + F2 + ", " + F2 + ")",
		    "(176, '2026-06-30 00:00:00', 2, 30, 'sam', " + F1 + ", " + F1 + ")"); // before Q3
		person(170, "2026-01-05", "F");
		person(171, "2021-10-15", "M");
		person(172, "2026-02-05", "M");
		person(173, "2021-07-05", "F");
		person(174, "2024-01-05", "F");
		person(175, "2024-01-05", "M");
		person(176, "2023-12-05", "M");

		String birth = "mamba_fact_rmncah_birth (encounter_id, baby_obs_id, client_id, location_id, facility_location_id,"
		        + " encounter_datetime, birth_outcome, is_breastfed_1h, is_repeat)";
		etl(birth, "(1, 11, 190, " + F1 + ", " + F1 + ", '2026-07-05 05:00:00', 'live', 1, 0)", // twins
		    "(1, 12, 190, " + F1 + ", " + F1 + ", '2026-07-05 05:00:00', 'live', 0, 0)",
		    "(2, 21, 191, " + F1 + ", " + F1 + ", '2026-07-06 05:00:00', 'live', NULL, 0)", // not answered
		    "(3, 0, 192, " + F1 + ", " + F1 + ", '2026-07-07 05:00:00', NULL, NULL, 0)", // older form
		    "(4, 41, 193, " + F1 + ", " + F1 + ", '2026-07-08 05:00:00', 'fresh_stillbirth', 0, 0)",
		    "(5, 51, 190, " + F1 + ", " + F1 + ", '2026-07-09 05:00:00', 'live', 1, 1)", // entered again
		    "(6, 61, 194, " + F2 + ", " + F2 + ", '2026-07-15 05:00:00', 'live', 1, 0)",
		    "(7, 71, 195, " + F1 + ", " + F1 + ", '2026-06-30 23:59:59', 'live', 1, 0)"); // before Q3
	}

	@Test
	public void facility_shouldCountItsOwnChildren() throws Exception {
		Map<String, Object> row = q3(ReportSheet.NUTRITION, null);
		assertCount(row, "NUT_005_NUM", 2); // 70 once, cpi:va
		assertRatio(row, "NUT_008", 1, 3, 33.3); // 80 (latest 12.1), 81 (11.4), 84 (11.5)
		assertCount(row, "NUT_009_NUM", 2); // 86, 87 (exactly -3)
		assertCount(row, "NUT_010_NUM", 2); // 170 (6 months), 171 (59 months)
		assertRatio(row, "NUT_019", 1, 2, 50.0); // the twins; a stillbirth's No is not a No
		assertCount(row, "NUT_019_DEN_MISSING", 2); // 191, and 192's older form
		assertFalse(row.containsKey("NUT_005_DEN"));
		assertFalse(row.containsKey("NUT_009_DEN"));
		assertFalse(row.containsKey("NUT_010_DEN"));
	}

	@Test
	public void central_shouldRollUpAndCountEachChildOnce() throws Exception {
		asRole(InstanceRole.CENTRAL);
		Map<String, Object> f2 = q3(ReportSheet.NUTRITION, FACILITY_TWO);
		assertCount(f2, "NUT_005_NUM", 2);
		assertRatio(f2, "NUT_008", 1, 1, 100.0);
		assertCount(f2, "NUT_009_NUM", 1);
		assertCount(f2, "NUT_010_NUM", 1);
		assertRatio(f2, "NUT_019", 1, 1, 100.0);

		Map<String, Object> national = q3(ReportSheet.NUTRITION, null);
		assertCount(national, "NUT_005_NUM", 3);
		assertRatio(national, "NUT_008", 2, 4, 50.0);
		assertCount(national, "NUT_009_NUM", 3);
		assertCount(national, "NUT_010_NUM", 3);
		assertRatio(national, "NUT_019", 2, 3, 66.7);
		assertCount(national, "NUT_019_DEN_MISSING", 2);
	}

	@Test
	public void central_shouldEqualTheFacilityForThatFacility() throws Exception {
		assertFacilityEqualsCentralForIt(ReportSheet.NUTRITION, Q3_START, Q3_END);
	}

	@Test
	public void central_byFacilityShouldEqualEachFacilitysOwnRun() throws Exception {
		assertByFacilityMatchesFacilityRuns(ReportSheet.NUTRITION, Q3_START, Q3_END);
	}
}
