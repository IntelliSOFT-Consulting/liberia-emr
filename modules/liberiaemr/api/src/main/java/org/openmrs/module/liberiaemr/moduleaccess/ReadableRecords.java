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
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.persistence.criteria.AbstractQuery;
import javax.persistence.criteria.CriteriaBuilder;
import javax.persistence.criteria.Expression;
import javax.persistence.criteria.From;
import javax.persistence.criteria.JoinType;
import javax.persistence.criteria.Predicate;
import javax.persistence.criteria.Root;
import javax.persistence.criteria.Subquery;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.Diagnosis;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.MedicationDispense;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.OrderType;
import org.openmrs.TestOrder;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership;
import org.openmrs.util.PrivilegeConstants;

/**
 * The read decision of {@link ModuleAccessGuard} and {@link EncounterViewPrivilege}, written as a condition of a
 * query, so that the database counts, sorts, and pages only the records that the caller may read.
 *
 * <p>The guard decides an encounter from its type and its form alone. Every pair of a stored type and a stored form
 * is therefore put to the same classifier once, and the condition names the pairs that may be read. A pair that is
 * not named is left out. The two must always agree: {@code ReadableRecordsTest} compares them record by record.
 *
 * <p>An observation is also decided from its order and from the groups around it. The condition follows
 * {@value #GROUPS} groups. Where it cannot be exact it lets the record through, and the response filter, which
 * decides every record again, leaves it out: a record nested deeper, or a group whose members were recorded in
 * encounters of different modules. No form or module of the distribution stores either.
 */
final class ReadableRecords {
	/** Around one observation. A form stores one, a panel of tests two. */
	private static final int GROUPS = 3;
	/** In place of a module. */
	private static final String UNRELATED = "unrelated";
	private static final String EXCLUDED = "excluded";
	/** An encounter without a form. */
	private static final Integer NO_FORM = -1;
	/** The orders that an observation's module can come from. */
	private static final List<ModuleAccess> BY_ORDER = Arrays.asList(ModuleAccess.LABORATORY, ModuleAccess.PHARMACY);
	private static final ModuleRecordClassifier CLASSIFIER = new ModuleRecordClassifier();
	private static volatile Pairs lastPairs;

	private final boolean matrix;
	private final Set<Object> modules = new HashSet<>();
	private final boolean encounters;
	private final Pairs pairs;
	/** The types without a view privilege, or with one that the caller holds. Null when that is every type. */
	private final Set<Integer> viewable;
	/** Null until a query needs them. */
	private Map<Object, Set<Integer>> orderTypes;

