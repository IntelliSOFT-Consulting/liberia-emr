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
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.hibernate.StatelessSession;
import org.hibernate.query.NativeQuery;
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
 * corrected, what stays as it was stored, or a quantity that is not raised, is accepted too. Values that mean
 * something only together (medicine, dose, unit, and frequency) are never taken partly from each.
 */
final class DispenseRule {
	private static final double ROUNDING = 1e-6;
	private static final String OF_ORDER = "select medication_dispense_id from medication_dispense where drug_order_id = :id";
	private static final Semaphore SECOND_CONNECTION = new Semaphore(1, true);
	/** Not final for the tests. */
	static int secondsToWait = 10;

	private DispenseRule() { }

	static void require(MedicationDispense given) {
		DrugOrder ordered = given.getDrugOrder();
		if (ordered == null) { throw refusal(given, "A dispense names the prescription it is for."); }
		lock(ordered);
		MedicationDispense stored = stored(given, ordered);
		boolean storedMedicine = stored != null && Objects.equals(given.getDrug(), stored.getDrug())
		        && same(given.getConcept(), stored.getConcept());
		boolean storedDirections = storedMedicine && sameDose(given.getDose(), stored.getDose())
		        && same(given.getDoseUnits(), stored.getDoseUnits())
		        && same(concept(given.getFrequency()), concept(stored.getFrequency()));
		boolean storedQuantity = storedMedicine && given.getQuantity() != null && stored.getQuantity() != null
		        && same(given.getQuantityUnits(), stored.getQuantityUnits())
		        && given.getQuantity() <= stored.getQuantity() + ROUNDING;
		List<String> changed = new ArrayList<>();
		if (!storedDirections) {
			// A prescription may name a medicine without a product. Medicines are compared exactly, never by a shared code.
			if (!Objects.equals(given.getDrug(), ordered.getDrug())
			        || (given.getConcept() != null && !given.getConcept().equals(ordered.getConcept()))) {
				changed.add("medicine");
			}
			if (given.getDose() != null && !sameDose(given.getDose(), ordered.getDose())) { changed.add("dose"); }
			if (differs(given.getDoseUnits(), ordered.getDoseUnits())) { changed.add("dose unit"); }
			if (differs(concept(given.getFrequency()), concept(ordered.getFrequency()))) { changed.add("frequency"); }
		}
		if (differs(given.getRoute(), ordered.getRoute()) && (stored == null || differs(given.getRoute(), stored.getRoute()))) {
			changed.add("route");
		}
		if (!storedQuantity && differs(given.getQuantityUnits(), ordered.getQuantityUnits())) { changed.add("dispensing unit"); }
		if (!changed.isEmpty()) {
			throw refusal(given, "Not the same as the prescription: " + String.join(", ", changed)
			        + ". A change needs a new prescription.");
		}
		requireQuantity(given, ordered, storedQuantity);
	}

	/** The page counts in the same way: quantity ordered, once more for each refill, less all that was dispensed. */
	private static void requireQuantity(MedicationDispense given, DrugOrder ordered, boolean notRaised) {
		if (given.getQuantity() == null) { return; }
		if (given.getQuantity() < 0) { throw refusal(given, "The quantity dispensed cannot be below zero."); }
		if (ordered.getQuantity() == null || notRaised) { return; }
		int refills = ordered.getNumRefills() == null ? 0 : ordered.getNumRefills();
		double left = ordered.getQuantity() * (1 + refills) - dispensedBefore(given, ordered);
		if (given.getQuantity() > left + ROUNDING) { throw refusal(given, "More than is left on the prescription."); }
	}

	/** Until the save is done, no other dispense of this prescription is decided. Comes before every other read here. */
	private static void lock(DrugOrder ordered) {
		if (ordered.getOrderId() != null) {
			query("select order_id from orders where order_id = :id for update").setParameter("id", ordered.getOrderId()).list();
		}
	}

