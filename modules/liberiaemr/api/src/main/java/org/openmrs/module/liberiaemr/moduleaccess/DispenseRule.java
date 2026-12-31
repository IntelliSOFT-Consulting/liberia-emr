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

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.openmrs.Concept;
import org.openmrs.ConceptMap;
import org.openmrs.ConceptMapType;
import org.openmrs.Drug;
import org.openmrs.DrugOrder;
import org.openmrs.MedicationDispense;
import org.openmrs.OrderFrequency;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

/**
 * What is dispensed is what was prescribed: the same medicine, dose, route, and frequency, and no more than is left.
 * Anything else needs a new prescription. The Dispensing page works the same way. See docs/metadata-specs/pharmacy.md
 * for the interim rule on substitution, and for why no other product is accepted yet.
 *
 * <p>A value that the dispense leaves out is not a change: pause and close send no dose or quantity. The text
 * instructions are not compared, because the page lets the pharmacist write in them. When an earlier dispense is
 * corrected, a value that stays as it was stored, or a quantity that is not raised, is accepted too.
 */
final class DispenseRule {
	private static final double ROUNDING = 1e-6;

	private DispenseRule() { }

	static void require(MedicationDispense given) {
		DrugOrder ordered = given.getDrugOrder();
		if (ordered == null) { throw refusal(given, "A dispense names the prescription it is for."); }
		MedicationDispense stored = stored(given, ordered);
		List<String> changed = new ArrayList<>();
		// A prescription may name a medicine without a product. Medicines are compared exactly, never by a shared code.
		if (!sameMedicine(given, ordered.getDrug(), ordered.getConcept())
		        && (stored == null || !sameMedicine(given, stored.getDrug(), stored.getConcept()))) {
			changed.add("medicine");
		}
		if (!sameDose(given, ordered.getDose()) && (stored == null || !sameDose(given, stored.getDose()))) { changed.add("dose"); }
		check(changed, "dose unit", given.getDoseUnits(), ordered.getDoseUnits(), stored == null ? null : stored.getDoseUnits());
		check(changed, "route", given.getRoute(), ordered.getRoute(), stored == null ? null : stored.getRoute());
		check(changed, "frequency", concept(given.getFrequency()), concept(ordered.getFrequency()),
		    stored == null ? null : concept(stored.getFrequency()));
		check(changed, "dispensing unit", given.getQuantityUnits(), ordered.getQuantityUnits(),
		    stored == null ? null : stored.getQuantityUnits());
		if (!changed.isEmpty()) {
			throw refusal(given, "Not the same as the prescription: " + String.join(", ", changed)
			        + ". A change needs a new prescription.");
		}
		requireQuantity(given, ordered, stored);
	}

	/** The page counts in the same way: quantity ordered, once more for each refill, less all that was dispensed. */
	private static void requireQuantity(MedicationDispense given, DrugOrder ordered, MedicationDispense stored) {
		if (given.getQuantity() == null) { return; }
		if (given.getQuantity() < 0) { throw refusal(given, "The quantity dispensed cannot be below zero."); }
		if (ordered.getQuantity() == null) { return; }
		if (stored != null && stored.getQuantity() != null && given.getQuantity() <= stored.getQuantity() + ROUNDING) { return; }
		int refills = ordered.getNumRefills() == null ? 0 : ordered.getNumRefills();
		double left = ordered.getQuantity() * (1 + refills) - dispensedBefore(given, ordered);
		if (given.getQuantity() > left + ROUNDING) { throw refusal(given, "More than is left on the prescription."); }
	}

