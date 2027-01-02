/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.controller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.lang.reflect.Field;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.beanutils.PropertyUtils;
import org.hibernate.SessionFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.ConceptNumeric;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.GlobalProperty;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Provider;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.criticalresults.CriticalResults;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.web.moduleaccess.ShippedRoles;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * Critical laboratory results (LE-720). Patient 7 has a test ordered by a Physician Assistant. The test is critical at 7 or below and
 * at 20 or above. OpenMRS marks a result from 2.7 on; for an older one {@link #marked} does it with the same rule.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class CriticalResultsTest extends BaseModuleContextSensitiveTest {
	private static final Set<String> READS = new HashSet<>(Arrays.asList("Clinician", "Physician Assistant", "Midwife", "Lab Technician",
	    "Facility in-charge", "Systems Administrator"));
	private static final String GENERAL = "(Privilege Level|Application|Organizational): .*";

	private final MockHttpServletRequest http = new MockHttpServletRequest();
	private final Map<String, String> accounts = new HashMap<>();
	private CriticalResultsController controller;
	private InstanceRole instance = InstanceRole.FACILITY;
	private Patient patient;
	private Concept test;
	private Concept panel;
	private EncounterType orders;
	private int next = 7300;

	@Before public void order() throws Exception {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		set("ownTransaction", false);
		set("shareMillis", 0L);
		controller = new CriticalResultsController() {
			@Override
			protected InstanceRole instanceRole() { return instance; }
		};
		controller.setResults(Context.getRegisteredComponents(CriticalResults.class).get(0));
		EncounterType seen = new EncounterType("seen", "seen");
		seen.setUuid(ContentUuids.get("var.encountertype.critical-result-seen.uuid"));
		seen.setViewPrivilege(Context.getUserService().savePrivilege(new Privilege("View Critical Result Confirmations", "QA")));
		Context.getEncounterService().saveEncounterType(seen);
		orders = new EncounterType("QA Order", "QA");
		Context.getEncounterService().saveEncounterType(orders);
		concept(new Concept(), "lab.critical-result-seen", "Text");
		ConceptNumeric numeric = new ConceptNumeric();
		numeric.setLowAbsolute(0d);
		numeric.setLowCritical(7d);
		numeric.setLowNormal(10d);
		numeric.setHiNormal(15d);
		numeric.setHiCritical(20d);
		numeric.setUnits("g/dL");
		numeric.setAllowDecimal(true);
		test = concept(numeric, null, "Numeric");
		panel = concept(new Concept(), null, "N/A");
		patient = Context.getPatientService().getPatient(7);
		property(CriticalResults.GP_FROM, LocalDate.now().toString());
		property(CriticalResults.GP_SECOND_GROUP, "Facility in-charge");
	}

	@After public void asOnAServer() throws Exception {
		set("ownTransaction", true);
		set("shareMillis", 30000L);
	}

	// --- the switch -------------------------------------------------------------------------------

	@Test public void nothingIsListedOrConfirmedWhileItIsOff() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		property(CriticalResults.GP_FROM, " ");
		as("Physician Assistant");
		assertEquals(Collections.singletonMap("enabled", false), controller.open(http));
		assertEquals(Collections.singletonMap("enabled", false), chart());
		refused(409, result);
		assertEquals(0, confirmations());
	}

	@Test public void onlyResultsFromTheFirstDayCountAndABadDateHidesNothing() throws Exception {
		Obs old = result(order("Physician Assistant"), 5);
		sql("update obs set date_created = '2020-01-01 10:00:00' where obs_id = " + old.getObsId());
		Context.clearSession();
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		asAdmin();
		property(CriticalResults.GP_FROM, "yes");
		as("Physician Assistant");
		assertEquals(Collections.singletonList(old.getUuid()), open());
		assertTrue(String.valueOf(controller.open(http).get("problem")).contains("is not a date"));
	}

	// --- which results ----------------------------------------------------------------------------

	@Test public void aResultAtOrBeyondALimitWaitsForWhoOrderedIt() throws Exception {
		int order = order("Physician Assistant");
		Obs low = result(order, 7);
		Obs high = result(order, 20);
		for (double value : new double[] { 7.1, 10, 12, 19.9 }) { result(order, value); }
		as("Physician Assistant");
		assertEquals(new HashSet<>(Arrays.asList(low.getUuid(), high.getUuid())), new HashSet<>(open()));
		Map<String, Object> row = row(low);
		assertEquals(7.0, row.get("value"));
		assertEquals("g/dL", row.get("units"));
		assertEquals("LOW", row.get("level"));
		assertEquals(false, row.get("overdue"));
		assertEquals("Shipped Role", row.get("orderedBy"));
		assertEquals(true, row.get("mayConfirm"));
		if (marks()) { assertEquals(7.0, row.get("limit")); }
		assertEquals("HIGH", row(high).get("level"));
	}

	/** The page of the laboratory names the order in each member. Another system can name it in the group only. */
	@Test public void aMemberOfAPanelCountsWithAndWithoutItsOwnOrder() throws Exception {
		for (String role : new String[] { "Physician Assistant", "Clinician" }) {
			int order = order(role);
			Obs group = new Obs(patient, panel, new Date(), null);
			Obs member = value(5);
			group.addGroupMember(member);
			group.setOrder(Context.getOrderService().getOrder(order));
			if ("Physician Assistant".equals(role)) { member.setOrder(Context.getOrderService().getOrder(order)); }
			save(group);
			as(role);
			assertEquals(role, Collections.singletonList(member.getUuid()), open());
			confirm(member);
			assertEquals(role, Collections.emptyList(), open());
		}
	}

	/** As the page of the laboratory saves it, and as another system can send it. */
	@Test public void aResultSavedOverRestRaisesOne() throws Exception {
		String order = uuid("orders", order("Physician Assistant"));
		Encounter encounter = encounter();
		signIn("Lab Technician");
		rest("encounter/" + encounter.getUuid(), new SimpleObject().add("obs", Collections.singletonList(
		    new SimpleObject().add("concept", test.getUuid()).add("value", 5).add("order", order))));
		asAdmin();
		rest("obs", new SimpleObject().add("person", patient.getUuid()).add("concept", test.getUuid()).add("value", 21).add("order", order)
		        .add("obsDatetime", "2026-01-01T10:00:00.000+0000"));
		marked();
		as("Physician Assistant");
		assertEquals(2, open().size());
	}

	@Test public void aNumberThatAClinicianEntersOnAFormRaisesNone() throws Exception {
		save(value(5));
		signIn("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		assertEquals(Collections.emptyList(), chart().get("results"));
	}

	@Test public void theAlertFollowsACorrectionAndADeletion() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		as("Physician Assistant");
		confirm(result);
		asAdmin();
		Obs still = corrected(result, 4);
		as("Physician Assistant");
		assertEquals("another critical value is confirmed again", Collections.singletonList(still.getUuid()), open());
		refused(409, result);
		asAdmin();
		Obs normal = corrected(still, 12);
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		asAdmin();
		Obs again = corrected(normal, 25);
		as("Physician Assistant");
		assertEquals(Collections.singletonList(again.getUuid()), open());
		asAdmin();
		Context.getObsService().voidObs(Context.getObsService().getObs(again.getObsId()), "Wrong client");
		Context.flushSession();
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		refused(409, again);
	}

	/** Core keeps the old mark when the new value is in a range without limits. */
	@Test public void aCorrectionToAValueWithoutALimitRaisesNone() throws Exception {
		if (!marks()) { return; }
		ConceptNumeric numeric = Context.getConceptService().getConceptNumeric(test.getConceptId());
		numeric.setHiCritical(null);
		Context.getConceptService().saveConcept(numeric);
		Obs result = result(order("Physician Assistant"), 5);
		Obs high = corrected(result, 18);
		assertEquals("what core leaves", Obs.Interpretation.CRITICALLY_LOW, high.getInterpretation());
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
	}

	@Test public void anEditOfSomethingElseKeepsTheConfirmation() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		as("Physician Assistant");
		confirm(result);
		asAdmin();
		Obs stored = Context.getObsService().getObs(result.getObsId());
		stored.setComment("Sample was haemolysed");
		Obs same = Context.getObsService().saveObs(stored, "comment");
		marked();
		assertNotEquals(result.getUuid(), same.getUuid());
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		assertNotNull(row(same).get("seenAt"));
	}

	// --- who --------------------------------------------------------------------------------------

	@Test public void theSecondGroupSeesItAfterTheTimeAndTheOthersOnlyInTheChart() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		signIn("Facility in-charge");
		assertEquals(Collections.emptyList(), open());
		assertEquals(false, row(result).get("mayConfirm"));
		refused(403, result);
		ago(result, 119);
		as("Facility in-charge");
		assertEquals(Collections.emptyList(), open());
		ago(result, 121);
		for (String role : new String[] { "Clinician", "Lab Technician" }) {
			signIn(role);
			assertEquals(role, Collections.emptyList(), open());
			assertEquals(role, true, row(result).get("overdue"));
			refused(403, result);
		}
		as("Physician Assistant");
		assertEquals(1, open().size());
		as("Facility in-charge");
		assertEquals(1, open().size());
		Map<String, Object> seen = confirm(result);
		assertEquals("Shipped Role", seen.get("seenBy"));
		assertEquals(Collections.emptyList(), open());
		as("Physician Assistant");
		assertEquals(Collections.emptyList(), open());
		assertEquals(false, row(result).get("mayConfirm"));
	}

	@Test public void theTimeIsASetting() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		ago(result, 31);
		property(CriticalResults.GP_MINUTES, "30");
		signIn("Facility in-charge");
		assertEquals(1, open().size());
		asAdmin();
		property(CriticalResults.GP_MINUTES, "soon");
		as("Facility in-charge");
		assertEquals(0, open().size());
	}

	@Test public void theSecondGroupSeesItAtOnceWhenTheRequesterCannotBeReached() throws Exception {
		List<Integer> orders = new ArrayList<>();
		Provider without = new Provider();
		Person person = new Person();
		person.addName(new PersonName("Without", null, "Account"));
		person.setGender("F");
		without.setPerson(Context.getPersonService().savePerson(person));
		orders.add(order(without));
		orders.add(order("Physician Assistant"));
		User left = Context.getUserService().getUserByUsername(accounts.get("Physician Assistant"));
		Context.getUserService().retireUser(left, "Left");
		// Without access to results any more.
		orders.add(order("Registrar"));
		for (int order : orders) { result(order, 5); }
		signIn("Facility in-charge");
		assertEquals(3, open().size());
		as("Registrar");
		assertEquals(false, controller.open(http).get("enabled"));
		assertEquals(Collections.emptyList(), chart().get("results"));
	}

	@Test public void aGroupThatNobodyIsInLeavesItToEveryReader() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		ago(result, 121);
		property(CriticalResults.GP_SECOND_GROUP, "No such role");
		signIn("Lab Technician");
		assertEquals(1, open().size());
		assertNotNull(confirm(result).get("seenAt"));
	}

	@Test public void whoeverEnteredTheResultConfirmsItToo() throws Exception {
		int order = order("Midwife");
		as("Midwife");
		Obs result = value(5);
		result.setOrder(Context.getOrderService().getOrder(order));
		asAdmin();
		save(result);
		sql("update obs set creator = (select user_id from users where username = '" + accounts.get("Midwife") + "') where obs_id = " + result.getObsId());
		as("Midwife");
		assertEquals(1, open().size());
		confirm(result);
		assertEquals(0, open().size());
	}

	@Test public void eachShippedRoleReadsOrSeesNothing() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			ShippedRoles.signIn(role.getKey(), role.getValue());
			List<?> shown = (List<?>) chart().get("results");
			if (role.getKey().matches(GENERAL)) { continue; }
			assertEquals(role.getKey(), READS.contains(role.getKey()) ? 1 : 0, shown.size());
			// Without the right to read results there is no list, and no link to it.
			assertEquals(role.getKey(), READS.contains(role.getKey()), controller.open(http).get("enabled"));
			if (READS.contains(role.getKey())) { assertEquals(role.getKey(), Collections.emptyList(), open()); }
			refused(403, result);
		}
		assertEquals(0, confirmations());
	}

	/** A result in an encounter with a view privilege, as a private consultation has. */
	@Test public void aResultThatTheUserMayNotOpenIsNotMentioned() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		orders = Context.getEncounterService().getEncounterType(orders.getEncounterTypeId());
		orders.setViewPrivilege(Context.getUserService().savePrivilege(new Privilege("QA private", "QA")));
		Context.getEncounterService().saveEncounterType(orders);
		ago(result, 500);
		for (String role : new String[] { "Facility in-charge", "Physician Assistant" }) {
			if (accounts.containsKey(role)) { as(role); } else { signIn(role); }
			assertEquals(role, Collections.emptyList(), open());
			assertEquals(role, Collections.emptyList(), chart().get("results"));
			refused(403, result);
		}
		Set<String> named = new HashSet<>(ShippedRoles.all().get("Facility in-charge"));
		named.add("QA private");
		ShippedRoles.signIn("Facility in-charge", named);
		assertEquals(1, open().size());
	}

	@Test public void aHiddenResultShowsThatItWaitsAndNothingElse() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		property("liberiaemr.sensitiveValues.enabled", "true");
		property("liberiaemr.sensitiveValues.rules.national", "{\"questions\":[\"" + test.getUuid() + "\"]}");
		as("Physician Assistant");
		assertEquals(1, open().size());
		assertEquals(new HashSet<>(Arrays.asList("uuid", "since", "orderedBy", "overdue", "hidden", "mayConfirm")), row(result).keySet());
		refused(403, result);
	}

	// --- confirmations ----------------------------------------------------------------------------

	@Test public void theFirstConfirmationStays() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		ago(result, 500);
		signIn("Facility in-charge");
		Object at = confirm(result).get("seenAt");
		sql("update encounter set encounter_datetime = '2027-01-01 08:00:00' where encounter_type = (select encounter_type_id from encounter_type"
		        + " where uuid = '" + ContentUuids.get("var.encountertype.critical-result-seen.uuid") + "')");
		Context.clearSession();
		as("Physician Assistant");
		assertNotEquals(at, confirm(result).get("seenAt"));
		assertEquals(1, confirmations());
	}

	@Test public void nothingElseWritesOrReadsAConfirmation() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		as("Physician Assistant");
		confirm(result);
		String uuid = (String) query("select e.uuid from encounter e join encounter_type t on t.encounter_type_id = e.encounter_type where t.uuid = '"
		        + ContentUuids.get("var.encountertype.critical-result-seen.uuid") + "'").get(0);
		Encounter read = null;
		try { read = Context.getEncounterService().getEncounterByUuid(uuid); }
		catch (RuntimeException refused) { /* refused is as good as not there */ }
		assertNull(read);
		asAdmin();
		try { Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounterByUuid(uuid), "test"); fail("voided"); }
		catch (ContextAuthenticationException e) { assertTrue(e.getMessage(), e.getMessage().contains("where it is shown")); }
	}

	@Test public void aMergeMovesOpenAndConfirmedResults() throws Exception {
		int order = order("Physician Assistant");
		Obs seen = result(order, 5);
		Obs waits = result(order, 25);
		as("Physician Assistant");
		confirm(seen);
		asAdmin();
		Patient kept = Context.getPatientService().getPatient(8);
		Context.getPatientService().mergePatients(kept, Context.getPatientService().getPatient(7));
		marked();
		patient = Context.getPatientService().getPatient(8);
		as("Physician Assistant");
		List<?> open = (List<?>) controller.open(http).get("results");
		assertEquals(1, open.size());
		assertEquals(25.0, ((Map<?, ?>) open.get(0)).get("value"));
		assertEquals(patient.getUuid(), ((Map<?, ?>) open.get(0)).get("patientUuid"));
		List<?> all = (List<?>) chart().get("results");
		assertEquals(2, all.size());
		for (Object row : all) {
			if (Double.valueOf(5).equals(((Map<?, ?>) row).get("value"))) { assertEquals("Shipped Role", ((Map<?, ?>) row).get("seenBy")); }
		}
		assertNotNull(waits);
	}

	@Test public void aClientWhoDiedStaysOnTheList() throws Exception {
		result(order("Physician Assistant"), 5);
		sql("update person set dead = true where person_id = 7");
		Context.clearSession();
		as("Physician Assistant");
		assertEquals(true, ((Map<?, ?>) ((List<?>) controller.open(http).get("results")).get(0)).get("deceased"));
	}

	@Test public void centralShowsWhoConfirmedAndListsNothing() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		Obs other = result(order("Physician Assistant"), 4);
		as("Physician Assistant");
		confirm(result);
		instance = InstanceRole.CENTRAL;
		assertEquals(Collections.singletonMap("enabled", false), controller.open(http));
		assertEquals("Shipped Role", row(result).get("seenBy"));
		assertEquals(false, row(other).get("mayConfirm"));
		assertEquals(403, controller.confirm(patient.getUuid(), other.getUuid(), http).getStatusCodeValue());
	}

	@Test public void itIsSavedInATransactionOfItsOwn() throws Exception {
		Obs result = result(order("Physician Assistant"), 5);
		set("ownTransaction", true);
		try { confirm(result); fail("inside the transaction of the test"); }
		catch (IllegalStateException e) { assertTrue(e.getMessage().contains("transaction")); }
	}

	// --- helpers ----------------------------------------------------------------------------------

	private static boolean marks() { return PropertyUtils.isReadable(new Obs(), "referenceRange"); }

	/** What OpenMRS 2.7 and later do when a result is saved. */
	private void marked() {
		Context.flushSession();
		if (!marks()) {
			sql("update obs set interpretation = case when value_numeric <= 7 then 'CRITICALLY_LOW' when value_numeric >= 20 then 'CRITICALLY_HIGH'"
			        + " else 'NORMAL' end where concept_id = " + test.getConceptId());
		}
		Context.clearSession();
	}

	private Obs value(double value) {
		Obs obs = new Obs(Context.getPatientService().getPatient(patient.getPatientId()), test, new Date(), null);
		obs.setValueNumeric(value);
		return obs;
	}

	private Encounter encounter() {
		Encounter encounter = new Encounter();
		encounter.setPatient(Context.getPatientService().getPatient(7));
		encounter.setEncounterType(orders);
		encounter.setEncounterDatetime(new Date());
		return Context.getEncounterService().saveEncounter(encounter);
	}

	private Obs save(Obs obs) {
		Encounter encounter = encounter();
		encounter.addObs(obs);
		Context.getEncounterService().saveEncounter(encounter);
		marked();
		return obs;
	}

	/** As an administrator, who stays signed in. */
	private Obs result(int order, double value) {
		asAdmin();
		Obs obs = value(value);
		obs.setOrder(Context.getOrderService().getOrder(order));
		return save(obs);
	}

	private Obs corrected(Obs result, double value) {
		Obs stored = Context.getObsService().getObs(result.getObsId());
		stored.setValueNumeric(value);
		Obs saved = Context.getObsService().saveObs(stored, "Typed wrongly");
		marked();
		return Context.getObsService().getObs(saved.getObsId());
	}

	private void ago(Obs result, int minutes) {
		asAdmin();
		sql("update obs set date_created = '" + new java.sql.Timestamp(System.currentTimeMillis() - minutes * 60000L) + "' where obs_id = " + result.getObsId());
		property(CriticalResults.GP_FROM, LocalDate.now().minusDays(2).toString());
		Context.clearSession();
	}

	/** A test order for patient 7 by a new account of this role, or the account made before. */
	private int order(String role) throws Exception {
		if (!accounts.containsKey(role)) { signIn(role); }
		asAdmin();
		Provider provider = new Provider();
		provider.setPerson(Context.getUserService().getUserByUsername(accounts.get(role)).getPerson());
		return order(provider);
	}

	private int order(Provider provider) {
		asAdmin();
		provider.setIdentifier("QA" + next);
		Context.getProviderService().saveProvider(provider);
		int id = next++;
		String started = new java.sql.Timestamp(System.currentTimeMillis() / 1000 * 1000).toString();
		Context.flushSession();
		sql("insert into orders (order_id, order_type_id, order_number, urgency, order_action, concept_id, orderer, date_activated, creator, date_created,"
		        + " voided, patient_id, uuid, care_setting, encounter_id) values (" + id + ", 2, 'L" + id + "', 'ROUTINE', 'NEW', " + test.getConceptId()
		        + ", " + provider.getProviderId() + ", '" + started + "', 1, '" + started + "', false, 7, '" + UUID.randomUUID() + "', 1, 3)");
		sql("insert into test_order (order_id) values (" + id + ")");
		return id;
	}

	private static String uuid(String table, int id) { return (String) query("select uuid from " + table + " where order_id = " + id).get(0); }

	private void signIn(String role) throws Exception { accounts.put(role, ShippedRoles.signIn(role, ShippedRoles.all().get(role))); }

	private void as(String role) { Context.authenticate(accounts.get(role), ShippedRoles.PASSWORD); }

	private static void asAdmin() { Context.authenticate("admin", "test"); }

	private Map<String, Object> chart() { return controller.ofClient(patient.getUuid(), http); }

	private List<Object> open() {
		List<Object> uuids = new ArrayList<>();
		for (Object row : (List<?>) controller.open(http).get("results")) { uuids.add(((Map<?, ?>) row).get("uuid")); }
		return uuids;
	}

	@SuppressWarnings("unchecked")
	private Map<String, Object> row(Obs result) {
		for (Object row : (List<?>) chart().get("results")) { if (result.getUuid().equals(((Map<?, ?>) row).get("uuid"))) { return (Map<String, Object>) row; } }
		throw new AssertionError("not in the chart");
	}

	private Map<String, Object> confirm(Obs result) {
		ResponseEntity<Map<String, Object>> answer = controller.confirm(patient.getUuid(), result.getUuid(), http);
		assertEquals(200, answer.getStatusCodeValue());
		return answer.getBody();
	}

	private void refused(int status, Obs result) {
		try { controller.confirm(patient.getUuid(), result.getUuid(), http); }
		catch (CriticalResults.Refused e) {
			assertEquals(e.getMessage(), status, controller.refused(e).getStatusCodeValue());
			return;
		}
		throw new AssertionError("Expected " + status);
	}

	private static void rest(String path, SimpleObject body) throws Exception {
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		MockHttpServletRequest asked = new MockHttpServletRequest("POST", "/openmrs/ws/rest/v1/" + path);
		String[] parts = path.split("/");
		if (parts.length == 1) { rest.create(parts[0], body, asked, new MockHttpServletResponse()); }
		else { rest.update(parts[0], parts[1], body, asked, new MockHttpServletResponse()); }
	}

	private static long confirmations() {
		return ((Number) query("select count(*) from encounter e join encounter_type t on t.encounter_type_id = e.encounter_type where t.uuid = '"
		        + ContentUuids.get("var.encountertype.critical-result-seen.uuid") + "'").get(0)).longValue();
	}

	private static void property(String name, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(name, value));
		Context.flushSession();
	}

	private static Concept concept(Concept concept, String name, String datatype) {
		if (name != null) { concept.setUuid(ContentUuids.get("var.concept." + name + ".uuid")); }
		concept.addName(new ConceptName("QA " + UUID.randomUUID(), Context.getLocale()));
		concept.addDescription(new ConceptDescription("QA", Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName(datatype));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Test"));
		return Context.getConceptService().saveConcept(concept);
	}

	private static void set(String name, Object value) throws Exception {
		Field field = CriticalResults.class.getDeclaredField(name);
		field.setAccessible(true);
		field.set(null, value);
	}

	private static List<?> query(String sql) {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createNativeQuery(sql).list();
	}

	private static void sql(String sql) {
		Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().createNativeQuery(sql).executeUpdate();
	}
}
