/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.reminders;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.reminders.ReminderAnswerHistory;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainSubResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** LE-16: what is kept when the registration form saves an answer, through the controllers of webservices.rest. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class ReminderAnswerHistoryTest extends BaseModuleContextSensitiveTest {
	private static final String AGREED = ContentUuids.get("var.personattributetypes.appointment-sms-agreed.uuid");
	private static final String SHARED = ContentUuids.get("var.personattributetypes.phone-shared.uuid");
	private static final String PHONE = ContentUuids.get("var.personattributetypes.telephone-number.uuid");
	private static final String YES = ContentUuids.get("var.concept.ciel.yes.uuid");
	private static final String NO = ContentUuids.get("var.concept.ciel.no.uuid");
	/** Patient 2 of the standard dataset. */
	private String patient;

	@Before public void content() {
		assertEquals(1, Context.getRegisteredComponents(ReminderAnswerHistory.class).size());
		concept(YES);
		concept(NO);
		type(AGREED, "org.openmrs.Concept");
		type(SHARED, "org.openmrs.Concept");
		type(PHONE, "java.lang.String");
		patient = Context.getPatientService().getPatient(2).getUuid();
		fresh();
	}

	@Test public void aChangedAnswerKeepsTheEarlierOne() throws Exception {
		save(PHONE, "0770000001", AGREED, YES, SHARED, NO);
		save(PHONE, "0770000001", AGREED, NO, SHARED, NO);
		List<PersonAttribute> answers = rows(AGREED);
		assertEquals(2, answers.size());
		PersonAttribute first = answers.get(0);
		assertTrue(first.getVoided());
		assertEquals(id(YES), first.getValue());
		assertNotNull(first.getCreator());
		assertNotNull(first.getDateCreated());
		assertEquals(Context.getAuthenticatedUser(), first.getVoidedBy());
		assertNotNull(first.getDateVoided());
		PersonAttribute second = answers.get(1);
		assertFalse(second.getVoided());
		assertEquals(id(NO), second.getValue());
		assertEquals(Context.getAuthenticatedUser(), second.getCreator());
		assertNotNull(second.getDateCreated());
		assertEquals("the answer about the phone was not changed", 1, rows(SHARED).size());
		save(SHARED, YES);
		assertEquals(2, rows(SHARED).size());
	}

	@Test public void savingWithNothingChangedAddsNothing() throws Exception {
		save(PHONE, "0770000001", AGREED, YES);
		save(PHONE, "0770000001", AGREED, YES);
		assertEquals(1, rows(AGREED).size());
		assertNull(rows(AGREED).get(0).getDateChanged());
	}

	@Test public void aRegistrationWithoutAnswersStaysWithoutThem() throws Exception {
		save(PHONE, "0770000001");
		save(PHONE, "0770000002");
		assertTrue(rows(AGREED).isEmpty());
		assertTrue(rows(SHARED).isEmpty());
		assertEquals("the number is saved as before", 1, rows(PHONE).size());
	}

	@Test public void theAttributeAddressKeepsItToo() throws Exception {
		save(AGREED, NO);
		MainSubResourceController attributes = Context.getRegisteredComponents(MainSubResourceController.class).get(0);
		MockHttpServletRequest request = new MockHttpServletRequest();
		attributes.update("person", patient, "attribute", rows(AGREED).get(0).getUuid(), new SimpleObject().add("value", YES),
		    request, new MockHttpServletResponse());
		fresh();
		List<PersonAttribute> answers = rows(AGREED);
		assertEquals(2, answers.size());
		assertEquals(id(NO), answers.get(0).getValue());
		assertTrue(answers.get(0).getVoided());
		assertEquals(id(YES), answers.get(1).getValue());
		// "Select an option" on the form deletes the answer: the row stays, voided.
		attributes.delete("person", patient, "attribute", answers.get(1).getUuid(), "", request, new MockHttpServletResponse());
		fresh();
		assertEquals(2, rows(AGREED).size());
		assertTrue(rows(AGREED).get(1).getVoided());
		assertNotNull(rows(AGREED).get(1).getDateVoided());
	}

	/** As the registration app sends an edited patient. */
	private void save(String... typesAndValues) throws Exception {
		List<SimpleObject> attributes = new ArrayList<>();
		for (int i = 0; i < typesAndValues.length; i += 2) {
			attributes.add(new SimpleObject().add("attributeType", typesAndValues[i]).add("value", typesAndValues[i + 1]));
		}
		SimpleObject edit = new SimpleObject().add("person", new SimpleObject().add("gender", "M").add("attributes", attributes));
		Context.getRegisteredComponents(MainResourceController.class).get(0).update("patient", patient, edit,
		    new MockHttpServletRequest(), new MockHttpServletResponse());
		fresh();
	}

	/** In the order they were saved. */
	private List<PersonAttribute> rows(String type) {
		List<PersonAttribute> rows = new ArrayList<>();
		for (PersonAttribute row : Context.getPatientService().getPatientByUuid(patient).getAttributes()) {
			if (type.equals(row.getAttributeType().getUuid())) { rows.add(row); }
		}
		rows.sort((a, b) -> a.getPersonAttributeId().compareTo(b.getPersonAttributeId()));
		return rows;
	}

	private static void fresh() {
		Context.flushSession();
		Context.clearSession();
	}

	private static String id(String uuid) { return Context.getConceptService().getConceptByUuid(uuid).getConceptId().toString(); }

	private static void type(String uuid, String format) {
		PersonAttributeType type = new PersonAttributeType();
		type.setUuid(uuid);
		type.setName("Test " + uuid);
		type.setDescription(type.getName());
		type.setFormat(format);
		Context.getPersonService().savePersonAttributeType(type);
	}

	private static void concept(String uuid) {
		Concept concept = new Concept();
		concept.setUuid(uuid);
		concept.addName(new ConceptName("Test " + uuid, Context.getLocale()));
		concept.addDescription(new ConceptDescription("Test", Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName("N/A"));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		Context.getConceptService().saveConcept(concept);
	}
}
