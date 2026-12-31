package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Concept;
import org.openmrs.ConceptDescription;
import org.openmrs.ConceptName;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Form;
import org.openmrs.GlobalProperty;
import org.openmrs.Location;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.referral.OpenReferralStore;
import org.openmrs.module.liberiaemr.referral.OpenReferralStore.Sort;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/** The open referrals list (LE-667) in the database, for users holding the privileges in the real role CSV. */
public class OpenReferralStoreTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String FACILITY = "liberiaemr.facility.locationUuid";
	private static final List<String> MATRIX_READERS = Arrays.asList("Nurse", "Physician Assistant", "Systems Administrator",
	        "Facility in-charge");
	private OpenReferralStore store;
	private Map<String, String[]> rows;
	private EncounterType type;
	private Form form;
	private Location facility;
	private Location ward;
	private Location elsewhere;
	private Concept outcome;
	private Concept closed;

	@Before public void content() throws Exception {
		ModuleAccessInstaller.install();
		store = Context.getRegisteredComponent("liberiaemr.OpenReferralStore", OpenReferralStore.class);
		rows = ModuleEntitlementsTest.roles();
		// OpenMRS core seeds Authenticated with it; the test dataset does not.
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		type = new EncounterType("Referral", "Referral to another facility");
		type.setUuid(uuid("encountertype.referral"));
		type = Context.getEncounterService().saveEncounterType(type);
		form = form("Referral", uuid("form.referral"));
		facility = location("Test facility", null);
		ward = location("Test ward", facility);
		elsewhere = location("Another facility", null);
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(FACILITY, facility.getUuid()));
		concept("concept.national.referral-urgency", "Coded");
		concept("concept.national.queue-routine", "N/A");
		concept("concept.ciel.queue-emergency", "N/A");
		concept("concept.national.referral-receiving-facility", "Text");
		outcome = concept("concept.national.referral-outcome", "Text");
		closed = concept("concept.national.referral-closed-date", "Date");
		Context.flushSession();
	}

	@Test public void aRowHoldsWhatTheListShowsAndNoClinicalText() {
		Encounter referral = referral(2, 5, "emergency", "Test Hospital");
		Map<String, Object> row = only();
		assertEquals(referral.getUuid(), row.get("encounterUuid"));
		Patient patient = Context.getPatientService().getPatient(2);
		assertEquals(patient.getUuid(), row.get("patientUuid"));
		PersonName name = patient.getPersonName();
		assertEquals(name.getGivenName() + " " + name.getMiddleName() + " " + name.getFamilyName(), row.get("name"));
		assertEquals(patient.getPatientIdentifier().getIdentifier(), row.get("identifier"));
		assertEquals("EMERGENCY", row.get("urgency"));
		assertEquals("Test Hospital", row.get("destination"));
		assertEquals(5L, row.get("daysOpen"));
		assertEquals(false, row.get("deceased"));
		assertEquals(new HashSet<>(Arrays.asList("encounterUuid", "patientUuid", "name", "identifier", "deceased",
		    "referralDate", "daysOpen", "urgency", "destination")), row.keySet());
	}

	@Test public void feedbackClosesItAndRemovingEitherAnswerOpensItAgain() {
		Encounter referral = referral(2, 5, "routine", "Test Hospital");
		Obs result = answer(referral, outcome);
		result.setValueText("Seen and sent home");
		save(referral, result);
		assertEquals("an outcome alone does not close it", 1, total());
		Obs date = answer(referral, closed);
		date.setValueDatetime(new Date());
		save(referral, date);
		assertEquals("closed", 0, total());
		Context.getObsService().voidObs(date, "entered in error");
		Context.flushSession();
		assertEquals("closing date removed", 1, total());
		Context.getObsService().unvoidObs(date);
		Context.getObsService().voidObs(result, "entered in error");
		Context.flushSession();
		assertEquals("outcome removed", 1, total());
	}

	@Test public void twoOpenReferralsAreTwoRowsAndClosingOneLeavesTheOther() {
		Encounter first = referral(2, 9, "routine", "First Hospital");
		Encounter second = referral(2, 1, "emergency", "Second Hospital");
		assertEquals(Arrays.asList(first.getUuid(), second.getUuid()), listed(Sort.DAYS_OPEN, true, 0, 10));
		close(first);
		assertEquals(Collections.singletonList(second.getUuid()), listed(Sort.DAYS_OPEN, true, 0, 10));
	}

	@Test public void sortsByDaysOpenAndByUrgencyAndPages() {
		String routineOld = referral(2, 30, "routine", "A").getUuid();
		String emergencyNew = referral(7, 1, "emergency", "B").getUuid();
		String emergencyOld = referral(2, 10, "emergency", "C").getUuid();
		String unknown = referral(7, 20, null, null).getUuid();
		assertEquals(Arrays.asList(routineOld, unknown, emergencyOld, emergencyNew), listed(Sort.DAYS_OPEN, true, 0, 10));
		assertEquals(Arrays.asList(emergencyNew, emergencyOld, unknown, routineOld), listed(Sort.DAYS_OPEN, false, 0, 10));
		assertEquals(Arrays.asList(emergencyOld, emergencyNew, routineOld, unknown), listed(Sort.URGENCY, true, 0, 10));
		assertEquals(Arrays.asList(unknown, routineOld, emergencyOld, emergencyNew), listed(Sort.URGENCY, false, 0, 10));
		assertEquals(Arrays.asList(emergencyOld, emergencyNew), listed(Sort.DAYS_OPEN, true, 2, 2));
		assertEquals(Collections.emptyList(), listed(Sort.DAYS_OPEN, true, 4, 2));
		assertEquals("the total is of all pages", 4L, store.list(Sort.DAYS_OPEN, true, 4, 2).get("totalCount"));
	}

	@Test public void aVoidedReferralLeavesTheListAndAVoidedClientDoesToo() {
		Encounter referral = referral(2, 3, "routine", "Test Hospital");
		referral(7, 3, "routine", "Test Hospital");
		assertEquals(2, total());
		Context.getEncounterService().voidEncounter(referral, "entered in error");
		Context.flushSession();
		assertEquals(1, total());
		Context.getPatientService().voidPatient(Context.getPatientService().getPatient(7), "entered in error");
		Context.flushSession();
		assertEquals(0, total());
	}

	/** voidPatient voids the encounters too. A row can still arrive with only the client voided. */
	@Test public void aClientVoidedWithoutTheReferralIsLeftOut() {
		referral(7, 3, "routine", "Test Hospital");
		Context.getAdministrationService().executeSQL("UPDATE patient SET voided = 1 WHERE patient_id = 7", false);
		assertEquals(0, total());
	}

	@Test public void mergingMovesTheReferralToTheRecordThatIsKept() throws Exception {
		referral(7, 3, "routine", "Test Hospital");
		Patient kept = Context.getPatientService().getPatient(8);
		Context.getPatientService().mergePatients(kept, Context.getPatientService().getPatient(7));
		Context.flushSession();
		assertEquals(kept.getUuid(), only().get("patientUuid"));
	}

	@Test public void aClientWhoDiedStaysUntilTheReferralIsClosedAndIsMarked() {
		Encounter referral = referral(2, 3, "routine", "Test Hospital");
		Person person = Context.getPersonService().getPerson(2);
		person.setDead(true);
		person.setCauseOfDeath(outcome);
		Context.getPersonService().savePerson(person);
		Context.flushSession();
		assertEquals(true, only().get("deceased"));
		close(referral);
		assertEquals(0, total());
	}

	@Test public void onlyThisFacilityAndItsOwnLocations() {
		Encounter here = referral(2, 3, "routine", "Test Hospital");
		here.setLocation(facility);
		Encounter unplaced = referral(2, 2, "routine", "Test Hospital");
		unplaced.setLocation(null);
		Encounter other = referral(7, 1, "routine", "Test Hospital");
		other.setLocation(elsewhere);
		Context.flushSession();
		assertEquals(Arrays.asList(here.getUuid(), unplaced.getUuid()), listed(Sort.DAYS_OPEN, true, 0, 10));
	}

	@Test public void aServerThatDoesNotKnowItsFacilityListsNothing() {
		for (String value : new String[] { "", "no-such-location" }) {
			Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(FACILITY, value));
			Context.flushSession();
			try {
				total();
				fail("listed with '" + value + "'");
			}
			catch (FacilityList.UnknownFacilityException expected) { /* fails closed */ }
		}
	}

	/** Every role in the file, against what the services let the same user open. */
	@Test public void aRoleGetsTheListExactlyWhenItCanOpenTheReferral() throws Exception {
		Encounter referral = referral(2, 3, "routine", "Test Hospital");
		Integer obsId = referral.getAllObs().iterator().next().getObsId();
		Set<String> readers = new HashSet<>();
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) { continue; }
			as(role);
			boolean opens = opens(referral.getEncounterId(), obsId);
			assertEquals(role, opens, lists());
			if (opens) { readers.add(role); }
			Context.authenticate("admin", "test");
		}
		assertTrue(readers.containsAll(MATRIX_READERS));
		assertTrue("ordinary OpenMRS checks", readers.contains("Clinician"));
		for (String role : new String[] { "Midwife", "Registrar", "Lab Technician", "Pharmacist", "Finance", "Records Officer" }) {
			assertFalse(role, readers.contains(role));
		}
	}

	@Test public void aGenericPrivilegeDoesNotOpenTheListToARefusedRole() throws Exception {
		referral(2, 3, "routine", "Test Hospital");
		as("Midwife", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_PATIENTS);
		try {
			total();
			fail("a midwife was not refused");
		}
		catch (APIAuthenticationException expected) { /* refused, not an empty list */ }
	}

	@Test public void theEncounterTypesViewPrivilegeIsHonoured() throws Exception {
		referral(2, 3, "routine", "Test Hospital");
		type.setViewPrivilege(privilege("View test referrals"));
		Context.getEncounterService().saveEncounterType(type);
		Context.flushSession();
		as("Nurse");
		assertFalse("matrix role without it", lists());
		Context.authenticate("admin", "test");
		as("Clinician");
		assertFalse("other role without it", lists());
		Context.authenticate("admin", "test");
		as("Physician Assistant", "View test referrals");
		assertTrue("with it", lists());
	}

	/** The guard cannot place a Referral encounter that carries another form, so neither does the list. */
	@Test public void aReferralWithAnUnknownFormIsLeftOutForAMatrixRole() throws Exception {
		Encounter known = referral(2, 3, "routine", "Test Hospital");
		Encounter formless = referral(2, 2, "routine", "Test Hospital");
		formless.setForm(null);
		Encounter unknown = referral(2, 1, "routine", "Test Hospital");
		unknown.setForm(form("Another form", "5a3b8a53-6a0f-4b0f-9f0e-0c9a4a1d7e11"));
		Context.flushSession();
		as("Nurse");
		assertEquals(Arrays.asList(known.getUuid(), formless.getUuid()), listed(Sort.DAYS_OPEN, true, 0, 10));
		assertFalse(opens(unknown.getEncounterId(), null));
	}

	@Test public void anEncounterOfAnotherTypeIsNotListed() {
		Encounter other = referral(2, 3, "routine", "Test Hospital");
		other.setEncounterType(Context.getEncounterService().getEncounterType(1));
		Context.flushSession();
		assertEquals(0, total());
	}

	/** routes.json cannot ask the server, so the menu names the privilege of the module that owns the form. */
	@Test public void theMenuEntryNamesTheOwningModulesPrivilege() throws Exception {
		Path routes = Paths.get("../../../packages/esm-liberia-reports-app/src/routes.json");
		if (!Files.exists(routes)) { routes = Paths.get("packages/esm-liberia-reports-app/src/routes.json"); }
		Assume.assumeTrue("the backend image builds this module alone", Files.exists(routes));
		String text = new String(Files.readAllBytes(routes), StandardCharsets.UTF_8);
		Matcher named = Pattern.compile("\"name\": \"open-referrals-dashboard(?:-link)?\"[^}]*?\"privileges\": \\[([^\\]]*)\\]")
		        .matcher(text);
		List<String> found = new ArrayList<>();
		while (named.find()) { found.add(named.group(1).replace("\"", "").trim()); }
		String owner = String.join(", ", new ModuleRecordClassifier()
		        .assessEncounterIdentity(form.getUuid(), type.getUuid(), type.getUuid()).module.readPrivileges());
		assertEquals(Arrays.asList(owner, owner), found);
	}

	// --- helpers ----------------------------------------------------------------------------------

	private long total() { return (Long) store.list(Sort.DAYS_OPEN, true, 0, 10).get("totalCount"); }

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> page(Sort sort, boolean descending, int start, int limit) {
		return (List<Map<String, Object>>) store.list(sort, descending, start, limit).get("results");
	}

	private Map<String, Object> only() {
		List<Map<String, Object>> page = page(Sort.DAYS_OPEN, true, 0, 10);
		assertEquals(1, page.size());
		return page.get(0);
	}

	private List<String> listed(Sort sort, boolean descending, int start, int limit) {
		List<String> uuids = new ArrayList<>();
		for (Map<String, Object> row : page(sort, descending, start, limit)) { uuids.add((String) row.get("encounterUuid")); }
		return uuids;
	}

	private boolean lists() {
		try { return total() > 0; }
		catch (APIAuthenticationException refused) { return false; }
	}

	/** What the chart needs: the encounter, an answer in it, and the client. */
	private static boolean opens(Integer encounterId, Integer obsId) {
		try {
			return Context.getEncounterService().getEncounter(encounterId) != null
			        && (obsId == null || Context.getObsService().getObs(obsId) != null)
			        && Context.getPatientService().getPatient(2) != null;
		}
		catch (APIException refused) { return false; }
	}

	private Encounter referral(int patientId, int daysAgo, String urgency, String destination) {
		Calendar date = Calendar.getInstance();
		date.add(Calendar.DAY_OF_MONTH, -daysAgo);
		Encounter encounter = new Encounter();
		encounter.setPatient(Context.getPatientService().getPatient(patientId));
		encounter.setEncounterType(type);
		encounter.setForm(form);
		encounter.setEncounterDatetime(date.getTime());
		encounter.setLocation(ward);
		if (urgency != null) {
			Obs obs = answer(encounter, stored("concept.national.referral-urgency"));
			obs.setValueCoded(stored("emergency".equals(urgency) ? "concept.ciel.queue-emergency" : "concept.national.queue-routine"));
			encounter.addObs(obs);
		}
		if (destination != null) {
			Obs obs = answer(encounter, stored("concept.national.referral-receiving-facility"));
			obs.setValueText(destination);
			encounter.addObs(obs);
		}
		encounter = Context.getEncounterService().saveEncounter(encounter);
		Context.flushSession();
		return encounter;
	}

	private void close(Encounter referral) {
		Obs result = answer(referral, outcome);
		result.setValueText("Seen and sent home");
		save(referral, result);
		Obs date = answer(referral, closed);
		date.setValueDatetime(new Date());
		save(referral, date);
	}

	private static Obs answer(Encounter encounter, Concept question) {
		return new Obs(encounter.getPatient(), question, new Date(), encounter.getLocation());
	}

	private static void save(Encounter referral, Obs obs) {
		obs.setEncounter(referral);
		Context.getObsService().saveObs(obs, null);
		Context.flushSession();
	}

	private static String uuid(String key) { return ContentUuids.get("var." + key + ".uuid"); }

	private static Concept stored(String key) { return Context.getConceptService().getConceptByUuid(uuid(key)); }

	private static Concept concept(String key, String datatype) {
		Concept concept = new Concept();
		concept.setUuid(uuid(key));
		concept.addName(new ConceptName("Test " + key, Context.getLocale()));
		concept.addDescription(new ConceptDescription("Test " + key, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName(datatype));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		return Context.getConceptService().saveConcept(concept);
	}

	private Form form(String name, String uuid) {
		Form created = new Form();
		created.setName(name);
		created.setVersion("1.0");
		created.setEncounterType(type);
		created.setUuid(uuid);
		return Context.getFormService().saveForm(created);
	}

	private static Location location(String name, Location parent) {
		Location location = new Location();
		location.setName(name);
		location.setDescription(name);
		location.setParentLocation(parent);
		return Context.getLocationService().saveLocation(location);
	}

	/** Signs in a new user with this role's own privileges from roles-common.csv, and any extra ones. */
	private void as(String roleName, String... extra) throws Exception {
		Set<String> names = new HashSet<>(ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>()));
		names.addAll(Arrays.asList(extra));
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : names) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "referral-user-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Referral", null, "Reader"));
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
