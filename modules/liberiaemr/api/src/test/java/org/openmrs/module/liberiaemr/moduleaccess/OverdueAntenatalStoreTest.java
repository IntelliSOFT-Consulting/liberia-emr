package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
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
import org.openmrs.PatientProgram;
import org.openmrs.Person;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Program;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.antenatal.OverdueAntenatalStore;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/** The overdue antenatal contacts list (LE-671) in the database, for users holding the privileges in the real role CSV. */
public class OverdueAntenatalStoreTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String FACILITY = "liberiaemr.facility.locationUuid";
	private static final String RETURN_DATE = "concept.ciel.return-visit-date";
	private static final String REBOOKED = "concept.mch.followup-result-rebooked";
	private static final String HANDED_OVER = "concept.mch.followup-result-handed-over";
	private static final String TRY_AGAIN = "concept.mch.followup-result-try-again";
	private static final String LOST = "concept.national.lost-to-follow-up";
	/** The roles that write the antenatal forms. */
	private static final Set<String> ANTENATAL_ROLES = new HashSet<>(Arrays.asList("Nurse", "Midwife", "Physician Assistant",
	        "Systems Administrator", "Facility in-charge"));
	private OverdueAntenatalStore store;
	private Map<String, String[]> rows;
	private final Map<String, EncounterType> types = new HashMap<>();
	private final Map<String, Form> forms = new HashMap<>();
	private Location facility;
	private Location ward;
	private Location elsewhere;
	private Program anc;

	@Before public void content() throws Exception {
		ModuleAccessInstaller.install();
		store = Context.getRegisteredComponent("liberiaemr.OverdueAntenatalStore", OverdueAntenatalStore.class);
		rows = ModuleEntitlementsTest.roles();
		// OpenMRS core seeds Authenticated with it; the test dataset does not.
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		Context.getUserService().saveRole(authenticated);
		for (String key : new String[] { "anc-initial", "anc-followup", "consultation", "labor-delivery", "delivery",
		        "labour-admission", "mch-pnc", "anc-followup-attempt" }) {
			EncounterType type = new EncounterType("Test " + key, key);
			type.setUuid(uuid("encountertype." + key));
			types.put(key, type);
		}
		// As in encountertypes-anc-followup-attempt-mch.csv.
		types.get("anc-followup-attempt").setViewPrivilege(privilege("Manage ANC"));
		types.get("anc-followup-attempt").setEditPrivilege(privilege("Manage ANC"));
		for (String key : types.keySet()) { types.put(key, Context.getEncounterService().saveEncounterType(types.get(key))); }
		addForm("anc-initial", "anc-initial");
		addForm("anc-followup", "anc-followup");
		addForm("anc-national", "consultation");
		addForm("pnc-national", "consultation");
		addForm("opd-consultation", "consultation");
		addForm("third-stage-of-labor-and-delivery", "labor-delivery");
		addForm("partograph", "labor-delivery");
		addForm("anc-followup-attempt", "anc-followup-attempt");
		Form attempt = forms.get("anc-followup-attempt");
		attempt.setPublished(true);
		Context.getFormService().saveForm(attempt);
		facility = location("Test facility", null);
		ward = location("Test ward", facility);
		elsewhere = location("Another facility", null);
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(FACILITY, facility.getUuid()));
		for (String date : new String[] { RETURN_DATE, "concept.national.scheduled-date-for-next-anc-visit" }) { concept(date, "Date"); }
		for (String question : new String[] { "method", "reached", "result" }) { concept("concept.mch.followup-" + question, "Coded"); }
		for (String answer : new String[] { "concept.mch.followup-method-phone", "concept.ciel.yes", "concept.ciel.no", REBOOKED,
		        HANDED_OVER, TRY_AGAIN, LOST, "concept.mch.anc-transferred-out", "concept.mch.followup-result-delivered",
		        "concept.mch.followup-result-pregnancy-loss", "concept.ciel.deceased" }) { concept(answer, "N/A"); }
		anc = new Program("Antenatal Care");
		anc.setUuid(uuid("program.anc"));
		anc.setDescription("Antenatal care");
		anc.setConcept(stored(LOST));
		anc = Context.getProgramWorkflowService().saveProgram(anc);
		Context.flushSession();
	}

	// --- on the list ------------------------------------------------------------------------------

	@Test public void aRowHoldsWhatTheListShowsAndNoClinicalAnswer() {
		contact(7, 40, 12);
		PersonAttributeType type = new PersonAttributeType();
		type.setName("Test telephone");
		type.setDescription("Test telephone");
		type.setFormat("java.lang.String");
		type.setUuid(uuid("personattributetypes.telephone-number"));
		Context.getPersonService().savePersonAttributeType(type);
		Patient patient = Context.getPatientService().getPatient(7);
		patient.addAttribute(new PersonAttribute(type, "0770000000"));
		Context.getPatientService().savePatient(patient);
		attempt(7, 3, HANDED_OVER, null);
		Map<String, Object> row = only();
		assertEquals(patient.getUuid(), row.get("patientUuid"));
		assertEquals(patient.getPersonName().getFullName(), row.get("name"));
		assertEquals(patient.getPatientIdentifier().getIdentifier(), row.get("identifier"));
		assertEquals("0770000000", row.get("phone"));
		assertEquals(LocalDate.now().minusDays(12).toString(), row.get("dueDate"));
		assertEquals(12L, row.get("daysOverdue"));
		assertEquals(LocalDate.now().minusDays(40).toString(), row.get("lastContactDate"));
		assertEquals(1, row.get("attempts"));
		Map<?, ?> last = (Map<?, ?>) row.get("lastAttempt");
		assertEquals(LocalDate.now().minusDays(3).toString(), last.get("date"));
		assertEquals("PHONE", last.get("method"));
		assertEquals(false, last.get("reached"));
		assertEquals("HANDED_OVER", last.get("result"));
		assertEquals(4, last.size());
		assertEquals(new HashSet<>(Arrays.asList("patientUuid", "name", "identifier", "phone", "dueDate", "daysOverdue",
		    "lastContactDate", "attempts", "lastAttempt")), row.keySet());
	}

	@Test public void overdueStartsTheDayAfterTheReturnDate() {
		contact(7, 30, 0);
		assertEquals("due today", 0, total());
		contact(8, 30, 1);
		assertEquals(1L, only().get("daysOverdue"));
		contact(2, 30, -5);
		assertEquals("due later", 1, total());
	}

	@Test public void theReturnDateOfTheOldAntenatalFormCounts() {
		encounter(7, "consultation", "anc-national", 40, "concept.national.scheduled-date-for-next-anc-visit", 9);
		assertEquals(9L, only().get("daysOverdue"));
	}

	@Test public void aContactWithoutAReturnDateIsCountedAndNotGuessed() {
		encounter(7, "anc-initial", "anc-initial", 60, null, 0);
		Map<String, Object> result = store.list(true, 0, 10);
		assertEquals(0L, result.get("totalCount"));
		assertEquals(1L, result.get("withoutDate"));
	}

	@Test public void sortsByDaysOverdueAndPages() {
		contact(2, 60, 5);
		contact(7, 60, 30);
		contact(8, 60, 1);
		assertEquals(Arrays.asList(30L, 5L, 1L), days(true, 0, 10));
		assertEquals(Arrays.asList(1L, 5L, 30L), days(false, 0, 10));
		assertEquals(Collections.singletonList(1L), days(true, 2, 2));
		assertEquals(Collections.emptyList(), days(true, 4, 2));
		assertEquals("the total is of all pages", 3L, store.list(true, 4, 2).get("totalCount"));
	}

	@Test public void thePageIsToldWhichFormToOpen() {
		Map<?, ?> form = (Map<?, ?>) store.list(true, 0, 10).get("attemptForm");
		assertEquals(uuid("form.anc-followup-attempt"), form.get("uuid"));
		Context.getFormService().retireForm(forms.get("anc-followup-attempt"), "test");
		Context.flushSession();
		assertNull(store.list(true, 0, 10).get("attemptForm"));
	}

	// --- off the list -----------------------------------------------------------------------------

	@Test public void aLaterContactTakesHerOffAndItsOwnDateCountsNext() {
		contact(7, 60, 30);
		Encounter later = encounter(7, "anc-followup", "anc-followup", 20, RETURN_DATE, -8);
		assertEquals(0, total());
		Context.getEncounterService().voidEncounter(later, "entered in error");
		Context.flushSession();
		assertEquals("a voided contact never happened", 30L, only().get("daysOverdue"));
		encounter(7, "anc-followup", "anc-followup", 25, RETURN_DATE, 4);
		assertEquals("one row, from the later contact", 4L, only().get("daysOverdue"));
	}

	@Test public void labourDeliveryAndPostnatalRecordsTakeHerOff() {
		String[][] records = { { "labor-delivery", "partograph" }, { "labor-delivery", "third-stage-of-labor-and-delivery" },
		        { "labour-admission", null }, { "delivery", null }, { "mch-pnc", null }, { "consultation", "pnc-national" } };
		contact(7, 60, 30);
		for (String[] record : records) {
			Encounter after = encounter(7, record[0], record[1], 10, null, 0);
			assertEquals(record[0], 0, total());
			Context.getEncounterService().voidEncounter(after, "entered in error");
			Context.flushSession();
			assertEquals(record[0] + " voided", 1, total());
		}
		encounter(7, "consultation", "opd-consultation", 10, null, 0);
		assertEquals("a general consultation is not an antenatal contact", 1, total());
	}

	@Test public void labourOnTheDayOfTheContactTakesHerOff() {
		contact(7, 60, 30);
		Encounter labour = encounter(7, "labor-delivery", "third-stage-of-labor-and-delivery", 60, null, 0);
		// A date without a time is saved as midnight, before the contact.
		Calendar midnight = Calendar.getInstance();
		midnight.setTime(labour.getEncounterDatetime());
		midnight.set(Calendar.HOUR_OF_DAY, 0);
		midnight.set(Calendar.MINUTE, 0);
		midnight.set(Calendar.SECOND, 0);
		midnight.set(Calendar.MILLISECOND, 0);
		labour.setEncounterDatetime(midnight.getTime());
		Context.getEncounterService().saveEncounter(labour);
		Context.flushSession();
		assertEquals(0, total());
	}

	/** Twins are two babies in one Third Stage record of the mother. Her pregnancy ends once. */
	@Test public void twinsEndOnePregnancyAndTheBabiesRecordsDoNotCount() {
		contact(7, 60, 30);
		encounter(8, "mch-pnc", null, 5, null, 0);
		assertEquals("a postnatal record on a baby's own chart", 1, total());
		encounter(7, "labor-delivery", "third-stage-of-labor-and-delivery", 5, null, 0);
		encounter(7, "labor-delivery", "third-stage-of-labor-and-delivery", 5, null, 0);
		assertEquals(0, total());
	}

	@Test public void aSecondPregnancyStartsAgain() {
		contact(7, 500, 470);
		encounter(7, "labor-delivery", "third-stage-of-labor-and-delivery", 300, null, 0);
		encounter(7, "mch-pnc", null, 294, null, 0);
		enrol(7, 500, 300);
		assertEquals(0, total());
		enrol(7, 50, null);
		contact(7, 50, 6);
		assertEquals(6L, only().get("daysOverdue"));
	}

	@Test public void completingTheProgrammeTakesHerOff() {
		contact(7, 60, 30);
		PatientProgram enrolment = enrol(7, 60, null);
		assertEquals(1, total());
		enrolment.setDateCompleted(daysAgo(2));
		Context.getProgramWorkflowService().savePatientProgram(enrolment);
		Context.flushSession();
		assertEquals(0, total());
	}

	@Test public void anOlderCompletedEnrolmentDoesNotTakeHerOff() {
		enrol(7, 400, 200);
		contact(7, 60, 30);
		assertEquals(1, total());
	}

	@Test public void twoOpenEnrolmentsAreOneRowAndBothMustBeCompleted() {
		contact(7, 60, 30);
		PatientProgram first = enrol(7, 60, null);
		// Core refuses an overlapping enrolment. A merge or a sync can still leave two.
		PatientProgram second = enrol(7, 300, 200);
		Context.getAdministrationService().executeSQL(
		    "UPDATE patient_program SET date_completed = NULL WHERE patient_program_id = " + second.getPatientProgramId(), false);
		assertEquals(1, total());
		complete(first);
		assertEquals("a duplicate was closed", 1, total());
		complete(second);
		assertEquals(0, total());
	}

	@Test public void aWomanWhoDiedOrWhoseRecordIsVoidedIsLeftOut() {
		contact(7, 60, 30);
		contact(8, 60, 30);
		assertEquals(2, total());
		Context.getAdministrationService().executeSQL("UPDATE patient SET voided = 1 WHERE patient_id = 8", false);
		assertEquals(1, total());
		Person person = Context.getPersonService().getPerson(7);
		person.setDead(true);
		person.setCauseOfDeath(stored(LOST));
		Context.getPersonService().savePerson(person);
		Context.flushSession();
		assertEquals(0, total());
	}

	@Test public void mergingMovesHerToTheRecordThatIsKept() throws Exception {
		contact(7, 60, 30);
		Patient kept = Context.getPatientService().getPatient(8);
		Context.getPatientService().mergePatients(kept, Context.getPatientService().getPatient(7));
		Context.flushSession();
		assertEquals(kept.getUuid(), only().get("patientUuid"));
	}

	@Test public void onlyThisFacilityAndAWomanWhoMovedLeaves() {
		contact(7, 60, 30).setLocation(null);
		Context.flushSession();
		assertEquals("recorded here without a location", 1, total());
		Encounter there = encounter(8, "anc-initial", "anc-initial", 60, RETURN_DATE, 20);
		there.setLocation(elsewhere);
		Context.flushSession();
		assertEquals("another facility's woman", 1, total());
		Encounter moved = encounter(7, "anc-followup", "anc-followup", 20, RETURN_DATE, 2);
		moved.setLocation(elsewhere);
		Context.flushSession();
		assertEquals("her last contact was at another facility", 0, total());
	}

	// --- follow-up attempts -----------------------------------------------------------------------

	@Test public void everyClosingResultTakesHerOffAndRemovingItBringsHerBack() {
		contact(7, 60, 30);
		for (String result : new String[] { LOST, "concept.mch.anc-transferred-out", "concept.mch.followup-result-delivered",
		        "concept.mch.followup-result-pregnancy-loss", "concept.ciel.deceased" }) {
			Encounter attempt = attempt(7, 5, result, null);
			assertEquals(result, 0, total());
			Context.getEncounterService().voidEncounter(attempt, "entered in error");
			Context.flushSession();
			assertEquals(result, 1, total());
			assertNull(only().get("lastAttempt"));
		}
	}

	@Test public void anAttemptWithoutAnOutcomeKeepsHerOnTheListAndTheLastOneIsShown() {
		contact(7, 60, 30);
		attempt(7, 5, HANDED_OVER, null);
		attempt(7, 9, TRY_AGAIN, null);
		assertEquals("by its date, not by when it was entered", "HANDED_OVER", lastResult());
		assertEquals(2, only().get("attempts"));
		attempt(7, 5, TRY_AGAIN, null);
		assertEquals("on one day, the one entered last", "TRY_AGAIN", lastResult());
	}

	@Test public void anAgreedDateReplacesTheReturnDateUntilItPassesToo() {
		contact(7, 60, 30);
		Encounter attempt = attempt(7, 20, REBOOKED, -3);
		assertEquals("the new date is still to come", 0, total());
		Context.getEncounterService().voidEncounter(attempt, "entered in error");
		attempt(7, 20, REBOOKED, 4);
		assertEquals(4L, only().get("daysOverdue"));
		attempt(7, 1, TRY_AGAIN, null);
		assertEquals("a later attempt does not bring the old date back", 4L, only().get("daysOverdue"));
	}

	@Test public void aWomanFoundAfterBeingLostIsFollowedAgain() {
		contact(7, 60, 30);
		attempt(7, 20, LOST, null);
		assertEquals(0, total());
		attempt(7, 10, REBOOKED, 2);
		assertEquals(2L, only().get("daysOverdue"));
	}

	@Test public void attemptsBeforeTheLastContactAreHistory() {
		contact(7, 90, 60);
		attempt(7, 40, LOST, null);
		encounter(7, "anc-followup", "anc-followup", 40, RETURN_DATE, 10);
		Map<String, Object> row = only();
		assertEquals("she came back on the day she was given up", 10L, row.get("daysOverdue"));
		assertEquals(0, row.get("attempts"));
		assertNull(row.get("lastAttempt"));
	}

	// --- who --------------------------------------------------------------------------------------

	/** Every role in the file, against what the services let the same user open. */
	@Test public void aRoleGetsTheListExactlyWhenItMayOpenTheContactAndTheAttempt() throws Exception {
		Encounter contact = contact(7, 60, 30);
		Encounter attempt = attempt(7, 5, TRY_AGAIN, null);
		Integer date = contact.getAllObs().iterator().next().getObsId();
		Integer result = attempt.getAllObs().iterator().next().getObsId();
		Set<String> readers = new HashSet<>();
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) { continue; }
			as(role);
			boolean opens = opens(contact.getEncounterId(), date) && opens(attempt.getEncounterId(), result);
			assertEquals(role, opens, lists());
			if (opens) { readers.add(role); }
			Context.authenticate("admin", "test");
		}
		assertTrue(readers.containsAll(ANTENATAL_ROLES));
		for (String role : new String[] { "Clinician", "Registrar", "Lab Technician", "Pharmacist", "Finance", "Records Officer" }) {
			assertFalse(role, readers.contains(role));
		}
	}

	@Test public void aGenericPrivilegeDoesNotOpenTheListToARefusedRole() throws Exception {
		contact(7, 60, 30);
		as("Pharmacist", PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.GET_OBS, PrivilegeConstants.GET_PATIENTS);
		assertFalse(lists());
	}

	/** A Physician Assistant may not read postnatal records. They still end the follow-up. */
	@Test public void aRecordTheReaderMayNotOpenStillTakesHerOff() throws Exception {
		contact(7, 60, 30);
		contact(8, 60, 30);
		encounter(7, "consultation", "pnc-national", 5, null, 0);
		as("Physician Assistant");
		assertEquals(1, total());
	}

	@Test public void aServerThatDoesNotKnowItsFacilityListsNothing() {
		contact(7, 60, 30);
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

	/** routes.json cannot ask the server, so the menu names the privilege of the module that owns the forms. */
	@Test public void theMenuEntryNamesTheOwningModulesPrivilege() throws Exception {
		Path routes = Paths.get("../../../packages/esm-liberia-reports-app/src/routes.json");
		if (!Files.exists(routes)) { routes = Paths.get("packages/esm-liberia-reports-app/src/routes.json"); }
		Assume.assumeTrue("the backend image builds this module alone", Files.exists(routes));
		String text = new String(Files.readAllBytes(routes), StandardCharsets.UTF_8);
		Matcher named = Pattern.compile("\"name\": \"overdue-antenatal-dashboard(?:-link)?\"[^}]*?\"privileges\": \\[([^\\]]*)\\]")
		        .matcher(text);
		List<String> found = new ArrayList<>();
		while (named.find()) { found.add(named.group(1).replace("\"", "").trim()); }
		String type = uuid("encountertype.anc-followup-attempt");
		String owner = String.join(", ", new ModuleRecordClassifier()
		        .assessEncounterIdentity(uuid("form.anc-followup-attempt"), type, type).module.readPrivileges());
		assertEquals(Arrays.asList(owner, owner), found);
	}

	// --- helpers ----------------------------------------------------------------------------------

	private long total() { return (Long) store.list(true, 0, 10).get("totalCount"); }

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> page(boolean descending, int start, int limit) {
		return (List<Map<String, Object>>) store.list(descending, start, limit).get("results");
	}

	private Map<String, Object> only() {
		List<Map<String, Object>> page = page(true, 0, 10);
		assertEquals(1, page.size());
		return page.get(0);
	}

	private Object lastResult() { return ((Map<?, ?>) only().get("lastAttempt")).get("result"); }

	private List<Object> days(boolean descending, int start, int limit) {
		List<Object> days = new ArrayList<>();
		for (Map<String, Object> row : page(descending, start, limit)) { days.add(row.get("daysOverdue")); }
		return days;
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
			        && Context.getPatientService().getPatient(7) != null;
		}
		catch (APIException refused) { return false; }
	}

	private static Date daysAgo(int days) {
		Calendar date = Calendar.getInstance();
		date.add(Calendar.DAY_OF_MONTH, -days);
		return date.getTime();
	}

	/** An antenatal contact with a return date, both in days before today. */
	private Encounter contact(int patientId, int daysAgo, int dueDaysAgo) {
		return encounter(patientId, "anc-initial", "anc-initial", daysAgo, RETURN_DATE, dueDaysAgo);
	}

	private Encounter encounter(int patientId, String type, String form, int daysAgo, String dateQuestion, int answerDaysAgo) {
		Encounter encounter = new Encounter();
		encounter.setPatient(Context.getPatientService().getPatient(patientId));
		encounter.setEncounterType(types.get(type));
		encounter.setForm(form == null ? null : forms.get(form));
		encounter.setEncounterDatetime(daysAgo(daysAgo));
		encounter.setLocation(ward);
		if (dateQuestion != null) { answer(encounter, dateQuestion).setValueDatetime(daysAgo(answerDaysAgo)); }
		encounter = Context.getEncounterService().saveEncounter(encounter);
		Context.flushSession();
		return encounter;
	}

	private Encounter attempt(int patientId, int daysAgo, String result, Integer newDateDaysAgo) {
		Encounter attempt = new Encounter();
		attempt.setPatient(Context.getPatientService().getPatient(patientId));
		attempt.setEncounterType(types.get("anc-followup-attempt"));
		attempt.setForm(forms.get("anc-followup-attempt"));
		attempt.setEncounterDatetime(daysAgo(daysAgo));
		attempt.setLocation(ward);
		answer(attempt, "concept.mch.followup-method").setValueCoded(stored("concept.mch.followup-method-phone"));
		answer(attempt, "concept.mch.followup-reached").setValueCoded(
		    stored(newDateDaysAgo == null ? "concept.ciel.no" : "concept.ciel.yes"));
		answer(attempt, "concept.mch.followup-result").setValueCoded(stored(result));
		if (newDateDaysAgo != null) { answer(attempt, RETURN_DATE).setValueDatetime(daysAgo(newDateDaysAgo)); }
		attempt = Context.getEncounterService().saveEncounter(attempt);
		Context.flushSession();
		return attempt;
	}

	private static Obs answer(Encounter encounter, String question) {
		Obs obs = new Obs(encounter.getPatient(), stored(question), encounter.getEncounterDatetime(), encounter.getLocation());
		encounter.addObs(obs);
		return obs;
	}

	private PatientProgram enrol(int patientId, int enrolledDaysAgo, Integer completedDaysAgo) {
		PatientProgram enrolment = new PatientProgram();
		enrolment.setPatient(Context.getPatientService().getPatient(patientId));
		enrolment.setProgram(anc);
		enrolment.setDateEnrolled(daysAgo(enrolledDaysAgo));
		if (completedDaysAgo != null) { enrolment.setDateCompleted(daysAgo(completedDaysAgo)); }
		enrolment = Context.getProgramWorkflowService().savePatientProgram(enrolment);
		Context.flushSession();
		return enrolment;
	}

	private static void complete(PatientProgram enrolment) {
		Context.getAdministrationService().executeSQL("UPDATE patient_program SET date_completed = CURRENT_TIMESTAMP"
		        + " WHERE patient_program_id = " + enrolment.getPatientProgramId(), false);
	}

	private void addForm(String key, String type) { forms.put(key, form("Test " + key, uuid("form." + key), types.get(type))); }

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

	private static Form form(String name, String uuid, EncounterType type) {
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
		String username = "overdue-user-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Overdue", null, "Reader"));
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
