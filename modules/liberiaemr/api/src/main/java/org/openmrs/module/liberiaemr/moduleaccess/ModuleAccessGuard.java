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
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.Diagnosis;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.MedicationDispense;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.OrderGroup;
import org.openmrs.OrderType;
import org.openmrs.TestOrder;
import org.openmrs.api.APIException;
import org.openmrs.api.EncounterService;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessPolicy.Verdict;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.beans.BeanWrapperImpl;

/**
 * Encounter, observation, order, and diagnosis checks for matrix-role users. Other users keep OpenMRS
 * behavior, except that every diagnosis read requires Get Diagnoses. For every user, encounter, observation, and
 * diagnosis reads also apply the encounter type's view privilege: see {@link EncounterViewPrivilege}. A proxied privilege lasts for this call only, and only after the module decision
 * allows the operation.
 *
 * <p>Proxied privileges, each required because the matrix allow would otherwise die on a generic
 * OpenMRS check:
 * <ul>
 * <li>{@code Get Encounters} — a matrix role may read an encounter module and was not given Get Encounters
 * (Physician Assistant reading Labor and Delivery). The result is then limited to modules that role may read.</li>
 * <li>{@code Get Observations} — the same collision for observation reads.</li>
 * <li>{@code Get Orders} — the same collision for Laboratory or Pharmacy reads.</li>
 * <li>{@code Add Encounters} or {@code Edit Encounters} — a matrix write of a protected encounter
 * whose role was not given that generic privilege.</li>
 * <li>{@code Add Observations} or {@code Edit Observations} — the same collision for a protected observation.</li>
 * <li>{@code Edit Observations} — also for a corrected answer inside an encounter that is saved by a user who opens
 * forms. See {@link #corrects}.</li>
 * <li>{@code Add Orders} or {@code Edit Orders} — the same collision for a Laboratory or Pharmacy order
 * (Lab Technician creates a test order with Edit Orders but not Add Orders; Nurse writes Pharmacy).
 * An order group proxies Add Orders, which order numbering requires, once every order in it is allowed.</li>
 * <li>{@code Get Diagnoses} — the same collision for diagnosis reads (Physician Assistant reading General
 * Consultation). The result is limited to diagnoses of encounters that role may read.</li>
 * <li>{@code Edit Diagnoses} — {@code EncounterService.saveEncounter} saves each diagnosis through
 * {@code DiagnosisService.save}, which OpenMRS authorizes separately. Proxied only for an encounter save
 * that is already allowed, never for a direct diagnosis write.</li>
 * <li>{@code Get Order Types} — {@code OrderService.saveOrder} calls {@code getOrderTypeByUuid}, which
 * OpenMRS authorizes separately. Proxied only after the order write is already allowed, so a matrix
 * role can save the order it was granted. It is not a persistent grant and does not authorize a
 * direct order-type lookup.</li>
 * <li>{@code Edit Medication Dispense} or {@code Delete Medication Dispense} — Pharmacy write on the
 * FHIR dispense call. See {@link #authorizeDispense}.</li>
 * <li>{@code Add Encounters} or {@code Edit Encounters}, and {@code Delete Encounters} — a FHIR encounter
 * write whose role was not given that privilege. FHIR accepts either add or edit. Delete is proxied only
 * for a protected module that was already allowed. See {@link #authorizeFhir}.</li>
 * <li>{@code Add Observations} or {@code Edit Observations}, and {@code Delete Observations} — the same
 * collision for a FHIR observation create or void. FHIR observation update calls {@code ObsService.saveObs}
 * and uses the observation bullets above.</li>
 * <li>{@code Add Orders} or {@code Edit Orders}, and {@code Delete Orders} — the same collision for a FHIR
 * MedicationRequest or ServiceRequest. Those DAOs do not call {@code getOrderTypeByUuid}, so Get Order Types
 * is not proxied on this path.</li>
 * </ul>
 * For a REST encounter or visit, a role that opens forms also receives the privileges that REST checks again
 * for each nested encounter, observation, diagnosis, order, and recorder. See {@link #holdAnswers}.
 * Get Locations, Get Concepts, and Get Order Frequencies are not proxied.
 */