	private ReadableRecords(boolean matrix, List<Object[]> types, Set<String> refused) {
		this.matrix = matrix;
		encounters = ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS);
		if (refused.isEmpty()) { viewable = null; }
		else {
			viewable = new TreeSet<>();
			for (Object[] type : types) { if (!refused.contains(type[1].toString())) { viewable.add(id(type)); } }
		}
		if (!matrix) {
			pairs = null;
			return;
		}
		Set<String> privileges = ModulePrivileges.current();
		for (ModuleAccess module : ModuleAccess.values()) {
			if (module.allows(privileges, Access.READ)) { modules.add(module); }
		}
		pairs = Pairs.of(types, EncounterViewPrivilege.rows("select form_id, uuid from form", null));
	}

	/** For each module: its order types. Not from the service, which asks for a privilege that few roles hold. */
	private Map<Object, Set<Integer>> orderTypes() {
		if (orderTypes == null) {
			orderTypes = new HashMap<>();
			for (Object type : Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
			        .createQuery("from OrderType").setFlushMode(FlushMode.MANUAL).list()) {
				Order order = new Order();
				order.setOrderType((OrderType) type);
				Object key = key(CLASSIFIER.assessOrder(order));
				if (key != null) { orderTypes.computeIfAbsent(key, any -> new TreeSet<>()).add(((OrderType) type).getOrderTypeId()); }
			}
		}
		return orderTypes;
	}

	/** Null when the caller may read every record, and a query stays as it is. */
	static ReadableRecords ofCaller() {
		boolean matrix = ModulePrivileges.matrixRole();
		Set<String> refused = EncounterViewPrivilege.refusedTypes();
		return !matrix && refused.isEmpty() ? null : new ReadableRecords(matrix,
		        EncounterViewPrivilege.rows("select encounter_type_id, uuid from encounter_type", null), refused);
	}

	/** Null when every record of this kind may be read. */
	Predicate condition(CriteriaBuilder build, AbstractQuery<?> query, Root<?> root) {
		Class<?> kind = root.getJavaType();
		if (kind == Encounter.class) { return encounter(build, root, encounters); }
		if (kind == Obs.class) { return observation(build, root); }
		if (kind == Diagnosis.class) {
			From<?, ?> encounter = root.join("encounter", JoinType.LEFT);
			Predicate readable = encounter(build, encounter, ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES));
			// Outside the modules, a diagnosis without an encounter is not decided.
			return matrix ? readable : build.or(build.isNull(root.get("encounter")), readable);
		}
		if ("FhirDiagnosticReport".equals(kind.getSimpleName())) { return report(build, query, root); }
		if (!matrix) { return null; }
		if (kind == DrugOrder.class || kind == TestOrder.class) {
			// An order whose type says one thing and whose class another cannot be decided.
			Set<Object> keys = new HashSet<>(modules);
			keys.remove(kind == DrugOrder.class ? ModuleAccess.LABORATORY : ModuleAccess.PHARMACY);
			return orderType(root).in(orders(keys));
		}
		if (kind == MedicationDispense.class) { return modules.contains(ModuleAccess.PHARMACY) ? null : build.disjunction(); }
		// FHIR also lists a visit as an encounter. These roles read their visits over REST.
		return kind == Visit.class ? build.disjunction() : null;
	}

	static boolean decides(Class<?> kind) {
		return Arrays.asList(Encounter.class, Obs.class, Diagnosis.class, DrugOrder.class, TestOrder.class,
		    MedicationDispense.class, Visit.class).contains(kind) || "FhirDiagnosticReport".equals(kind.getSimpleName());
	}

	/** {@code others}: whether the caller also reads what belongs to no module. */
	private Predicate encounter(CriteriaBuilder build, From<?, ?> encounter, boolean others) {
		List<Predicate> all = new ArrayList<>();
		if (matrix) {
			Set<Object> keys = new HashSet<>(modules);
			if (others) { keys.addAll(Arrays.asList(UNRELATED, EXCLUDED)); }
			all.add(pairs.in(build, encounter, keys));
		}
		if (viewable != null) { all.add(type(encounter).in(orNone(viewable))); }
		return build.and(all.toArray(new Predicate[0]));
	}

	/** See {@link ModuleAccessGuard#keepStoredReport}. */
	private Predicate report(CriteriaBuilder build, AbstractQuery<?> query, Root<?> report) {
		if (matrix && !encounters) { return build.disjunction(); }
		From<?, ?> encounter = report.join("encounter", JoinType.LEFT);
		Predicate noEncounter = build.isNull(report.get("encounter"));
		List<Predicate> all = new ArrayList<>();
		if (viewable != null) { all.add(build.or(noEncounter, type(encounter).in(orNone(viewable)))); }
		Subquery<Integer> results = query.subquery(Integer.class);
		From<?, ?> result = results.correlate((Root<?>) report).join("results");
		all.add(build.not(build.exists(results.select(build.literal(1)).where(isFalse(build, observation(build, result))))));
		if (matrix) {
			Subquery<Integer> orders = query.subquery(Integer.class);
			From<?, ?> order = orders.correlate((Root<?>) report).join("orders");
			all.add(build.not(build.exists(orders.select(build.literal(1)).where(isFalse(build, orderType(order).in(orders(modules)))))));
			Predicate namesRecords = build.or(build.isNotEmpty(report.get("results")), build.isNotEmpty(report.get("orders")));
			Expression<String> conclusion = report.get("conclusion");
			Predicate concludesNothing = build.or(build.isNull(conclusion), build.equal(build.length(conclusion), 0));
			all.add(build.or(noEncounter, encounter(build, encounter, true), build.and(namesRecords, concludesNothing)));
		}
		return build.and(all.toArray(new Predicate[0]));
	}

	/** Not {@code not}: a condition that is neither true nor false counts as false. */
	private static Predicate isFalse(CriteriaBuilder build, Predicate condition) {
		return build.equal(build.<Integer> selectCase().when(condition, 1).otherwise(0), 0);
	}

	// --- observations -----------------------------------------------------------------------------

	private Predicate observation(CriteriaBuilder build, From<?, ?> observation) {
		List<Level> levels = new ArrayList<>();
		for (From<?, ?> each = observation; levels.size() <= GROUPS; each = each.join("obsGroup", JoinType.LEFT)) {
			levels.add(new Level(build, each, levels.isEmpty() ? null : levels.get(levels.size() - 1)));
		}
		List<Predicate> all = new ArrayList<>();
		if (matrix) { all.add(build.or(ways(build, levels).toArray(new Predicate[0]))); }
		if (viewable != null) { all.add(viewed(build, levels)); }
		return build.and(all.toArray(new Predicate[0]));
	}

	/** The nearest encounter decides, from the observation outwards. */
	private Predicate viewed(CriteriaBuilder build, List<Level> levels) {
		Predicate outside = build.conjunction();
		for (int at = levels.size() - 1; at >= 0; at--) {
			Level level = levels.get(at);
			outside = build.or(type(level.encounter()).in(orNone(viewable)), build.and(level.noEncounter,
			    at == levels.size() - 1 ? build.conjunction() : build.or(level.outermost, outside)));
		}
		return outside;
	}

	/** See {@link ModuleRecordClassifier#assessObservation}. */
	private List<Predicate> ways(CriteriaBuilder build, List<Level> levels) {
		List<Predicate> ways = new ArrayList<>();
		// One module at every level that names an encounter or an order, the outermost included.
		for (Object module : modules) {
			if (!pairs.has(module) && !orderTypes().containsKey(module)) { continue; }
			ways.add(every(build, levels, level -> build.or(level.belongsTo(module), level.followsItsGroup())));
		}
		if (!ModulePrivileges.own(PrivilegeConstants.GET_OBS)) { return ways; }
		// No module at all. A member that names its own encounter then says something else than its group.
		if (encounters) {
			ways.add(every(build, levels, level -> build.or(level.belongsToNone(), level.followsItsGroup())));
		}
		// Triage and Vitals.
		if (pairs.has(EXCLUDED)) {
			List<Predicate> excluded = new ArrayList<>();
			for (Level level : levels) { excluded.add(level.encounterIn(Collections.<Object> singleton(EXCLUDED))); }
			ways.add(build.and(build.or(excluded.toArray(new Predicate[0])), every(build, levels,
			    level -> build.or(level.noEncounter, level.encounterIn(pairs.keys())))));
		}
		return ways;
	}

	private interface Rule {
		Predicate at(Level level);
	}

	private static Predicate every(CriteriaBuilder build, List<Level> levels, Rule rule) {
		List<Predicate> all = new ArrayList<>();
		for (Level level : levels) {
			all.add(level.inside == null ? rule.at(level) : build.or(level.inside.outermost, rule.at(level)));
		}
		return build.and(all.toArray(new Predicate[0]));
	}

	/** One observation: the one that is read, or a group around it. */
	private final class Level {
		private final CriteriaBuilder build;
		private final From<?, ?> observation;
		private final Level inside;
		private final Predicate outermost;
		private final Predicate noEncounter;
		private final Predicate noOrder;
		private From<?, ?> encounter;
		private From<?, ?> order;

		Level(CriteriaBuilder build, From<?, ?> observation, Level inside) {
			this.build = build;
			this.observation = observation;
			this.inside = inside;
			outermost = build.isNull(observation.get("obsGroup"));
			noEncounter = build.isNull(observation.get("encounter"));
			noOrder = build.isNull(observation.get("order"));
		}

		From<?, ?> encounter() {
			if (encounter == null) { encounter = observation.join("encounter", JoinType.LEFT); }
			return encounter;
		}

		private From<?, ?> order() {
			if (order == null) { order = observation.join("order", JoinType.LEFT); }
			return order;
		}

		Predicate encounterIn(Collection<Object> keys) { return pairs.in(build, encounter(), keys); }

		private Predicate orderIn(Object key) { return orderType(order()).in(orNone(orderTypes().get(key))); }

		private Predicate noModuleByOrder() { return build.or(noOrder, orderIn(UNRELATED)); }

		/** Neither an encounter nor an order. It then belongs to the group around it. */
		Predicate followsItsGroup() { return build.and(noEncounter, noOrder, build.not(outermost)); }

		Predicate belongsTo(Object module) {
			Predicate byEncounter = build.and(encounterIn(Collections.singleton(module)), noModuleByOrder());
			if (!BY_ORDER.contains(module)) { return byEncounter; }
			// The order says more than the encounter it was resulted in.
			Set<Object> any = new HashSet<>(pairs.keys());
			any.remove(EXCLUDED);
			for (ModuleAccess other : BY_ORDER) { if (other != module) { any.remove(other); } }
			return build.or(byEncounter, build.and(orderIn(module), build.or(noEncounter, encounterIn(any))));
		}

		/** Only for the outermost: a member that names an encounter without a module cannot be decided. */
		Predicate belongsToNone() {
			return build.and(outermost, build.or(noEncounter, encounterIn(Collections.<Object> singleton(UNRELATED))), noModuleByOrder());
		}
	}

	// --- stored types and forms -------------------------------------------------------------------

	/** Which encounter types and forms belong to which module. The same as long as the stored types and forms are. */
	private static final class Pairs {
		private final List<List<Object>> source;
		/** For each module: the forms with which an encounter of a type belongs to it. */
		private final Map<Object, Map<Integer, Set<Integer>>> forms = new HashMap<>();
		private final int kinds;

		private Pairs(List<List<Object>> source, List<Object[]> types, List<Object[]> stored) {
			this.source = source;
			kinds = stored.size() + 1;
			for (Object[] type : types) {
				put(type, null, NO_FORM);
				for (Object[] form : stored) { put(type, form[1].toString(), id(form)); }
			}
		}

		private void put(Object[] type, String form, Integer formId) {
			Object key = key(CLASSIFIER.assessEncounterIdentity(form, type[1].toString(), type[1].toString()));
			if (key == null) { return; }
			forms.computeIfAbsent(key, any -> new LinkedHashMap<>()).computeIfAbsent(id(type), any -> new TreeSet<>()).add(formId);
		}

		static Pairs of(List<Object[]> types, List<Object[]> forms) {
			List<List<Object>> source = new ArrayList<>();
			for (Object[] type : types) { source.add(Arrays.asList(type)); }
			source.add(null);
			for (Object[] form : forms) { source.add(Arrays.asList(form)); }
			Pairs before = lastPairs;
			if (before == null || !before.source.equals(source)) { lastPairs = before = new Pairs(source, types, forms); }
			return before;
		}

		boolean has(Object key) { return forms.containsKey(key); }

		Set<Object> keys() { return forms.keySet(); }

		/** Types that are read with the same forms are named together. */
		Predicate in(CriteriaBuilder build, From<?, ?> encounter, Collection<Object> keys) {
			Map<Integer, Set<Integer>> readable = new LinkedHashMap<>();
			for (Object key : keys) {
				for (Map.Entry<Integer, Set<Integer>> entry : forms.getOrDefault(key, Collections.<Integer, Set<Integer>> emptyMap()).entrySet()) {
					readable.computeIfAbsent(entry.getKey(), any -> new TreeSet<>()).addAll(entry.getValue());
				}
			}
			Map<Set<Integer>, Set<Integer>> together = new LinkedHashMap<>();
			for (Map.Entry<Integer, Set<Integer>> entry : readable.entrySet()) {
				together.computeIfAbsent(entry.getValue(), any -> new TreeSet<>()).add(entry.getKey());
			}
			List<Predicate> any = new ArrayList<>();
			for (Map.Entry<Set<Integer>, Set<Integer>> entry : together.entrySet()) {
				Predicate types = type(encounter).in(entry.getValue());
				if (entry.getKey().size() == kinds) {
					any.add(types);
					continue;
				}
				Set<Integer> named = new TreeSet<>(entry.getKey());
				List<Predicate> with = new ArrayList<>();
				if (named.remove(NO_FORM)) { with.add(build.isNull(encounter.get("form"))); }
				if (!named.isEmpty()) { with.add(encounter.get("form").get("formId").in(named)); }
				any.add(build.and(types, build.or(with.toArray(new Predicate[0]))));
			}
			// An empty "or" is false.
			return build.or(any.toArray(new Predicate[0]));
		}
	}

	/** Null for one that cannot be decided. */
	private static Object key(Ownership ownership) {
		if (ownership.ambiguous) { return null; }
		return ownership.excluded ? EXCLUDED : ownership.module == null ? UNRELATED : ownership.module;
	}

	/** The order types of these modules, and those of no module for a caller who reads orders. */
	private Collection<Integer> orders(Collection<Object> keys) {
		Set<Integer> found = new TreeSet<>();
		boolean others = ModulePrivileges.own(PrivilegeConstants.GET_ORDERS);
		for (Map.Entry<Object, Set<Integer>> entry : orderTypes().entrySet()) {
			if (keys.contains(entry.getKey()) || (others && UNRELATED.equals(entry.getKey()))) { found.addAll(entry.getValue()); }
		}
		return orNone(found);
	}

	private static Integer id(Object[] row) { return ((Number) row[0]).intValue(); }

	private static Expression<Integer> type(From<?, ?> encounter) { return encounter.get("encounterType").get("encounterTypeId"); }

	private static Expression<Integer> orderType(From<?, ?> order) { return order.get("orderType").get("orderTypeId"); }

	/** SQL has no empty list. No record has this id. */
	private static Collection<Integer> orNone(Collection<Integer> ids) { return ids == null || ids.isEmpty() ? Collections.singleton(-1) : ids; }
}