	/**
	 * What the database holds now for this dispense of this prescription, or null. The columns are read, because the
	 * entity in the session already has the caller's edit, which is not flushed.
	 */
	private static MedicationDispense stored(MedicationDispense given, DrugOrder ordered) {
		Object[] row = given.getId() == null ? null : row(given.getId());
		if (row == null || deleted(row) || !Objects.equals(integer(row[9]), ordered.getOrderId())) { return null; }
		MedicationDispense stored = new MedicationDispense();
		stored.setQuantity(number(row[0]));
		stored.setDose(number(row[2]));
		stored.setDrug(entity(Drug.class, row[3]));
		stored.setConcept(entity(Concept.class, row[4]));
		stored.setDoseUnits(entity(Concept.class, row[5]));
		stored.setRoute(entity(Concept.class, row[6]));
		stored.setFrequency(entity(OrderFrequency.class, row[7]));
		stored.setQuantityUnits(entity(Concept.class, row[8]));
		return stored;
	}

	/**
	 * The other dispenses of this prescription. The transaction may have started before another save was committed, and
	 * then does not find that row in MariaDB, so the ids are also read in a session of their own. The session of the
	 * caller adds the rows that it has not committed.
	 */
	private static double dispensedBefore(MedicationDispense given, DrugOrder ordered) {
		if (ordered.getOrderId() == null) { return 0; }
		Set<Integer> ids = new HashSet<>(ids(query(OF_ORDER), ordered));
		ids.addAll(committed(given, ordered));
		ids.remove(given.getId());
		double sum = 0;
		for (Integer id : ids) {
			Object[] row = row(id);
			if (row != null && !deleted(row) && row[0] != null && Objects.equals(integer(row[9]), ordered.getOrderId())) {
				sum += number(row[0]);
			}
		}
		return sum;
	}

	/**
	 * This takes a second connection, and the pool lets a caller wait for one without end. If every connection were held
	 * by a dispense that waits here, none would be given back. So one at a time waits for the pool, and the others give up.
	 */
	private static List<Integer> committed(MedicationDispense given, DrugOrder ordered) {
		boolean mine = false;
		try {
			mine = SECOND_CONNECTION.tryAcquire(secondsToWait, TimeUnit.SECONDS);
			if (!mine) { throw refusal(given, "The server is busy. Try again."); }
			try (StatelessSession other = Context.getRegisteredComponents(SessionFactory.class).get(0).openStatelessSession()) {
				other.beginTransaction();
				try { return ids(other.createNativeQuery(OF_ORDER), ordered); }
				finally { other.getTransaction().rollback(); }
			}
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw refusal(given, "The server is busy. Try again.");
		}
		finally {
			if (mine) { SECOND_CONNECTION.release(); }
		}
	}

	private static List<Integer> ids(NativeQuery<?> query, DrugOrder ordered) {
		List<Integer> ids = new ArrayList<>();
		for (Object id : query.setParameter("id", ordered.getOrderId()).list()) { ids.add(integer(id)); }
		return ids;
	}

	/**
	 * The row as it is now, not as it was when the transaction started. One row is locked by its primary key: a
	 * lock on a range would also stop new rows of other prescriptions, and two of those can block each other.
	 */
	private static Object[] row(Integer id) {
		List<?> rows = query("select quantity, voided, dose, drug_id, concept, dose_units, route, frequency, quantity_units,"
		        + " drug_order_id from medication_dispense where medication_dispense_id = :id for update").setParameter("id", id).list();
		return rows.isEmpty() ? null : (Object[]) rows.get(0);
	}

	private static NativeQuery<?> query(String sql) {
		return session().createNativeQuery(sql).setHibernateFlushMode(FlushMode.MANUAL);
	}

	private static Session session() {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
	}

	private static boolean deleted(Object[] row) {
		return row[1] instanceof Number ? ((Number) row[1]).intValue() != 0 : Boolean.TRUE.equals(row[1]);
	}

	private static Integer integer(Object value) { return value == null ? null : ((Number) value).intValue(); }

	private static Double number(Object value) { return value == null ? null : ((Number) value).doubleValue(); }

	private static <T> T entity(Class<T> type, Object id) { return id == null ? null : session().get(type, integer(id)); }

	private static boolean sameDose(Double given, Double other) {
		return given == null || other == null ? given == other : Math.abs(given - other) <= ROUNDING;
	}

	/** For a stored value: leaving it out is a change too. */
	private static boolean same(Concept given, Concept stored) { return given == null ? stored == null : !differs(given, stored); }

	/** REST answers 400 and lists the errors object, so the reason has to be in it as well as in the message. */
	private static ValidationException refusal(MedicationDispense given, String reason) {
		Errors errors = new BindException(given, "dispense");
		errors.reject("liberiaemr.dispense.notAsPrescribed", reason);
		return new ValidationException(reason, errors);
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