public final class ModuleAccessGuard implements MethodInterceptor {
	private final ModuleRecordClassifier classifier = new ModuleRecordClassifier();
	private final ThreadLocal<Boolean> inside = new ThreadLocal<>();
	/** The same for a user outside the matrix, whose calls are otherwise not guarded. */
	private final ThreadLocal<Boolean> insideOther = new ThreadLocal<>();
	/** Read proxies kept until the REST filter finishes rendering the response. */
	private static final ThreadLocal<List<String>> heldReads = new ThreadLocal<>();
	/** Set for a response in which the filter decides every nested encounter, observation, and order. */
	private static final ThreadLocal<Boolean> answersDecided = new ThreadLocal<>();
	/** Set for a response that may show orders to a role with Read Module Orders. See {@link #allowOrders}. */
	private static final ThreadLocal<ShownOrders> shownOrders = new ThreadLocal<>();
	private static final ThreadLocal<TextSearch> lastTextSearch = new ThreadLocal<>();
	private static final ThreadLocal<Boolean> tooMany = new ThreadLocal<>();
	/** One patient has far fewer. A text search over everybody is refused before it is loaded. Not final for the tests. */
	static int mostMatches = 10000;

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		if (inside.get() != null) { return invocation.proceed(); }
		if (!ModulePrivileges.matrixRole()) {
			// Same privilege as the other diagnosis reads.
			if (isSummaryDiagnosisRead(invocation.getMethod().getName())) {
				Context.requirePrivilege(PrivilegeConstants.GET_DIAGNOSES);
			}
			return proceedOutsideMatrix(invocation);
		}
		inside.set(Boolean.TRUE);
		List<String> proxied = new ArrayList<>();
		try {
			String name = invocation.getMethod().getName();
			EncounterContents.require(name, invocation.getArguments());
			if (name.startsWith("getCareSetting")) { return readCareSetting(invocation, proxied); }
			if (name.startsWith("getOrderFrequency")) { return readOrderFrequency(invocation, proxied); }
			if (isEncounterRead(name)) { return readEncounters(invocation, proxied); }
			if (isObservationRead(name)) { return readObservations(invocation, proxied); }
			if (isOrderRead(name)) { return readOrders(invocation, proxied); }
			if (isDiagnosisRead(name)) { return readDiagnoses(invocation, proxied); }
			if (isEncounterWrite(name)) { authorizeEncounterWrite(name, invocation.getArguments(), proxied); }
			else if (isObservationWrite(name)) { authorizeObservationWrite(name, invocation.getArguments(), proxied); }
			else if (isOrderWrite(name)) { authorizeOrderWrite(name, invocation.getArguments(), proxied); }
			else if (isDiagnosisWrite(name, invocation.getArguments())) { authorizeDiagnosisWrite(name, invocation.getArguments()); }
			else if ("saveOrderGroup".equals(name)) { authorizeOrderGroupWrite(invocation.getArguments(), proxied); }
			return invocation.proceed();
		}
		finally {
			release(proxied);
			inside.remove();
		}
	}

	/** Reads that core makes while it serves another call are left whole, as they are for a matrix role. */
	private Object proceedOutsideMatrix(MethodInvocation invocation) throws Throwable {
		if (insideOther.get() != null) { return invocation.proceed(); }
		insideOther.set(Boolean.TRUE);
		List<String> proxied = new ArrayList<>();
		try {
			EncounterContents.require(invocation.getMethod().getName(), invocation.getArguments());
			if (corrects(invocation.getMethod().getName(), argument(invocation.getArguments(), Encounter.class))) {
				proxy(proxied, PrivilegeConstants.EDIT_OBS);
			}
			if (isTextSearch(invocation) && EncounterViewPrivilege.refusesAny()) {
				return page(invocation, textSearch(invocation, ModuleAccessGuard::viewable));
			}
			Object result = invocation.proceed();
			String name = invocation.getMethod().getName();
			return isEncounterRead(name) || isObservationRead(name) || isDiagnosisRead(name) ? viewable(result) : result;
		}
		finally {
			release(proxied);
			insideOther.remove();
		}
	}

	/** Applies the encounter type's view privilege. The result is returned as it is when nothing is left out. */
	private static Object viewable(Object result) {
		if (result instanceof Encounter || result instanceof Obs || result instanceof Diagnosis) {
			return EncounterViewPrivilege.refused(Collections.singletonList(result)).isEmpty() ? result : omit();
		}
		if (!(result instanceof Collection)) { return result; }
		Set<Object> refused = EncounterViewPrivilege.refused((Collection<?>) result);
		if (refused.isEmpty()) { return result; }
		Collection<Object> kept = result instanceof Set ? new LinkedHashSet<>() : new ArrayList<>();
		for (Object item : (Collection<?>) result) {
			if (!refused.contains(item)) { kept.add(item); }
		}
		return kept;
	}

	/**
	 * FHIR create or update of an already translated encounter, observation, or order.
	 * Requires write on the persisted module and on the module that would remain.
	 */
	public void authorizeFhir(Object record, List<String> proxied) {
		if (!ModulePrivileges.matrixRole()) { return; }
		if (record instanceof Encounter) { fhirEncounter((Encounter) record, proxied); }
		else if (record instanceof Obs) { fhirObservation((Obs) record, proxied); }
		else if (record instanceof Order) { fhirOrder((Order) record, proxied); }
		else { deny(); }
	}

	/** FHIR void. Ownership comes from the flushed row, not from a request body. A missing row is left for the DAO. */
	public void authorizeFhirDelete(Class<?> type, String uuid, List<String> proxied) {
		if (!ModulePrivileges.matrixRole()) { return; }
		Ownership before = PersistedOwnership.byUuid(classifier, type, uuid);
		if (before == null) { return; }
		require(ModuleAccessPolicy.destroy(before, ModulePrivileges.current()));
		if (before.module == null) { return; }
		String privilege = deletePrivilege(type);
		proxyUnlessAny(proxied, privilege, privilege);
	}

	/**
	 * Pharmacy write plus a linked drug order. Call-scoped medication-dispense privilege when the
	 * role was not given it. A missing link is denied. What is saved must be what was prescribed: see
	 * {@link DispenseRule}.
	 */
	public static void authorizeDispense(MedicationDispense dispense, boolean delete, List<String> proxied) {
		if (!ModulePrivileges.matrixRole()) { return; }
		if (dispense == null) { return; }
		Ownership ownership = new ModuleRecordClassifier().assessDispense(dispense.getDrugOrder());
		if (ModuleAccessPolicy.destroy(ownership, ModulePrivileges.current()) != Verdict.ALLOW) { deny(); }
		if (!delete) { DispenseRule.require(dispense); }
		String privilege = delete ? PrivilegeConstants.DELETE_MEDICATION_DISPENSE : PrivilegeConstants.EDIT_MEDICATION_DISPENSE;
		if (!ModulePrivileges.own(privilege)) { proxy(proxied, privilege); }
	}

	/** The response filter calls this so a read proxy survives until JSON rendering finishes. */
	public static void holdReads() {
		if (heldReads.get() == null) { heldReads.set(new ArrayList<String>()); }
	}

	/** The same for an encounter or a visit, whose nested records the filter decides one by one. */
	public static void holdReadsWithAnswers() {
		holdReads();
		answersDecided.set(Boolean.TRUE);
	}

	/** True inside a response whose read proxies last until it is written. */
	static boolean holding() { return heldReads.get() != null; }

	/**
	 * REST leaves out a nested record, without an error, when the caller lacks the privilege of its resource.
	 * A role that opens forms then sees a visit without encounters and an encounter without answers. It
	 * receives those privileges until the response is rendered, and the response filter keeps only the records
	 * that role may read. Nothing is added outside such a response, or for any other role.
	 */
	static void holdAnswers() {
		if (heldReads.get() == null || answersDecided.get() == null || !ModulePrivileges.opensForms()) { return; }
		List<String> unused = new ArrayList<>();
		proxyRead(unused, PrivilegeConstants.GET_ENCOUNTERS);
		proxyRead(unused, PrivilegeConstants.GET_OBS);
		proxyRead(unused, PrivilegeConstants.GET_DIAGNOSES);
		// Who recorded the encounter. The form engine asks for it, and stops when it opens a saved form without it.
		proxyRead(unused, PrivilegeConstants.GET_PROVIDERS);
		Set<String> privileges = ModulePrivileges.current();
		if (ModuleAccess.LABORATORY.allows(privileges, Access.READ) || ModuleAccess.PHARMACY.allows(privileges, Access.READ)) {
			proxyRead(unused, PrivilegeConstants.GET_ORDERS);
		}
	}

	/**
	 * The response filter calls this for an order, for the orders of one patient, and for observations, which name
	 * their order. REST leaves out an order, without an error, when the caller lacks Get Orders while it renders.
	 *
	 * @param withEncounters whether an order is shown with the encounter it was placed in, which the filter cuts down
	 */
	public static void allowOrders(boolean withEncounters) { shownOrders.set(new ShownOrders(withEncounters)); }

	/** Whether this response was rendered with orders for a role with Read Module Orders, so the filter decides them. */
	public static boolean showsOrders() { return shownOrders.get() != null && !shownOrders.get().held.isEmpty(); }

	/** Who ordered, for a role that opens forms and reads orders, until the orders of this response are rendered. */
	private static void showOrderers(Set<String> privileges) {
		ShownOrders shown = shownOrders.get();
		if (shown == null || !shown.withEncounters || !shown.orderers.isEmpty() || ModulePrivileges.own(PrivilegeConstants.GET_PROVIDERS)
		        || !ModulePrivileges.opensForms()
		        || !(ModuleAccess.LABORATORY.allows(privileges, Access.READ) || ModuleAccess.PHARMACY.allows(privileges, Access.READ))) {
			return;
		}
		proxy(shown.orderers, PrivilegeConstants.GET_PROVIDERS);
	}

	/** Only for a role that holds Read Module Orders. What it reads is still limited to its modules. */
	private static void showOrders(Set<String> privileges) {
		ShownOrders shown = shownOrders.get();
		if (shown == null || !shown.held.isEmpty() || !ModulePrivileges.own(ModulePrivileges.READ_MODULE_ORDERS)
		        || ModulePrivileges.own(PrivilegeConstants.GET_ORDERS)
		        || !(ModuleAccess.LABORATORY.allows(privileges, Access.READ) || ModuleAccess.PHARMACY.allows(privileges, Access.READ))) {
			return;
		}
		proxy(shown.held, PrivilegeConstants.GET_ORDERS);
		if (shown.withEncounters) { proxy(shown.held, PrivilegeConstants.GET_ENCOUNTERS); }
	}

	private static final class ShownOrders {
		private final boolean withEncounters;
		private final List<String> held = new ArrayList<>();
		/** Apart from the others, which also tell that the filter decides these orders. */
		private final List<String> orderers = new ArrayList<>();

		ShownOrders(boolean withEncounters) { this.withEncounters = withEncounters; }
	}

	public static void releaseHeld() {
		answersDecided.remove();
		ShownOrders shown = shownOrders.get();
		shownOrders.remove();
		if (shown != null) {
			release(shown.held);
			release(shown.orderers);
		}
		FhirReadableRecords.forget();
		lastTextSearch.remove();
		tooMany.remove();
		List<String> held = heldReads.get();
		heldReads.remove();
		if (held != null) { release(held); }
	}

	private Object readCareSetting(MethodInvocation invocation, List<String> proxied) throws Throwable {
		Set<String> privileges = ModulePrivileges.current();
		boolean orderWriter = ModuleAccess.LABORATORY.allows(privileges, Access.WRITE)
		        || ModuleAccess.PHARMACY.allows(privileges, Access.WRITE);
		if (orderWriter) { proxyRead(proxied, PrivilegeConstants.GET_CARE_SETTINGS); }
		return invocation.proceed();
	}

	private Object readOrderFrequency(MethodInvocation invocation, List<String> proxied) throws Throwable {
		if (ModuleAccess.PHARMACY.allows(ModulePrivileges.current(), Access.WRITE)) {
			proxyWrite(proxied, "Get Order Frequencies");
		}
		return invocation.proceed();
	}

	private Object readEncounters(MethodInvocation invocation, List<String> proxied) throws Throwable {
		Set<String> privileges = ModulePrivileges.current();
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS);
		// Inside an already-authorized saveVisit or endVisit, VisitValidator reads that visit's
		// encounters to check that they fall within the visit's dates. The check needs every
		// encounter, so the result is not filtered. Get Encounters is proxied for this one call
		// only: it is released when this invocation returns, never held for REST rendering, and
		// the list goes to the validator, not to the caller. Every other encounter read takes the
		// normal path below.
		if (!had && "getEncountersByVisit".equals(invocation.getMethod().getName()) && VisitSaveEncounterScope.openNow()) {
			proxy(proxied, PrivilegeConstants.GET_ENCOUNTERS);
			return invocation.proceed();
		}
		if (!had && ModulePrivileges.anyClinicalRead(privileges)) { proxyRead(proxied, PrivilegeConstants.GET_ENCOUNTERS); }
		// REST checks Get Diagnoses again for the diagnoses nested in a rendered encounter. The encounter
		// itself is still decided below and by the response filter.
		if (heldReads.get() != null && ModulePrivileges.anyClinicalRead(privileges)) {
			proxyRead(proxied, PrivilegeConstants.GET_DIAGNOSES);
		}
		holdAnswers();
		if (isTextSearch(invocation)) {
			return page(invocation, textSearch(invocation, found -> viewable(filter(found, privileges, had))));
		}
		return viewable(filter(invocation.proceed(), privileges, had));
	}

	/** {@code getEncounters(query, start, length, voided)} and its count, which REST uses for {@code /encounter?q=}. */
	private static boolean isTextSearch(MethodInvocation invocation) {
		Object[] args = invocation.getArguments();
		return "getCountOfEncounters".equals(invocation.getMethod().getName()) || ("getEncounters".equals(invocation.getMethod().getName())
		        && args.length == 4 && invocation.getMethod().getParameterTypes()[0] == String.class);
	}

	/**
	 * The encounters of a text search that the caller may read, decided before they are counted and cut into pages.
	 * REST asks for a page and then for the count, so they are kept until the response is written.
	 */
	private static List<?> textSearch(MethodInvocation invocation, UnaryOperator<Object> decide) {
		Object[] args = invocation.getArguments();
		String query = (String) args[0];
		boolean voided = (Boolean) args[args.length - 1];
		TextSearch before = lastTextSearch.get();
		if (before != null && before.voided == voided && Objects.equals(before.query, query)) { return before.kept; }
		EncounterService service = (EncounterService) ((ProxyMethodInvocation) invocation).getProxy();
		Integer count = service.getCountOfEncounters(query, voided);
		if (count != null && count > mostMatches) {
			if (holding()) { tooMany.set(Boolean.TRUE); }
			throw new APIException("The search finds too many encounters. Name a patient.");
		}
		List<?> kept = count == null || count == 0 ? Collections.emptyList()
		        : (List<?>) decide.apply(service.getEncounters(query, null, null, voided));
		if (holding()) { lastTextSearch.set(new TextSearch(query, voided, kept)); }
		return kept;
	}

	/** Whether a text search of this response was refused for its size. REST would answer that as a server error. */
	public static boolean foundTooMany() { return tooMany.get() != null; }

	private static final class TextSearch {
		private final String query;
		private final boolean voided;
		private final List<?> kept;

		TextSearch(String query, boolean voided, List<?> kept) {
			this.query = query;
			this.voided = voided;
			this.kept = kept;
		}
	}

	private static Object page(MethodInvocation invocation, List<?> kept) {
		Object[] args = invocation.getArguments();
		if (args.length != 4) { return kept.size(); }
		int start = args[1] == null ? 0 : Math.min(Math.max((Integer) args[1], 0), kept.size());
		int length = args[2] == null || (Integer) args[2] <= 0 ? kept.size() : (Integer) args[2];
		return new ArrayList<>(kept.subList(start, (int) Math.min((long) start + length, kept.size())));
	}

	private Object readObservations(MethodInvocation invocation, List<String> proxied) throws Throwable {
		Set<String> privileges = ModulePrivileges.current();
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_OBS);
		if (!had && ModulePrivileges.anyClinicalRead(privileges)) { proxyRead(proxied, PrivilegeConstants.GET_OBS); }
		showOrders(privileges);
		return viewable(filter(invocation.proceed(), privileges, had));
	}

	private Object readOrders(MethodInvocation invocation, List<String> proxied) throws Throwable {
		Set<String> privileges = ModulePrivileges.current();
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_ORDERS);
		if (!had && (ModuleAccess.LABORATORY.allows(privileges, Access.READ) || ModuleAccess.PHARMACY.allows(privileges, Access.READ))) {
			proxyRead(proxied, PrivilegeConstants.GET_ORDERS);
		}
		showOrders(privileges);
		showOrderers(privileges);
		return filter(invocation.proceed(), privileges, had);
	}

	private Object readDiagnoses(MethodInvocation invocation, List<String> proxied) throws Throwable {
		Set<String> privileges = ModulePrivileges.current();
		boolean had = ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES);
		if (!had && ModulePrivileges.anyClinicalRead(privileges)) { proxyRead(proxied, PrivilegeConstants.GET_DIAGNOSES); }
		return viewable(filter(invocation.proceed(), privileges, had));
	}

	private Object filter(Object result, Set<String> privileges, boolean hadGenericRead) {
		if (result instanceof Diagnosis) { return keepDiagnosis((Diagnosis) result, privileges, hadGenericRead) ? result : omit(); }
		if (result instanceof Encounter) { return keepEncounter((Encounter) result, privileges, hadGenericRead) ? result : omit(); }
		if (result instanceof Obs) { return keepObservation((Obs) result, privileges, hadGenericRead) ? result : omit(); }
		if (result instanceof Order) { return keepOrder((Order) result, privileges, hadGenericRead) ? result : omit(); }
		if (result instanceof OrderGroup) { return keepOrderGroup((OrderGroup) result, privileges, hadGenericRead) ? result : omit(); }
		if (result instanceof Collection) {
			Collection<?> source = (Collection<?>) result;
			List<Object> kept = new ArrayList<>();
			for (Object item : source) {
				if (item instanceof Encounter && keepEncounter((Encounter) item, privileges, hadGenericRead)) { kept.add(item); }
				else if (item instanceof Obs && keepObservation((Obs) item, privileges, hadGenericRead)) { kept.add(item); }
				else if (item instanceof Order && keepOrder((Order) item, privileges, hadGenericRead)) { kept.add(item); }
				else if (item instanceof OrderGroup && keepOrderGroup((OrderGroup) item, privileges, hadGenericRead)) { kept.add(item); }
				else if (item instanceof Diagnosis && keepDiagnosis((Diagnosis) item, privileges, hadGenericRead)) { kept.add(item); }
				else if (!(item instanceof Encounter) && !(item instanceof Obs) && !(item instanceof Order)
				        && !(item instanceof OrderGroup) && !(item instanceof Diagnosis)) { kept.add(item); }
			}
			if (source instanceof Set) { return new HashSet<>(kept); }
			return kept;
		}
		return result;
	}

	/** Shared with the response filter so visit and FHIR reads use this decision. */
	public boolean keepEncounter(Encounter encounter, Set<String> privileges, boolean hadGenericRead) {
		Ownership ownership = classifier.assessStoredEncounter(encounter);
		if (!hadGenericRead && (ownership.isUnrelated() || ownership.excluded)) { return false; }
		return ModuleAccessPolicy.read(ownership, privileges) == Verdict.ALLOW;
	}

	/**
	 * Get Observations without Get Encounters adds Triage and Vitals to the modules. An observation that belongs
	 * to neither is left out, because the role cannot read the encounter it was recorded in.
	 */
	public boolean keepObservation(Obs obs, Set<String> privileges, boolean hadGenericRead) {
		Ownership ownership = classifier.assessObservation(obs);
		if (!hadGenericRead && (ownership.isUnrelated() || ownership.excluded)) { return false; }
		if (ownership.isUnrelated() && !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS)) { return false; }
		return ModuleAccessPolicy.read(ownership, privileges) == Verdict.ALLOW;
	}

	/** A matrix role without Get Encounters of its own reads no FHIR DiagnosticReport. */
	static boolean closesReports() {
		return ModulePrivileges.matrixRole() && !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS);
	}

	/**
	 * Whether a matrix role reads this FHIR DiagnosticReport. The results and orders that it names decide its module,
	 * and all of them must be readable: a laboratory result belongs to Laboratory wherever it was asked for. The module
	 * of the encounter decides a report that names neither, and one with a conclusion, which is free text about
	 * the encounter. The view privilege of the encounter type always applies. False when there is no such report.
	 */
	public boolean keepStoredReport(String uuid, Set<String> privileges) {
		if (closesReports()) { return false; }
		List<?> stored = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createQuery("from FhirDiagnosticReport where uuid = :uuid").setParameter("uuid", uuid)
		        .setFlushMode(FlushMode.MANUAL).list();
		if (stored.isEmpty()) { return false; }
		BeanWrapperImpl report = new BeanWrapperImpl(stored.get(0));
		List<Object> records = new ArrayList<>((Collection<?>) report.getPropertyValue("results"));
		Collection<?> orders = (Collection<?>) report.getPropertyValue("orders");
		String conclusion = (String) report.getPropertyValue("conclusion");
		boolean decidedByRecords = (!records.isEmpty() || !orders.isEmpty()) && (conclusion == null || conclusion.isEmpty());
		for (Object result : records) {
			if (!keepObservation((Obs) result, privileges, ModulePrivileges.own(PrivilegeConstants.GET_OBS))) { return false; }
		}
		for (Object order : orders) {
			if (!keepOrder((Order) order, privileges, ModulePrivileges.own(PrivilegeConstants.GET_ORDERS))) { return false; }
		}
		Encounter encounter = (Encounter) report.getPropertyValue("encounter");
		if (encounter != null) {
			if (!decidedByRecords && !keepEncounter(encounter, privileges, true)) { return false; }
			records.add(encounter);
		}
		return EncounterViewPrivilege.refused(records).isEmpty();
	}

	/** A diagnosis is read with the encounter it was recorded in. One with no encounter cannot be decided. */
	public boolean keepDiagnosis(Diagnosis diagnosis, Set<String> privileges, boolean hadGenericRead) {
		return diagnosis.getEncounter() != null && keepEncounter(diagnosis.getEncounter(), privileges, hadGenericRead);
	}

	/**
	 * The same decision from the stored row, for the response filter. Null when no encounter diagnosis
	 * has this uuid: FHIR Condition also carries problem-list entries, which are not module records.
	 */
	public Boolean keepStoredDiagnosis(String uuid, Set<String> privileges, boolean hadGenericRead) {
		Ownership ownership = PersistedOwnership.byUuid(classifier, Diagnosis.class, uuid);
		if (ownership == null) { return null; }
		if (!hadGenericRead && (ownership.isUnrelated() || ownership.excluded)) { return Boolean.FALSE; }
		return ModuleAccessPolicy.read(ownership, privileges) == Verdict.ALLOW;
	}

	public boolean keepOrder(Order order, Set<String> privileges, boolean hadGenericRead) {
		Ownership ownership = classifier.assessOrder(order);
		if (!hadGenericRead && (ownership.isUnrelated() || ownership.excluded)) { return false; }
		return ModuleAccessPolicy.read(ownership, privileges) == Verdict.ALLOW;
	}

	/**
	 * A group is returned whole, so it is kept only when every order in it, and in its nested groups,
	 * could be read directly. The persistent group is not trimmed.
	 */
	private boolean keepOrderGroup(OrderGroup group, Set<String> privileges, boolean hadGenericRead) {
		for (OrderGroup member : groupTree(group)) {
			if (member.getOrders() == null) { continue; }
			for (Order order : member.getOrders()) {
				if (!keepOrder(order, privileges, hadGenericRead)) { return false; }
			}
		}
		return true;
	}

	public ModuleRecordClassifier classifier() { return classifier; }

	private void authorizeEncounterWrite(String name, Object[] args, List<String> proxied) {
		Encounter encounter = argument(args, Encounter.class);
		if (encounter == null) { return; }
		Set<String> privileges = ModulePrivileges.current();
		if (name.startsWith("purge")) { denyPurge(classifier.assessStoredEncounter(encounter)); return; }
		Ownership after = classifier.assessStoredEncounter(encounter);
		Ownership before = PersistedOwnership.encounter(classifier, encounter.getEncounterId());
		if (encounter.getEncounterId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		boolean hasObs = encounter.getAllObs(true) != null && !encounter.getAllObs(true).isEmpty();
		boolean hasOrders = encounter.getOrders() != null && !encounter.getOrders().isEmpty();
		boolean moduleOrders = hasOrders;
		if (encounter.getAllObs(true) != null) {
			for (Obs obs : encounter.getAllObs(true)) { authorizeNestedObservation(obs, privileges); }
		}
		if (encounter.getOrders() != null) {
			for (Order order : encounter.getOrders()) { moduleOrders &= authorizeNestedOrder(order, privileges); }
		}
		boolean hasDiagnoses = encounter.getDiagnoses() != null && !encounter.getDiagnoses().isEmpty();
		if (hasDiagnoses) {
			for (Diagnosis diagnosis : encounter.getDiagnoses()) { authorizeNestedDiagnosis(diagnosis, after, privileges); }
		}
		if (after.module != null) {
			proxyWrite(proxied, encounter.getEncounterId() == null ? PrivilegeConstants.ADD_ENCOUNTERS : PrivilegeConstants.EDIT_ENCOUNTERS);
			if (hasObs) {
				// A correction can also answer a question that was left blank.
				proxyWrite(proxied, PrivilegeConstants.ADD_OBS);
				if (encounter.getEncounterId() != null) { proxyWrite(proxied, PrivilegeConstants.EDIT_OBS); }
			}
			if (hasDiagnoses) {
				proxyWrite(proxied, PrivilegeConstants.EDIT_DIAGNOSES);
				if (!ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES)) { proxyRead(proxied, PrivilegeConstants.GET_DIAGNOSES); }
			}
		}
		// The order basket posts orders nested in an encounter of the unprotected Order type. Each
		// order was decided above on its own module, so that decision must also carry the save.
		else if (moduleOrders && !hasObs && encounter.getEncounterId() == null) {
			proxyWrite(proxied, PrivilegeConstants.ADD_ENCOUNTERS);
		}
		if (after.module == null && corrects(name, encounter)) { proxyWrite(proxied, PrivilegeConstants.EDIT_OBS); }
		if (moduleOrders || (hasOrders && after.module != null)) {
			proxyWrite(proxied, PrivilegeConstants.ADD_ORDERS);
			proxyWrite(proxied, PrivilegeConstants.EDIT_ORDERS);
			proxyWrite(proxied, PrivilegeConstants.GET_ORDER_TYPES);
			proxyWrite(proxied, PrivilegeConstants.GET_CARE_SETTINGS);
		}
		// Bed management reads the assignment on update. The visit-assignment handler lists this
		// patient's visits while creating an encounter. Neither privilege is kept after the save.
		if (!ModulePrivileges.own("Get Beds")) { proxy(proxied, "Get Beds"); }
		if (!ModulePrivileges.own("Get Admission Locations")) { proxy(proxied, "Get Admission Locations"); }
		if (!ModulePrivileges.own(PrivilegeConstants.GET_VISITS)) { proxy(proxied, PrivilegeConstants.GET_VISITS); }
		if (!ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS)) { proxyRead(proxied, PrivilegeConstants.GET_ENCOUNTERS); }
		// The form engine reads the saved encounter from the answer, its answers and orders included.
		holdAnswers();
	}

	/**
	 * A saved form is corrected by a user who opens forms and holds Edit Encounters and Add Observations. Core also asks
	 * for Edit Observations for each answer that changes. It is added for that save alone, and not for a result: that is
	 * an answer to an order, or in a laboratory encounter. An answer on its own still needs the privilege.
	 */
	private static boolean corrects(String name, Encounter encounter) {
		return "saveEncounter".equals(name) && encounter != null && encounter.getEncounterId() != null
		        && !ModulePrivileges.own(PrivilegeConstants.EDIT_OBS) && ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTER_ROLES)
		        && ModulePrivileges.own(PrivilegeConstants.EDIT_ENCOUNTERS) && ModulePrivileges.own(PrivilegeConstants.ADD_OBS)
		        && !EncounterContents.hasResult(encounter);
	}

	private void authorizeObservationWrite(String name, Object[] args, List<String> proxied) {
		Obs obs = argument(args, Obs.class);
		if (obs == null) { return; }
		Set<String> privileges = ModulePrivileges.current();
		Ownership after = classifier.assessObservation(obs);
		if (name.startsWith("purge")) {
			denyPurge(obs.getObsId() == null ? after : PersistedOwnership.observation(classifier, obs.getObsId()));
			return;
		}
		Ownership before = obs.getObsId() == null ? null : PersistedOwnership.observation(classifier, obs.getObsId());
		if (obs.getObsId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (obs.getOrder() != null) { authorizeNestedOrder(obs.getOrder(), privileges); }
		if (after.module != null) {
			proxyWrite(proxied, obs.getObsId() == null ? PrivilegeConstants.ADD_OBS : PrivilegeConstants.EDIT_OBS);
		}
	}

	private void authorizeOrderWrite(String name, Object[] args, List<String> proxied) {
		Order order = argument(args, Order.class);
		if (order == null) { return; }
		Set<String> privileges = ModulePrivileges.current();
		Ownership after = classifier.assessOrder(order);
		if (name.startsWith("purge")) {
			denyPurge(order.getOrderId() == null ? after : PersistedOwnership.order(classifier, order.getOrderId()));
			return;
		}
		Ownership before = order.getOrderId() == null ? null : PersistedOwnership.order(classifier, order.getOrderId());
		if ("discontinueOrder".equals(name) || "updateOrderFulfillerStatus".equals(name)) {
			require(before == null ? ModuleAccessPolicy.create(after, privileges) : ModuleAccessPolicy.update(before, after, privileges));
		}
		else if (order.getOrderId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (after.module != null || (before != null && before.module != null)) {
			boolean create = order.getOrderId() == null && !"discontinueOrder".equals(name) && !"updateOrderFulfillerStatus".equals(name);
			proxyWrite(proxied, create ? PrivilegeConstants.ADD_ORDERS : PrivilegeConstants.EDIT_ORDERS);
			proxyWrite(proxied, PrivilegeConstants.GET_ORDER_TYPES);
			proxyWrite(proxied, PrivilegeConstants.GET_CARE_SETTINGS);
		}
	}

	/**
	 * A direct diagnosis write needs write on the stored encounter and on the resulting one. It proxies
	 * nothing: the caller must also hold the diagnosis privilege OpenMRS requires.
	 */
	private void authorizeDiagnosisWrite(String name, Object[] args) {
		Diagnosis diagnosis = argument(args, Diagnosis.class);
		if (diagnosis == null) { return; }
		Ownership after = classifier.assessStoredEncounter(diagnosis.getEncounter());
		if (name.startsWith("purge")) {
			denyPurge(diagnosis.getDiagnosisId() == null ? after : PersistedOwnership.diagnosis(classifier, diagnosis.getDiagnosisId()));
			return;
		}
		authorizeNestedDiagnosis(diagnosis, after, ModulePrivileges.current());
	}

	/** Core moves every diagnosis in the set onto the saved encounter, so one taken from another module is decided on both. */
	private void authorizeNestedDiagnosis(Diagnosis diagnosis, Ownership after, Set<String> privileges) {
		Ownership before = diagnosis.getDiagnosisId() == null ? null
		        : PersistedOwnership.diagnosis(classifier, diagnosis.getDiagnosisId());
		if (before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
	}

	/**
	 * saveOrderGroup saves each new order, and each nested group, through the service proxy, where
	 * this advice is already inside. Every order in the group tree is decided here, before the group
	 * row or any order is written; one denied order denies the whole call.
	 */
	private void authorizeOrderGroupWrite(Object[] args, List<String> proxied) {
		OrderGroup group = argument(args, OrderGroup.class);
		if (group == null) { return; }
		Set<String> privileges = ModulePrivileges.current();
		boolean protectedOrder = false;
		for (OrderGroup member : groupTree(group)) {
			if (member.getOrders() == null) { continue; }
			for (Order order : member.getOrders()) { protectedOrder |= authorizeNestedOrder(order, privileges); }
		}
		if (protectedOrder) {
			proxyWrite(proxied, PrivilegeConstants.ADD_ORDERS);
			proxyWrite(proxied, PrivilegeConstants.GET_ORDER_TYPES);
		}
	}

	/** The group and its nested groups. A cycle, or an implausibly deep tree, fails closed. */
	private static List<OrderGroup> groupTree(OrderGroup root) {
		Set<OrderGroup> seen = Collections.newSetFromMap(new IdentityHashMap<OrderGroup, Boolean>());
		List<OrderGroup> tree = new ArrayList<>();
		List<OrderGroup> pending = new ArrayList<>();
		pending.add(root);
		while (!pending.isEmpty()) {
			OrderGroup group = pending.remove(pending.size() - 1);
			if (group == null) { continue; }
			if (!seen.add(group) || seen.size() > 100) { deny(); }
			tree.add(group);
			if (group.getNestedOrderGroups() != null) { pending.addAll(group.getNestedOrderGroups()); }
		}
		return tree;
	}

	private void authorizeNestedObservation(Obs obs, Set<String> privileges) {
		Ownership after = classifier.assessObservation(obs);
		Ownership before = obs.getObsId() == null ? null : PersistedOwnership.observation(classifier, obs.getObsId());
		if (obs.getObsId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (obs.getOrder() != null) { authorizeNestedOrder(obs.getOrder(), privileges); }
	}

	/** Returns true when the order is, or was, in a protected module. */
	private boolean authorizeNestedOrder(Order order, Set<String> privileges) {
		Ownership after = classifier.assessOrder(order);
		Ownership before = order.getOrderId() == null ? null : PersistedOwnership.order(classifier, order.getOrderId());
		if (order.getOrderId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		return after.module != null || (before != null && before.module != null);
	}

	private static void denyPurge(Ownership ownership) {
		if (ownership != null && (ownership.module != null || ownership.ambiguous)) { deny(); }
	}

	private void fhirEncounter(Encounter encounter, List<String> proxied) {
		Set<String> privileges = ModulePrivileges.current();
		Ownership after = classifier.assessStoredEncounter(encounter);
		Ownership before = PersistedOwnership.encounter(classifier, encounter.getEncounterId());
		if (encounter.getEncounterId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (encounter.getAllObs(true) != null) {
			for (Obs obs : encounter.getAllObs(true)) { authorizeNestedObservation(obs, privileges); }
		}
		if (encounter.getOrders() != null) {
			for (Order order : encounter.getOrders()) { authorizeNestedOrder(order, privileges); }
		}
		if (protectedModule(before, after) == null) { return; }
		boolean create = encounter.getEncounterId() == null;
		proxyUnlessAny(proxied, create ? PrivilegeConstants.ADD_ENCOUNTERS : PrivilegeConstants.EDIT_ENCOUNTERS,
		    PrivilegeConstants.ADD_ENCOUNTERS, PrivilegeConstants.EDIT_ENCOUNTERS);
	}

	private void fhirObservation(Obs obs, List<String> proxied) {
		Set<String> privileges = ModulePrivileges.current();
		Ownership after = classifier.assessObservation(obs);
		Ownership before = obs.getObsId() == null ? null : PersistedOwnership.observation(classifier, obs.getObsId());
		if (obs.getObsId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (obs.getOrder() != null) { authorizeNestedOrder(obs.getOrder(), privileges); }
		if (protectedModule(before, after) == null) { return; }
		boolean create = obs.getObsId() == null;
		proxyUnlessAny(proxied, create ? PrivilegeConstants.ADD_OBS : PrivilegeConstants.EDIT_OBS, PrivilegeConstants.ADD_OBS,
		    PrivilegeConstants.EDIT_OBS);
	}

	private void fhirOrder(Order order, List<String> proxied) {
		Set<String> privileges = ModulePrivileges.current();
		Ownership after = orderOwnership(order);
		Ownership before = order.getOrderId() == null ? null : PersistedOwnership.order(classifier, order.getOrderId());
		if (order.getOrderId() == null || before == null) { require(ModuleAccessPolicy.create(after, privileges)); }
		else { require(ModuleAccessPolicy.update(before, after, privileges)); }
		if (protectedModule(before, after) == null) { return; }
		boolean create = order.getOrderId() == null;
		proxyUnlessAny(proxied, create ? PrivilegeConstants.ADD_ORDERS : PrivilegeConstants.EDIT_ORDERS,
		    PrivilegeConstants.ADD_ORDERS, PrivilegeConstants.EDIT_ORDERS);
	}

	/**
	 * MedicationRequestTranslatorImpl allocates a DrugOrder and ServiceRequest's DAO is a TestOrder.
	 * Neither write sets an order type before {@code Session.saveOrUpdate}. A type that is present
	 * is classified as stored, so a conflicting type stays ambiguous.
	 */
	private Ownership orderOwnership(Order order) {
		if (order.getOrderType() != null || (!(order instanceof DrugOrder) && !(order instanceof TestOrder))) {
			return classifier.assessOrder(order);
		}
		OrderType type = new OrderType();
		type.setUuid(order instanceof DrugOrder ? OrderType.DRUG_ORDER_TYPE_UUID : OrderType.TEST_ORDER_TYPE_UUID);
		Order probe = order instanceof DrugOrder ? new DrugOrder() : new TestOrder();
		probe.setOrderType(type);
		return classifier.assessOrder(probe);
	}

	private static ModuleAccess protectedModule(Ownership before, Ownership after) {
		if (before != null && before.module != null) { return before.module; }
		if (after != null && after.module != null) { return after.module; }
		return null;
	}

	private static String deletePrivilege(Class<?> type) {
		if (type != null && Encounter.class.isAssignableFrom(type)) { return PrivilegeConstants.DELETE_ENCOUNTERS; }
		if (type != null && Obs.class.isAssignableFrom(type)) { return PrivilegeConstants.DELETE_OBS; }
		return PrivilegeConstants.DELETE_ORDERS;
	}

	private static void proxyWrite(List<String> proxied, String privilege) {
		if (!ModulePrivileges.own(privilege)) { proxy(proxied, privilege); }
	}

	/** FHIR {@code @Authorized} accepts any listed privilege. Proxy only when the role has none of them. */
	private static void proxyUnlessAny(List<String> proxied, String privilege, String... anyOf) {
		for (String candidate : anyOf) {
			if (ModulePrivileges.own(candidate)) { return; }
		}
		proxy(proxied, privilege);
	}

	/**
	 * A REST filter holds read proxies until the response is rendered. Outside a request they end
	 * with the service call, which is what the service tests assert.
	 */
	private static void proxyRead(List<String> proxied, String privilege) {
		List<String> held = heldReads.get();
		if (held != null) {
			if (!ModulePrivileges.own(privilege) && !held.contains(privilege)) {
				Context.addProxyPrivilege(privilege);
				held.add(privilege);
			}
			return;
		}
		proxy(proxied, privilege);
	}

	private static void proxy(List<String> proxied, String privilege) {
		Context.addProxyPrivilege(privilege);
		proxied.add(privilege);
	}

	private static void release(List<String> proxied) {
		for (int i = proxied.size() - 1; i >= 0; i--) { Context.removeProxyPrivilege(proxied.get(i)); }
	}

	private static void require(Verdict verdict) {
		if (verdict != Verdict.ALLOW) { deny(); }
	}

	private static Object deny() {
		throw new ContextAuthenticationException("Module access denied");
	}

	/** A nested REST read is omitted. A direct service read still throws, which the tests require. */
	private static Object omit() {
		return heldReads.get() != null ? null : deny();
	}

	private static <T> T argument(Object[] args, Class<T> type) {
		if (args == null) { return null; }
		for (Object arg : args) {
			if (type.isInstance(arg)) { return type.cast(arg); }
		}
		return null;
	}

	private static boolean isEncounterRead(String name) {
		return "getEncounter".equals(name) || "getEncounterByUuid".equals(name) || name.startsWith("getEncounters")
		        || "getCountOfEncounters".equals(name);
	}

	private static boolean isObservationRead(String name) {
		return "getObs".equals(name) || "getObsByUuid".equals(name) || name.startsWith("getObservations")
		        || "getComplexObs".equals(name) || "getRevisionObs".equals(name);
	}

	private static boolean isOrderRead(String name) {
		return "getOrder".equals(name) || "getOrderByUuid".equals(name) || "getOrderByOrderNumber".equals(name)
		        || "getOrders".equals(name) || "getActiveOrders".equals(name) || name.startsWith("getAllOrders")
		        || name.startsWith("getOrderHistory") || "getDiscontinuationOrder".equals(name) || "getRevisionOrder".equals(name)
		        || "getOrderGroup".equals(name) || "getOrderGroupByUuid".equals(name) || "getOrderGroupsByPatient".equals(name)
		        || "getOrderGroupsByEncounter".equals(name);
	}

	private static boolean isDiagnosisRead(String name) {
		return "getDiagnosis".equals(name) || "getDiagnosisByUuid".equals(name) || name.startsWith("getDiagnoses")
		        || isSummaryDiagnosisRead(name);
	}

	/** {@code DiagnosisService} reads whose privilege is applied here. */
	private static boolean isSummaryDiagnosisRead(String name) {
		return "getPrimaryDiagnoses".equals(name) || "getUniqueDiagnoses".equals(name);
	}

	/** {@code save} is too general a name to match alone. */
	private static boolean isDiagnosisWrite(String name, Object[] args) {
		return ("save".equals(name) || "voidDiagnosis".equals(name) || "unvoidDiagnosis".equals(name)
		        || "purgeDiagnosis".equals(name)) && argument(args, Diagnosis.class) != null;
	}

	/** transferEncounter voids and saves through {@code this}, so those calls never reach this advice. */
	private static boolean isEncounterWrite(String name) {
		return "saveEncounter".equals(name) || "voidEncounter".equals(name) || "unvoidEncounter".equals(name)
		        || "purgeEncounter".equals(name) || "transferEncounter".equals(name);
	}

	private static boolean isObservationWrite(String name) {
		return "saveObs".equals(name) || "voidObs".equals(name) || "unvoidObs".equals(name) || "purgeObs".equals(name);
	}

	/** saveRetrospectiveOrder reaches the private save without passing through saveOrder. */
	private static boolean isOrderWrite(String name) {
		return "saveOrder".equals(name) || "saveRetrospectiveOrder".equals(name) || "voidOrder".equals(name)
		        || "unvoidOrder".equals(name) || "purgeOrder".equals(name) || "discontinueOrder".equals(name)
		        || "updateOrderFulfillerStatus".equals(name);
	}
}
