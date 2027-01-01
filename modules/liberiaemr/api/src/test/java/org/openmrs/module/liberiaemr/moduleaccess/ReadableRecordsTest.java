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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import javax.persistence.criteria.CriteriaBuilder;
import javax.persistence.criteria.CriteriaQuery;
import javax.persistence.criteria.Root;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Diagnosis;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.MedicationDispense;
import org.openmrs.Obs;
import org.openmrs.OpenmrsObject;
import org.openmrs.Order;
import org.openmrs.OrderType;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.TestOrder;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.MethodBeforeAdvice;
import org.springframework.aop.framework.ProxyFactory;

/**
 * The condition of a query and the decision of the guard are the same decision. For each role of the real role
 * CSV, every stored encounter, observation, diagnosis, and order is put to both, and the answers must be equal.
 */
public class ReadableRecordsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String CONSULTATION = "Manage General Consultation";
	private static final String PRIVATE = "Manage Private Consultation";
	private static final String[] ROLES = { "Nurse", "Midwife", "Lab Technician", "Pharmacist", "Physician Assistant",
	        "Facility in-charge", "Systems Administrator", "Registrar", "Clinician", "Records Officer" };
	/** The one without a name belongs to no module. */
	private static final String[] TYPES = { "encountertype.anc-initial", "encountertype.consultation", "encountertype.hiv-care-visit",
	        "encountertype.srh-visit", "encountertype.mch-pnc", "encountertype.mch-family-planning", "encountertype.labor-delivery",
	        "encountertype.tb-screening", "encountertypes.lab-results", "encountertypes.immunizations", "encountertype.vitals",
	        "encountertype.triage", null, "encountertype.private-consultation" };
	/** None, one that belongs to no module, and forms of modules. Most of them do not go with most of the types. */
	private static final String[] FORMS = { null, "", "form.opd-consultation", "form.anc-national", "form.immunization",
	        "form.anc-initial", "form.triage" };
	private static final int NONE = 0;
	private static final int DRUG = 1;
	private static final int TEST = 7;
	private static final int OTHER = 13;
	private final List<Integer> encounters = new ArrayList<>();
	private SessionFactory factory;
	private Map<String, String[]> rows;
	private int nextObs = 700000;
	private int nextOrder = 700000;

	@Before public void records() throws Exception {
		rows = ModuleEntitlementsTest.roles();
		factory = Context.getRegisteredComponents(SessionFactory.class).get(0);
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		privilege(CONSULTATION);
		privilege(PRIVATE);
		Context.flushSession();
		sql("update encounter_type set view_privilege = null");
		for (int form = 2; form < FORMS.length; form++) {
			sql("insert into form (form_id, name, version, published, creator, date_created, retired, uuid) values (" + (700 + form)
			        + ", 'form " + form + "', '1', 1, 1, now(), 0, '" + ContentUuids.get("var." + FORMS[form] + ".uuid") + "')");
		}
		for (int type = 0; type < TYPES.length; type++) {
			String uuid = TYPES[type] == null ? "an-encounter-type-without-a-module---" : ContentUuids.get("var." + TYPES[type] + ".uuid");
			String view = type == 2 || type == 3 ? "'" + CONSULTATION + "'" : type == 13 ? "'" + PRIVATE + "'" : "null";
			sql("insert into encounter_type (encounter_type_id, name, creator, date_created, retired, view_privilege, uuid) values ("
			        + (700 + type) + ", 'type " + type + "', 1, now(), 0, " + view + ", '" + uuid + "')");
			for (int form = 0; form < FORMS.length; form++) {
				int id = 700000 + type * 100 + form;
				sql("insert into encounter (encounter_id, encounter_type, patient_id, form_id, encounter_datetime, creator, date_created, voided, uuid) "
				        + "values (" + id + ", " + (700 + type) + ", 2, " + (form == 0 ? "null" : form == 1 ? "1" : "" + (700 + form))
				        + ", now(), 1, now(), 0, 'encounter-" + id + "')");
				encounters.add(id);
			}
		}
		for (Integer encounter : encounters) { recorded(encounter); }
		recorded(null);
		Context.flushSession();
		Context.clearSession();
	}

	@After public void release() { ModuleAccessGuard.releaseHeld(); }

	/** What forms, panels of tests, and the services store in one encounter, each on its own and in groups. */
	private void recorded(Integer encounter) {
		for (int order : new int[] { NONE, DRUG, TEST, OTHER }) {
			int alone = obs(encounter, order, null);
			int member = obs(encounter, order, obs(encounter, order, null));
			obs(null, NONE, member);
			obs(encounter, NONE, obs(encounter, order, null));
			obs(encounter, order, obs(encounter, NONE, null));
			obs(null, order, obs(encounter, NONE, null));
			obs(encounter, NONE, obs(null, NONE, null));
			// A member of a panel in a panel.
			int panel = obs(encounter, order, obs(encounter, order, alone));
			obs(encounter, order, panel);
			obs(null, NONE, panel);
		}
		if (encounter != null) {
			sql("insert into encounter_diagnosis (diagnosis_id, diagnosis_non_coded, encounter_id, patient_id, certainty, dx_rank, creator, date_created, voided, uuid) "
			        + "values (" + encounter + ", 'finding', " + encounter + ", 2, 'CONFIRMED', 1, 1, now(), 0, 'diagnosis-" + encounter + "')");
		}
	}

	private int obs(Integer encounter, int orderType, Integer group) {
		int id = nextObs++;
		Integer order = null;
		if (orderType != NONE) {
			order = nextOrder++;
			sql("insert into orders (order_id, order_type_id, concept_id, orderer, encounter_id, patient_id, order_number, urgency, order_action, "
			        + "care_setting, date_activated, creator, date_created, voided, uuid) values (" + order + ", " + orderType + ", 5497, 1, "
			        + (encounter == null ? 3 : encounter) + ", 2, 'N-" + order + "', 'ROUTINE', 'NEW', 1, now(), 1, now(), 0, 'order-" + order + "')");
			if (orderType == TEST) { sql("insert into test_order (order_id) values (" + order + ")"); }
			if (orderType == DRUG) { sql("insert into drug_order (order_id, as_needed, dispense_as_written) values (" + order + ", 0, 0)"); }
		}
		sql("insert into obs (obs_id, person_id, concept_id, encounter_id, order_id, obs_group_id, obs_datetime, value_numeric, status, creator, date_created, voided, uuid) "
		        + "values (" + id + ", 2, 5089, " + encounter + ", " + order + ", " + group + ", now(), 50, 'FINAL', 1, now(), 0, 'obs-" + id + "')");
		return id;
	}

	private void sql(String statement) { factory.getCurrentSession().createSQLQuery(statement).executeUpdate(); }

	@Test public void aQueryFindsWhatTheGuardLetsEachRoleRead() throws Exception {
		Set<String> different = new HashSet<>();
		for (String role : ROLES) {
			as(role);
			for (Class<?> kind : new Class<?>[] { Encounter.class, Obs.class, Diagnosis.class, DrugOrder.class, TestOrder.class }) {
				Set<String> guarded = guarded(kind);
				assertEquals(role + " " + kind.getSimpleName(), guarded, found(kind));
				if (kind == Obs.class) { different.add(role + guarded.size()); }
			}
		}
		assertEquals("the comparison tells the roles apart", ROLES.length, different.size());
	}

	@Test public void aRoleWithoutObservationsOrOrdersOfItsOwnReadsThoseOfItsModules() throws Exception {
		for (String without : new String[] { PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_ORDERS,
		        PrivilegeConstants.GET_DIAGNOSES, CONSULTATION }) {
			as("Nurse", without);
			for (Class<?> kind : new Class<?>[] { Encounter.class, Obs.class, Diagnosis.class, DrugOrder.class, TestOrder.class }) {
				assertEquals(without + " " + kind.getSimpleName(), guarded(kind), found(kind));
			}
		}
	}

	/** Nothing of the distribution stores one. The query may then find more than the guard lets through, and never less. */
	@Test public void aGroupThatMixesModulesIsNeverLostByTheQuery() throws Exception {
		int[] some = { 700000, 700100, 700200, 700400, 700800, 701000, 701200, 700005 };
		for (int outer : some) {
			for (int inner : some) {
				if (outer == inner) { continue; }
				for (int order : new int[] { NONE, TEST }) {
					int member = obs(inner, order, obs(outer, NONE, null));
					obs(inner, NONE, obs(outer, order, member));
					obs(null, NONE, obs(null, NONE, obs(outer, order, obs(inner, NONE, obs(outer, NONE, null)))));
				}
			}
		}
		Context.flushSession();
		Context.clearSession();
		for (String role : ROLES) {
			as(role);
			Set<String> lost = guarded(Obs.class);
			lost.removeAll(found(Obs.class));
			assertEquals(role, Collections.emptySet(), lost);
		}
	}

	/** A report follows its results and orders. Only one that names neither, or has a conclusion, follows its encounter too. */
	@Test public void aDiagnosticReportIsReadWithTheResultsAndOrdersThatItNames() throws Exception {
		int[] some = { 700000, 700102, 700200, 700400, 700800, 701000, 701200, 700005 };
		int id = 1;
		for (String conclusion : new String[] { null, "", "a conclusion" }) {
			report(id++, null, 0, 0, conclusion);
			for (int encounter : some) {
				report(id++, encounter, 0, 0, conclusion);
				report(id++, encounter, obs(encounter, NONE, null), 0, conclusion);
				report(id++, null, obs(encounter, NONE, null), 0, conclusion);
				report(id++, encounter, obs(encounter, TEST, null), nextOrder - 1, conclusion);
				report(id++, encounter, obs(encounter, TEST, null), 0, conclusion);
				report(id++, encounter, obs(700000, NONE, null), 0, conclusion);
				obs(encounter, TEST, null);
				report(id++, null, 0, nextOrder - 1, conclusion);
				obs(encounter, TEST, null);
				report(id++, encounter, 0, nextOrder - 1, conclusion);
			}
		}
		Context.flushSession();
		Context.clearSession();
		Set<Integer> different = new HashSet<>();
		for (String role : ROLES) {
			as(role);
			if (!ModulePrivileges.matrixRole()) { continue; }
			Set<String> guarded = guardedReports();
			assertEquals(role, guarded, found(FhirDiagnosticReport.class));
			assertEquals(role, ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS), !guarded.isEmpty());
			different.add(guarded.size());
		}
		assertTrue("the comparison tells the roles apart", different.size() > 4);
		assertFalse("there is no such report", new ModuleAccessGuard().keepStoredReport("none", ModulePrivileges.current()));
		as("Clinician");
		// Of the eight for that type, the one that names only an order stays: an order does not follow the encounter type.
		assertEquals("all but those of the type that names a view privilege", 3 * (1 + 7 * 8 + 1), found(FhirDiagnosticReport.class).size());
		Context.authenticate("admin", "test");
		assertEquals(3 * (1 + 8 * 8), found(FhirDiagnosticReport.class).size());
	}

	@Test public void aReportOfTheRolesOwnResultIsReadWhereverItWasMade() throws Exception {
		int antenatal = 700005;
		int laboratory = 700800;
		int limited = 700200;
		report(1, antenatal, obs(antenatal, TEST, null), nextOrder - 1, null);
		report(2, antenatal, obs(antenatal, TEST, null), nextOrder - 1, "a conclusion");
		report(3, antenatal, obs(antenatal, NONE, null), 0, null);
		report(4, limited, obs(limited, TEST, null), nextOrder - 1, null);
		report(5, laboratory, obs(laboratory, NONE, null), 0, "a conclusion");
		report(6, antenatal, obs(antenatal, TEST, null), 0, null);
		sql("insert into fhir_diagnostic_report_results (diagnostic_report_id, obs_id) values (6, " + obs(antenatal, NONE, null) + ")");
		report(7, antenatal, 0, 0, null);
		Context.flushSession();
		Context.clearSession();
		reports("Lab Technician", "report-1", "report-5");
		reports("Nurse", "report-3", "report-7");
		reports("Midwife", "report-1", "report-2", "report-3", "report-5", "report-6", "report-7");
		for (String role : new String[] { "Physician Assistant", "Facility in-charge", "Systems Administrator", "Registrar" }) { reports(role); }
		as("Clinician");
		assertEquals("a view privilege that the role does not hold", new TreeSet<>(Arrays.asList("report-1", "report-2", "report-3", "report-5",
		    "report-6", "report-7")), found(FhirDiagnosticReport.class));
	}

	/** A bundle that would include reports is answered without them, also for a role that FHIR would refuse. */
	@Test public void aRoleWithoutEncountersIsAnsweredThatThereAreNoReports() throws Exception {
		report(1, 700800, obs(700800, TEST, null), nextOrder - 1, null);
		Context.flushSession();
		RecordDao dao = dao("DiagnosticReport", new Records(factory, FhirDiagnosticReport.class), PrivilegeConstants.GET_OBS);
		for (String role : new String[] { "Physician Assistant", "Facility in-charge" }) {
			as(role);
			assertEquals(role, 0, dao.getSearchResultsCount(0, 10));
			assertEquals(role, Collections.emptyList(), dao.getSearchResults(0, 10));
			assertNull(role, dao.get("report-1"));
		}
		as("Lab Technician");
		assertEquals(1, dao.getSearchResultsCount(0, 10));
	}

	private void reports(String role, String... expected) throws Exception {
		as(role);
		assertEquals(role, new TreeSet<>(Arrays.asList(expected)), guardedReports());
		assertEquals(role, new TreeSet<>(Arrays.asList(expected)), found(FhirDiagnosticReport.class));
	}

	private Set<String> guardedReports() {
		Set<String> guarded = new TreeSet<>();
		for (String report : uuids(stored(FhirDiagnosticReport.class))) {
			if (new ModuleAccessGuard().keepStoredReport(report, ModulePrivileges.current())) { guarded.add(report); }
		}
		return guarded;
	}

	private void report(int id, Integer encounter, int result, int order, String conclusion) {
		sql("insert into fhir_diagnostic_report (diagnostic_report_id, encounter_id, conclusion, uuid) values (" + id + ", " + encounter + ", "
		        + (conclusion == null ? "null" : "'" + conclusion + "'") + ", 'report-" + id + "')");
		if (result > 0) { sql("insert into fhir_diagnostic_report_results (diagnostic_report_id, obs_id) values (" + id + ", " + result + ")"); }
		if (order > 0) { sql("insert into fhir_diagnostic_report_service_request (diagnostic_report_id, order_id) values (" + id + ", " + order + ")"); }
	}

	@Test public void onlyThePharmacyRolesFindDispensesAndNoMatrixRoleFindsVisitsAsEncounters() throws Exception {
		as("Pharmacist");
		assertNull(condition(MedicationDispense.class));
		as("Lab Technician");
		assertEquals(Collections.emptySet(), found(MedicationDispense.class));
		assertEquals(Collections.emptySet(), found(Visit.class));
		as("Clinician");
		assertNull(condition(MedicationDispense.class));
		assertFalse(found(Visit.class).isEmpty());
	}

	@Test public void aCallerWhoMayReadEverythingIsNotGivenACondition() throws Exception {
		Context.authenticate("admin", "test");
		assertNull(ReadableRecords.ofCaller());
		as("Clinician");
		assertTrue("the type names a view privilege", ReadableRecords.ofCaller() != null);
		sql("update encounter_type set view_privilege = null");
		assertNull("a change to a type applies to the next read", ReadableRecords.ofCaller());
	}

	// --- a DAO of the shape of those of FHIR ------------------------------------------------------

	public interface RecordDao {
		Object get(String uuid);
		List<?> getSearchResults(int from, int to);
		int getSearchResultsCount(int from, int to);
	}

	public static class Records implements RecordDao {
		private final SessionFactory sessionFactory;
		private final Class<?> kind;

		Records(SessionFactory sessionFactory, Class<?> kind) {
			this.sessionFactory = sessionFactory;
			this.kind = kind;
		}

		private <T> List<T> read(Class<T> result, String uuid, int from, int to) {
			Session session = sessionFactory.getCurrentSession();
			CriteriaBuilder build = session.getCriteriaBuilder();
			CriteriaQuery<T> query = build.createQuery(result);
			Root<?> root = query.from(kind);
			query.select((javax.persistence.criteria.Selection) (result == Long.class ? build.count(root) : root));
			if (uuid != null) { query.where(build.equal(root.get("uuid"), uuid)); }
			if (result != Long.class) { query.orderBy(build.desc(root.get("uuid"))); }
			List<T> once = session.createQuery(query).setFirstResult(from).setMaxResults(to - from).getResultList();
			assertEquals("a query can be run again", once, session.createQuery(query).setFirstResult(from).setMaxResults(to - from).getResultList());
			return once;
		}

		@Override
		public Object get(String uuid) {
			List<?> found = read(kind, uuid, 0, 1);
			return found.isEmpty() ? null : found.get(0);
		}

		@Override
		public List<?> getSearchResults(int from, int to) { return read(kind, null, from, to); }

		@Override
		public int getSearchResultsCount(int from, int to) { return read(Long.class, null, 0, 1).get(0).intValue(); }
	}

	/** Asks without the session factory it was given. */
	public static class Stray extends Records {
		private final SessionFactory[] other;

		Stray(SessionFactory factory, Class<?> kind) {
			super(factory, kind);
			other = new SessionFactory[] { factory };
		}

		@Override
		public int getSearchResultsCount(int from, int to) { return new Records(other[0], Encounter.class).getSearchResultsCount(from, to); }
	}

	private RecordDao dao(String resource, RecordDao target, String required) {
		ProxyFactory proxies = new ProxyFactory();
		proxies.setInterfaces(RecordDao.class);
		proxies.setTarget(target);
		proxies.addAdvice((MethodBeforeAdvice) (Method method, Object[] args, Object self) -> {
			if (!Context.hasPrivilege(required)) { throw new ContextAuthenticationException("needs " + required); }
		});
		RecordDao dao = (RecordDao) proxies.getProxy();
		assertTrue(FhirReadableRecords.advise(Collections.singletonList(dao), resource));
		return dao;
	}

	private RecordDao encounterDao() { return dao("Encounter", new Records(factory, Encounter.class), PrivilegeConstants.GET_ENCOUNTERS); }

	private RecordDao obsDao() { return dao("Observation", new Records(factory, Obs.class), PrivilegeConstants.GET_OBS); }

	@Test public void aSearchCountsAndPagesWhatTheRoleReads() throws Exception {
		RecordDao encounterDao = encounterDao();
		RecordDao obsDao = obsDao();
		for (String role : new String[] { "Nurse", "Midwife", "Lab Technician", "Physician Assistant", "Clinician" }) {
			as(role);
			for (boolean inAResponse : new boolean[] { false, true }) {
				if (inAResponse) { ModuleAccessGuard.holdReads(); }
				assertPages(role, encounterDao, guarded(Encounter.class));
				assertPages(role, obsDao, guarded(Obs.class));
				ModuleAccessGuard.releaseHeld();
			}
			assertEquals("no privilege is left behind", ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS),
			    Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS));
		}
		as("Facility in-charge");
		assertPages("Facility in-charge", encounterDao, guarded(Encounter.class));
		assertPages("Facility in-charge", obsDao, guarded(Obs.class));
		for (String role : new String[] { "Systems Administrator", "Pharmacist" }) {
			as(role);
			refused(() -> obsDao.getSearchResultsCount(0, 10));
			refused(() -> obsDao.getSearchResults(0, 10));
		}
		as("Systems Administrator");
		refused(() -> encounterDao.getSearchResultsCount(0, 10));
		Context.authenticate("admin", "test");
		assertPages("admin", encounterDao, everything(Encounter.class));
	}

	private static void assertPages(String label, RecordDao dao, Set<String> expected) {
		assertEquals(label, expected.size(), dao.getSearchResultsCount(0, 10));
		List<String> paged = new ArrayList<>();
		int size = Math.max(expected.size() / 7, 1);
		for (int from = 0; from < expected.size() + size; from += size) {
			List<?> page = dao.getSearchResults(from, from + size);
			assertEquals(label + " full pages up to the last", Math.max(0, Math.min(size, expected.size() - from)), page.size());
			paged.addAll(uuids(page));
		}
		assertEquals(label + " once each", expected.size(), paged.size());
		assertEquals(label, expected, new TreeSet<>(paged));
	}

	/** FHIR reads a record by its uuid before it changes it. The response filter decides that one. */
	@Test public void oneRecordIsDecidedHereOnlyForARoleWithoutEncounters() throws Exception {
		RecordDao dao = encounterDao();
		String limited = "encounter-700200";
		String immunization = "encounter-700900";
		as("Physician Assistant", CONSULTATION);
		assertNull(dao.get(limited));
		assertEquals(immunization, ((Encounter) dao.get(immunization)).getUuid());
		as("Midwife");
		assertEquals(limited, ((Encounter) dao.get(limited)).getUuid());
	}

	@Test public void aQueryThatTheConditionDidNotReachIsReportedAndClosedToARoleWithoutEncounters() throws Exception {
		RecordDao dao = dao("Observation", new Stray(factory, Obs.class), PrivilegeConstants.GET_OBS);
		as("Physician Assistant");
		refused(() -> dao.getSearchResultsCount(0, 10));
		as("Nurse");
		assertEquals("the response filter still decides each record", everything(Encounter.class).size(), dao.getSearchResultsCount(0, 10));
	}

	@Test public void aDaoThatCannotBeAdvisedIsReported() {
		assertFalse(FhirReadableRecords.advise(Collections.emptyList(), "Test"));
		assertFalse(FhirReadableRecords.advise(null, "Test"));
		assertFalse("one of two", FhirReadableRecords.advise(Arrays.asList(obsDao(), new Object()), "Test"));
		ProxyFactory without = new ProxyFactory();
		without.setInterfaces(Runnable.class);
		without.setTarget(new Thread());
		assertFalse("no session factory", FhirReadableRecords.advise(Collections.singletonList(without.getProxy()), "Test"));
		FhirReadableRecords.decided("Test", false);
		assertTrue(ModuleAccessInstaller.undecided("Test"));
		assertFalse(ModuleAccessInstaller.undecided("Observation"));
		FhirReadableRecords.decided("Test", true);
		assertFalse(ModuleAccessInstaller.undecided("Test"));
	}

	// --- both decisions ---------------------------------------------------------------------------

	/** What the guard answers for each stored record, loaded without it. */
	private Set<String> guarded(Class<?> kind) {
		ModuleAccessGuard guard = new ModuleAccessGuard();
		Set<String> privileges = ModulePrivileges.current();
		List<Object> kept = new ArrayList<>();
		boolean matrix = ModulePrivileges.matrixRole();
		for (Object record : stored(kind)) {
			if (!matrix || (record instanceof Encounter ? guard.keepEncounter((Encounter) record, privileges, ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS))
			        : record instanceof Obs ? guard.keepObservation((Obs) record, privileges, ModulePrivileges.own(PrivilegeConstants.GET_OBS))
			        : record instanceof Diagnosis ? guard.keepDiagnosis((Diagnosis) record, privileges, ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES))
			        : guard.keepOrder((Order) record, privileges, ModulePrivileges.own(PrivilegeConstants.GET_ORDERS)))) {
				kept.add(record);
			}
		}
		Collection<Object> refused = EncounterViewPrivilege.refused(kept);
		kept.removeIf(refused::contains);
		return new TreeSet<>(uuids(kept));
	}

	private Set<String> everything(Class<?> kind) { return new TreeSet<>(uuids(stored(kind))); }

	private List<?> stored(Class<?> kind) { return factory.getCurrentSession().createQuery("from " + kind.getName()).list(); }

	private Set<String> found(Class<?> kind) {
		CriteriaQuery<Object> query = factory.getCurrentSession().getCriteriaBuilder().createQuery(Object.class);
		Root<?> root = query.from(kind);
		ReadableRecords readable = ReadableRecords.ofCaller();
		javax.persistence.criteria.Predicate condition = readable == null ? null
		        : readable.condition(factory.getCurrentSession().getCriteriaBuilder(), query, root);
		if (condition != null) { query.where(condition); }
		return new TreeSet<>(uuids(factory.getCurrentSession().createQuery(query.select(root)).getResultList()));
	}

	private Object condition(Class<?> kind) {
		CriteriaQuery<Object> query = factory.getCurrentSession().getCriteriaBuilder().createQuery(Object.class);
		return ReadableRecords.ofCaller().condition(factory.getCurrentSession().getCriteriaBuilder(), query, query.from(kind));
	}

	private static List<String> uuids(Collection<?> records) {
		List<String> uuids = new ArrayList<>();
		for (Object record : records) { uuids.add(((OpenmrsObject) record).getUuid()); }
		return uuids;
	}

	private static void refused(Runnable call) {
		try { call.run(); }
		catch (ContextAuthenticationException e) { return; }
		fail("should have been refused");
	}

	/** Signs in a new user with exactly this role's privileges in roles-common.csv, less the ones named. */
	private void as(String roleName, String... without) throws Exception {
		Context.authenticate("admin", "test");
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		names.removeAll(Arrays.asList(without));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		role.setPrivileges(new HashSet<Privilege>());
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "reader-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Query", null, "Reader"));
		user.getPerson().setGender("F");
		user.setUsername(username);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(username, PASSWORD);
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}
}
