/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sync;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.sql.Connection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.api.context.Context;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** Which conflicts are about a private consultation, and what is shown of them (LE-351). */
public class SyncConflictPrivateRecordTest extends BaseModuleContextSensitiveTest {

	@Test
	public void aRecordBelongsToTheTypeByEitherVersion() throws Exception {
		Encounter encounter = Context.getEncounterService().getEncounter(3);
		Obs obs = encounter.getAllObs().iterator().next();
		String type = encounter.getEncounterType().getUuid();
		Connection connection = getConnection();
		Map<String, Object> central = SyncConflictService.centralRow(connection, "encounter", encounter.getUuid());
		Map<String, Object> centralObs = SyncConflictService.centralRow(connection, "obs", obs.getUuid());
		Map<String, Object> nothing = Collections.emptyMap();
		for (boolean listed : new boolean[] { true, false }) {
			Set<String> types = Collections.singleton(listed ? type : "another-type");
			assertEquals(listed, SyncConflictService.ofType(connection, nothing, central, types));
			assertEquals(listed, SyncConflictService.ofType(connection, nothing, centralObs, types));
			assertEquals(listed, SyncConflictService.ofType(connection, model("encounterTypeUuid", "EncounterTypeLight(" + type + ")"), null, types));
			assertEquals(listed, SyncConflictService.ofType(connection, model("encounterUuid", "EncounterLight(" + encounter.getUuid() + ")"), null, types));
		}
	}

	@Test
	public void anEncounterThatIsNotHereYetCountsAsPrivateAndARecordWithoutOneDoesNot() throws Exception {
		Set<String> types = Collections.singleton("a-type");
		assertTrue(SyncConflictService.ofType(getConnection(), model("encounterUuid", "EncounterLight(not-here)"), null, types));
		assertFalse(SyncConflictService.ofType(getConnection(), model("familyName", "Doe"), null, types));
		assertFalse(SyncConflictService.ofType(getConnection(), model("encounterUuid", null), null, types));
	}

	@Test
	public void onlyTheNamesOfTheFieldsAndWhetherTheyDifferAreShown() {
		Map<String, Object> central = new LinkedHashMap<String, Object>();
		central.put("value_text", "central answer");
		List<Map<String, Object>> fields = SyncConflictService
		        .withoutValues(RecordComparison.compare(model("valueText", "facility answer"), central, null));
		assertEquals(1, fields.size());
		assertEquals("valueText", fields.get(0).get("field"));
		assertEquals(true, fields.get(0).get("differs"));
		assertFalse(fields.toString().contains("answer"));
	}

	private static Map<String, Object> model(String field, Object value) {
		Map<String, Object> model = new LinkedHashMap<String, Object>();
		model.put(field, value);
		return model;
	}
}