	/**
	 * What the database holds now for this dispense of this prescription, or null. The columns are selected one by
	 * one, because the entity in the session already has the caller's edit. That edit is not flushed.
	 */
	private static MedicationDispense stored(MedicationDispense given, DrugOrder ordered) {
		Object[] row = (Object[]) session().createQuery("select d.quantity, d.dose, drug, concept, doseUnits, route, frequency,"
		                + " quantityUnits from MedicationDispense d left join d.drug drug left join d.concept concept"
		                + " left join d.doseUnits doseUnits left join d.route route left join d.frequency frequency"
		                + " left join d.quantityUnits quantityUnits"
		                + " where d.uuid = :given and d.drugOrder.uuid = :order and d.voided = false")
		        .setParameter("given", given.getUuid()).setParameter("order", ordered.getUuid())
		        .setFlushMode(FlushMode.MANUAL).uniqueResult();
		if (row == null) { return null; }
		MedicationDispense stored = new MedicationDispense();
		stored.setQuantity((Double) row[0]);
		stored.setDose((Double) row[1]);
		stored.setDrug((Drug) row[2]);
		stored.setConcept((Concept) row[3]);
		stored.setDoseUnits((Concept) row[4]);
		stored.setRoute((Concept) row[5]);
		stored.setFrequency((OrderFrequency) row[6]);
		stored.setQuantityUnits((Concept) row[7]);
		return stored;
	}

	private static Session session() {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
	}

	private static boolean sameMedicine(MedicationDispense given, Drug drug, Concept concept) {
		return Objects.equals(given.getDrug(), drug) && (given.getConcept() == null || given.getConcept().equals(concept));
	}

	private static boolean sameDose(MedicationDispense given, Double dose) {
		return given.getDose() == null || (dose != null && Math.abs(given.getDose() - dose) <= ROUNDING);
	}

	private static void check(List<String> changed, String what, Concept given, Concept ordered, Concept stored) {
		if (differs(given, ordered) && differs(given, stored)) { changed.add(what); }
	}

	/** REST answers 400 and lists the errors object, so the reason has to be in it as well as in the message. */
	private static ValidationException refusal(MedicationDispense given, String reason) {
		Errors errors = new BindException(given, "dispense");
		errors.reject("liberiaemr.dispense.notAsPrescribed", reason);
		return new ValidationException(reason, errors);
	}

	/**
	 * The prescription is locked until the save is done, so that two saves at once cannot both take what is left. The
	 * rows are read with a lock too: a plain read in MariaDB would not see a save that has just finished. H2 cannot
	 * lock a sum, so they are added here.
	 */
	private static double dispensedBefore(MedicationDispense given, DrugOrder ordered) {
		session().createNativeQuery("select order_id from orders where uuid = :ordered for update")
		        .setParameter("ordered", ordered.getUuid()).setHibernateFlushMode(FlushMode.MANUAL).list();
		double sum = 0;
		for (Object quantity : session().createNativeQuery("select quantity from medication_dispense"
		                + " where drug_order_id = :ordered and voided = :voided and uuid <> :given for update")
		        .setParameter("ordered", ordered.getOrderId()).setParameter("voided", false)
		        .setParameter("given", given.getUuid()).setHibernateFlushMode(FlushMode.MANUAL).list()) {
			if (quantity != null) { sum += ((Number) quantity).doubleValue(); }
		}
		return sum;
	}

	private static Concept concept(OrderFrequency frequency) { return frequency == null ? null : frequency.getConcept(); }

	/** For units, routes, and frequencies. */
	private static boolean differs(Concept given, Concept ordered) {
		return given != null && !given.equals(ordered) && (ordered == null || !sameAs(given, ordered));
	}

	/** FHIR sends a unit as its SNOMED CT code, which can come back as another concept with that code. */
	private static boolean sameAs(Concept given, Concept ordered) {
		for (ConceptMap one : given.getConceptMappings()) {
			for (ConceptMap other : ordered.getConceptMappings()) {
				if (exact(one) && exact(other) && one.getConceptReferenceTerm().equals(other.getConceptReferenceTerm())) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean exact(ConceptMap map) {
		return map.getConceptMapType() != null && ConceptMapType.SAME_AS_MAP_TYPE_UUID.equals(map.getConceptMapType().getUuid());
	}
}
