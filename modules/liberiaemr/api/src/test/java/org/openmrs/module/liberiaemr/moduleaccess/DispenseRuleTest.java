/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.Consumer;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.SessionFactory;
import org.hibernate.StatelessSession;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.DrugOrder;
import org.openmrs.MedicationDispense;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.MedicationDispenseService;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller.DispenseAdvice;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.test.context.transaction.AfterTransaction;

/** What is dispensed is what was prescribed. Order 1 of the test data: ASPIRIN 325.0mg, quantity 1 with 10 refills. */
public class DispenseRuleTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private DrugOrder ordered;

	@Before public void prescription() {
		ModuleAccessInstaller.install();
		ordered = (DrugOrder) Context.getOrderService().getOrder(1);
	}

	/** The rows of {@link #committed} are not undone with the test. */
	@AfterTransaction public void removeCommitted() {
		inOwnTransaction("delete from medication_dispense where drug_order_id = 1");
	}

	@Test public void aPrescriptionIsDispensedInPartsUntilNothingIsLeft() throws Exception {
		as("Pharmacist");
		assertRefused("More than is left on the prescription.", asOrdered(12.0));
		committed(4.0, false);
		assertRefused("More than is left on the prescription.", asOrdered(7.5));
		assertNotNull(save(asOrdered(7.0)).getId());
		committed(7.0, false);
		assertRefused("More than is left on the prescription.", asOrdered(0.5));
	}

	@Test public void aVoidedDispenseDoesNotCount() throws Exception {
		committed(11.0, true);
		as("Pharmacist");
		assertNotNull(save(asOrdered(11.0)).getId());
	}

	@Test public void aSavedDispenseIsNotCountedAgainstItself() throws Exception {
		committed(4.0, false);
		MedicationDispense saved = service().getMedicationDispenseByUuid(committed(3.0, false));
		as("Pharmacist");
		saved.setQuantity(7.0);
		assertNotNull(save(saved));
		saved.setQuantity(7.5);
		assertRefused("More than is left on the prescription.", saved);
	}

	@Test public void anythingOtherThanPrescribedIsRefusedWithTheReason() throws Exception {
		Concept other = Context.getConceptService().getConcept(5497);
		as("Pharmacist");
		assertChange("medicine", d -> d.setDrug(Context.getConceptService().getDrug(2)));
		assertChange("medicine", d -> d.setDrug(null));
		assertChange("medicine", d -> d.setConcept(other));
		assertChange("dose", d -> d.setDose(500.0));
		assertChange("dose unit", d -> d.setDoseUnits(other));
		assertChange("route", d -> d.setRoute(other));
		assertChange("frequency", d -> d.setFrequency(Context.getOrderService().getOrderFrequency(2)));
		assertChange("dispensing unit", d -> d.setQuantityUnits(other));
		assertChange("dose, route", d -> { d.setDose(1.0); d.setRoute(other); });
		MedicationDispense negative = asOrdered(-1.0);
		assertRefused("The quantity dispensed cannot be below zero.", negative);
		MedicationDispense unlinked = asOrdered(1.0);
		unlinked.setDrugOrder(null);
		assertRefused("A dispense names the prescription it is for.", unlinked);
	}

	@Test public void markingItAsASubstitutionDoesNotOpenAnotherProduct() throws Exception {
		as("Pharmacist");
		assertChange("medicine", d -> {
			d.setDrug(Context.getConceptService().getDrug(2));
			d.setWasSubstituted(true);
			d.setSubstitutionType(Context.getConceptService().getConcept(5497));
			d.setSubstitutionReason(Context.getConceptService().getConcept(5497));
		});
	}

	@Test public void pauseAndCloseSendNoDoseOrQuantity() throws Exception {
		as("Pharmacist");
		assertNotNull(save(paused()).getId());
		committed(11.0, false);
		// Nothing is left, and the prescription can still be closed.
		assertNotNull(save(paused()).getId());
	}

	@Test public void anEarlierDispenseCanBeCorrected() throws Exception {
		MedicationDispense earlier = earlier();
		as("Pharmacist");
		earlier.setQuantity(20.0);
		assertNotNull(save(earlier));
		earlier.setQuantity(21.0);
		assertNotPrescribed("dispensing unit", earlier);
		earlier.setQuantity(20.0);
		earlier.setRoute(ordered.getRoute());
		assertNotNull(save(earlier));
		earlier.setDrug(ordered.getDrug());
		earlier.setConcept(ordered.getConcept());
		earlier.setDose(ordered.getDose());
		earlier.setDoseUnits(ordered.getDoseUnits());
		earlier.setFrequency(ordered.getFrequency());
		earlier.setQuantityUnits(ordered.getQuantityUnits());
		assertRefused("More than is left on the prescription.", earlier);
		earlier.setQuantity(11.0);
		assertNotNull(save(earlier));
		// Back again is a change. The edit is not yet in the database.
		earlier.setDose(500.0);
		assertNotPrescribed("dose", earlier);
	}

	/** 500 of one unit is not 500 of another, and neither the stored nor the prescribed dose. */
	@Test public void aCorrectionDoesNotMixTheStoredAndThePrescribedDirections() throws Exception {
		MedicationDispense earlier = earlier();
		as("Pharmacist");
		assertMix(earlier, "medicine, dose, frequency", d -> d.setDoseUnits(ordered.getDoseUnits()));
		assertMix(earlier, "medicine, dose, frequency", d -> d.setDoseUnits(null));
		assertMix(earlier, "medicine, dose unit, frequency", d -> d.setDose(ordered.getDose()));
		assertMix(earlier, "medicine, dose, dose unit", d -> d.setFrequency(ordered.getFrequency()));
		assertMix(earlier, "dose, dose unit, frequency, dispensing unit", d -> {
			d.setDrug(ordered.getDrug());
			d.setConcept(ordered.getConcept());
		});
	}

	@Test public void aQuantityIsNotHigherOnlyInTheStoredUnit() throws Exception {
		MedicationDispense earlier = asOrdered(50.0);
		earlier.setQuantityUnits(Context.getConceptService().getConcept(5497));
		save(earlier);
		as("Pharmacist");
		earlier.setQuantityUnits(ordered.getQuantityUnits());
		assertRefused("More than is left on the prescription.", earlier);
		earlier.setQuantityUnits(null);
		assertRefused("More than is left on the prescription.", earlier);
		earlier.setQuantityUnits(Context.getConceptService().getConcept(5497));
		earlier.setQuantity(49.0);
		assertNotNull(save(earlier));
	}

	@Test public void movedToAnotherPrescriptionItIsANewDispense() throws Exception {
		MedicationDispense earlier = earlier();
		as("Pharmacist");
		earlier.setDrugOrder((DrugOrder) Context.getOrderService().getOrder(111));
		assertNotPrescribed("medicine, dose, dose unit, frequency, route, dispensing unit", earlier);
	}

	/** Every dispense of the page needs a second connection for a moment. A full pool must not stop them for good. */
	@Test public void aDispenseGivesUpWhenNoConnectionIsLeft() throws Exception {
		java.lang.reflect.Field field = DispenseRule.class.getDeclaredField("SECOND_CONNECTION");
		field.setAccessible(true);
		java.util.concurrent.Semaphore turn = (java.util.concurrent.Semaphore) field.get(null);
		as("Pharmacist");
		int before = DispenseRule.secondsToWait;
		DispenseRule.secondsToWait = 0;
		turn.acquire();
		try { assertRefused("The server is busy. Try again.", asOrdered(1.0)); }
		finally {
			turn.release();
			DispenseRule.secondsToWait = before;
		}
		assertNotNull(save(asOrdered(1.0)).getId());
	}

	private MedicationDispense earlier() {
		Concept other = Context.getConceptService().getConcept(5497);
		MedicationDispense earlier = asOrdered(50.0);
		earlier.setDrug(Context.getConceptService().getDrug(2));
		earlier.setConcept(earlier.getDrug().getConcept());
		earlier.setDose(500.0);
		earlier.setDoseUnits(other);
		earlier.setRoute(other);
		earlier.setFrequency(Context.getOrderService().getOrderFrequency(2));
		earlier.setQuantityUnits(other);
		return save(earlier);
	}

	private void assertMix(MedicationDispense earlier, String what, Consumer<MedicationDispense> change) {
		MedicationDispense edited = asOrdered(earlier.getQuantity());
		edited.setId(earlier.getId());
		edited.setUuid(earlier.getUuid());
		edited.setDrug(earlier.getDrug());
		edited.setConcept(earlier.getConcept());
		edited.setDose(earlier.getDose());
		edited.setDoseUnits(earlier.getDoseUnits());
		edited.setRoute(earlier.getRoute());
		edited.setFrequency(earlier.getFrequency());
		edited.setQuantityUnits(earlier.getQuantityUnits());
		DispenseRule.require(edited);
		change.accept(edited);
		assertNotPrescribed(what, edited);
	}

	private void assertNotPrescribed(String what, MedicationDispense given) {
		assertRefused("Not the same as the prescription: " + what + ". A change needs a new prescription.", given);
	}

	/** The page sends the text instructions as edited, and "as needed" as false for every prescription. */
	@Test public void theInstructionsMayDiffer() throws Exception {
		as("Pharmacist");
		MedicationDispense given = asOrdered(1.0);
		given.setDosingInstructions("With food");
		given.setAsNeeded(!Boolean.TRUE.equals(ordered.getAsNeeded()));
		assertNotNull(save(given).getId());
	}

	@Test public void aFreeTextPrescriptionIsDispensed() throws Exception {
		ordered = (DrugOrder) Context.getOrderService().getOrder(222);
		assertNull(ordered.getDose());
		as("Pharmacist");
		assertNotNull(save(asOrdered(3.0)).getId());
		assertChange("dose", d -> d.setDose(1.0));
	}

	/** FHIR sends a unit as its SNOMED CT code, which can come back as another concept with the same code. */
	@Test public void aUnitWithTheSameCodeIsTheSameUnit() throws Exception {
		ordered = ordered.copy();
		ordered.setDoseUnits(Context.getConceptService().getConcept(4088));
		as("Pharmacist");
		MedicationDispense given = asOrdered(1.0);
		given.setDoseUnits(Context.getConceptService().getConcept(4089));
		DispenseRule.require(given);
	}

	@Test public void aDispenseSavedEarlierIsStillRead() throws Exception {
		MedicationDispense earlier = asOrdered(50.0);
		earlier.setDose(500.0);
		save(earlier);
		as("Pharmacist");
		assertEquals(500.0, service().getMedicationDispenseByUuid(earlier.getUuid()).getDose(), 0);
	}

	@Test public void theFhirCallRefusesForEveryRoleThatDispenses() throws Throwable {
		for (String role : new String[] { "Pharmacist", "Nurse", "Midwife", "Physician Assistant", "Facility in-charge",
		        "Systems Administrator" }) {
			Context.authenticate("admin", "test");
			as(role);
			assertEquals("saved", new DispenseAdvice().invoke(createOrUpdate(asOrdered(1.0))));
			MedicationDispense other = asOrdered(1.0);
			other.setDose(500.0);
			try {
				new DispenseAdvice().invoke(createOrUpdate(other));
				fail(role);
			}
			catch (RuntimeException e) {
				assertTrue(role + e, e.getMessage().contains("dose. A change needs a new prescription."));
			}
		}
	}

	private void assertChange(String what, Consumer<MedicationDispense> change) {
		MedicationDispense given = asOrdered(1.0);
		change.accept(given);
		assertNotPrescribed(what, given);
	}

	private void assertRefused(String reason, MedicationDispense given) {
		try {
			service().saveMedicationDispense(given);
			fail("Expected: " + reason);
		}
		catch (ValidationException e) {
			assertEquals(reason, e.getMessage());
			assertEquals("REST lists this one", reason, e.getErrors().getGlobalErrors().get(0).getDefaultMessage());
		}
	}

	private static MedicationDispense save(MedicationDispense given) {
		MedicationDispense saved = service().saveMedicationDispense(given);
		Context.flushSession();
		return saved;
	}

	/** A dispense of order 1 that another request has saved. Returns its uuid. */
	private static String committed(double quantity, boolean voided) {
		String uuid = UUID.randomUUID().toString();
		inOwnTransaction("insert into medication_dispense (uuid, patient_id, concept, drug_id, status, drug_order_id, quantity,"
		        + " voided, creator, date_created) values ('" + uuid + "', 7, 88, 3, 5497, 1, " + quantity + ", " + voided
		        + ", 1, '2026-01-01')");
		return uuid;
	}

	private static void inOwnTransaction(String sql) {
		try (StatelessSession other = Context.getRegisteredComponents(SessionFactory.class).get(0).openStatelessSession()) {
			other.beginTransaction();
			other.createNativeQuery(sql).executeUpdate();
			other.getTransaction().commit();
		}
	}

	private static MedicationDispenseService service() { return Context.getService(MedicationDispenseService.class); }

	private MedicationDispense paused() {
		MedicationDispense given = new MedicationDispense();
		given.setPatient(ordered.getPatient());
		given.setDrugOrder(ordered);
		given.setDrug(ordered.getDrug());
		given.setConcept(ordered.getConcept());
		given.setStatus(Context.getConceptService().getConcept(5497));
		return given;
	}

	private MedicationDispense asOrdered(double quantity) {
		MedicationDispense given = paused();
		given.setDose(ordered.getDose());
		given.setDoseUnits(ordered.getDoseUnits());
		given.setRoute(ordered.getRoute());
		given.setFrequency(ordered.getFrequency());
		given.setQuantity(quantity);
		given.setQuantityUnits(ordered.getQuantityUnits());
		return given;
	}

	private static MethodInvocation createOrUpdate(final MedicationDispense given) {
		return new MethodInvocation() {
			@Override
			public Method getMethod() {
				try { return Dao.class.getMethod("createOrUpdate", MedicationDispense.class); }
				catch (NoSuchMethodException e) { throw new IllegalStateException(e); }
			}
			@Override
			public Object[] getArguments() { return new Object[] { given }; }
			@Override
			public Object proceed() { return "saved"; }
			@Override
			public Object getThis() { return null; }
			@Override
			public AccessibleObject getStaticPart() { return getMethod(); }
		};
	}

	interface Dao { MedicationDispense createOrUpdate(MedicationDispense given); }

	private void as(String roleName) throws Exception {
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : new String[] { "Manage Pharmacy", PrivilegeConstants.EDIT_MEDICATION_DISPENSE,
		        PrivilegeConstants.GET_MEDICATION_DISPENSE, PrivilegeConstants.GET_CONCEPTS, "Get Order Frequencies" }) {
			Privilege privilege = Context.getUserService().getPrivilege(name);
			role.addPrivilege(privilege == null ? Context.getUserService().savePrivilege(new Privilege(name, name)) : privilege);
		}
		Context.getUserService().saveRole(role);
		Person person = new Person();
		person.addName(new PersonName("Test", null, "User"));
		person.setGender("F");
		User user = new User(Context.getPersonService().savePerson(person));
		user.setUsername("dispense-" + System.nanoTime());
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.authenticate(user.getUsername(), PASSWORD);
	}
}
