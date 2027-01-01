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
import java.sql.Statement;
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
			assertEquals(listed, SyncConflictService.ofType(connection, "obs", nothing, central, types));
			assertEquals(listed, SyncConflictService.ofType(connection, "obs", nothing, centralObs, types));
			assertEquals(listed, SyncConflictService.ofType(connection, "obs", model("encounterTypeUuid", "EncounterTypeLight(" + type + ")"), null, types));
			assertEquals(listed, SyncConflictService.ofType(connection, "obs", model("encounterUuid", "EncounterLight(" + encounter.getUuid() + ")"), null, types));
		}
	}

	@Test
	public void anAttributeBelongsToTheTypeOfItsDiagnosisOrderOrOrderGroup() throws Exception {
		Encounter encounter = Context.getEncounterService().getEncounter(3);
		Connection connection = getConnection();
		String group = "11111111-2222-3333-4444-555555555555";
		try (Statement insert = connection.createStatement()) {
			insert.execute("insert into encounter_diagnosis (diagnosis_id, diagnosis_non_coded, encounter_id, patient_id, certainty, dx_rank, "
			        + "creator, date_created, voided, uuid) values (9001, 'finding', 3, 7, 'CONFIRMED', 1, 1, now(), 0, 'a-diagnosis')");
			insert.execute("insert into order_group (order_group_id, patient_id, encounter_id, creator, date_created, voided, uuid) "
			        + "values (9001, 7, 3, 1, now(), 0, '" + group + "')");
			insert.execute("update orders set encounter_id = 3 where order_id = 1");
		}
		Object order = SyncConflictService.query(connection, "select uuid from orders where order_id = ?", 1).get(0).get("uuid");
		Object[][] attributes = { { "diagnosis_attribute", "a-diagnosis", "diagnosis_id", 9001 }, { "order_attribute", order, "order_id", 1 },
		        { "order_group_attribute", group, "order_group_id", 9001 } };
		for (Object[] attribute : attributes) {
			String table = (String) attribute[0];
			for (boolean listed : new boolean[] { true, false }) {
				Set<String> types = Collections.singleton(listed ? encounter.getEncounterType().getUuid() : "another-type");
				Map<String, Object> sent = model("referencedEntityUuid", "Light(" + attribute[1] + ")");
				assertEquals(table, listed, SyncConflictService.ofType(connection, table, sent, null, types));
				assertEquals(table, listed, SyncConflictService.ofType(connection, table, sent, model((String) attribute[2], attribute[3]), types));
			}
			assertTrue(table + " of a record that is not here yet", SyncConflictService.ofType(connection, table,
			    model("referencedEntityUuid", "Light(not-here)"), null, Collections.singleton("a-type")));
		}
	}

	@Test
	public void anEncounterThatIsNotHereYetCountsAsPrivateAndARecordWithoutOneDoesNot() throws Exception {
		Set<String> types = Collections.singleton("a-type");
		assertTrue(SyncConflictService.ofType(getConnection(), "obs", model("encounterUuid", "EncounterLight(not-here)"), null, types));
		assertFalse(SyncConflictService.ofType(getConnection(), "obs", model("familyName", "Doe"), null, types));
		assertFalse(SyncConflictService.ofType(getConnection(), "obs", model("encounterUuid", null), null, types));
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
