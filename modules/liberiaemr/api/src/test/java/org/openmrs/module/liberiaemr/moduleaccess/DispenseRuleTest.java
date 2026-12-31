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
import java.util.function.Consumer;
import org.aopalliance.intercept.MethodInvocation;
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

/** What is dispensed is what was prescribed. Order 1 of the test data: ASPIRIN 325.0mg, quantity 1 with 10 refills. */
public class DispenseRuleTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private DrugOrder ordered;

	@Before public void prescription() {
		ModuleAccessInstaller.install();
		ordered = (DrugOrder) Context.getOrderService().getOrder(1);
	}

	@Test public void aPrescriptionIsDispensedInPartsUntilNothingIsLeft() throws Exception {
		as("Pharmacist");
		assertNotNull(save(asOrdered(4.0)).getId());
		assertNotNull(save(asOrdered(7.0)).getId());
		assertRefused("More than is left on the prescription.", asOrdered(0.5));
		assertRefused("More than is left on the prescription.", asOrdered(12.0));
	}

	@Test public void aVoidedDispenseDoesNotCount() throws Exception {
		MedicationDispense wrong = save(asOrdered(11.0));
		service().voidMedicationDispense(wrong, "entered twice");
		Context.flushSession();
		as("Pharmacist");
		assertNotNull(save(asOrdered(11.0)).getId());
	}

	@Test public void aSavedDispenseIsNotCountedAgainstItself() throws Exception {
		as("Pharmacist");
		MedicationDispense saved = save(asOrdered(11.0));
		saved.setQuantity(10.0);
		assertNotNull(save(saved));
		saved.setQuantity(12.0);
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
		assertNotNull(save(asOrdered(11.0)).getId());
		// Nothing is left, and the prescription can still be closed.
		assertNotNull(save(paused()).getId());
	}

	@Test public void anEarlierDispenseCanBeCorrectedStepByStep() throws Exception {
		Concept other = Context.getConceptService().getConcept(5497);
		MedicationDispense earlier = asOrdered(50.0);
		earlier.setDrug(Context.getConceptService().getDrug(2));
		earlier.setConcept(earlier.getDrug().getConcept());
		earlier.setDose(500.0);
		earlier.setDoseUnits(other);
		earlier.setRoute(other);
		earlier.setFrequency(Context.getOrderService().getOrderFrequency(2));
		earlier.setQuantityUnits(other);
		save(earlier);
		as("Pharmacist");
		earlier.setQuantity(20.0);
		assertNotNull(save(earlier));
		earlier.setDose(ordered.getDose());
		assertNotNull(save(earlier));
		// Away from the prescription again, or up, is a change. The edit is not yet in the database.
		earlier.setDose(500.0);
		assertRefused("Not the same as the prescription: dose. A change needs a new prescription.", earlier);
		earlier.setDose(ordered.getDose());
		earlier.setQuantity(21.0);
		assertRefused("More than is left on the prescription.", earlier);
		earlier.setQuantity(20.0);
		earlier.setDrug(ordered.getDrug());
		earlier.setConcept(ordered.getConcept());
		assertNotNull(save(earlier));
		// Moved to another prescription it is a new dispense.
		earlier.setDrugOrder((DrugOrder) Context.getOrderService().getOrder(111));
		assertRefused("Not the same as the prescription: dose unit, route, frequency, dispensing unit."
		        + " A change needs a new prescription.", earlier);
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
		assertRefused("Not the same as the prescription: " + what + ". A change needs a new prescription.", given);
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
