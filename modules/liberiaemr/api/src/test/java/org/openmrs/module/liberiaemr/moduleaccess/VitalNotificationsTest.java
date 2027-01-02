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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.SessionFactory;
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
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.notification.VitalNotifications;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;

/** Birth and death notifications (LE-709) in the database, for users holding the privileges in the real role CSV. */
public class VitalNotificationsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final int PATIENT = 2;
	private static final String DELIVERY = "labor-delivery";
	private static final String THIRD_STAGE = "third-stage-of-labor-and-delivery";
	/** Any other answer. Only Live birth is in liberiaemr-uuids.properties. */
	private static final String NOT_LIVE = "deceased";
	private VitalNotifications notifications;
	private Map<String, String[]> rows;
	private Location ward;
	/** The answer to Date of birth on the next record. Null: not asked. */
	private Date born;

	@Before public void content() throws Exception {
		ModuleAccessInstaller.install();
		notifications = Context.getRegisteredComponent("liberiaemr.VitalNotifications", VitalNotifications.class);
		rows = ModuleEntitlementsTest.roles();
		// OpenMRS core seeds Authenticated with it; the test dataset does not.
		Role authenticated = Context.getUserService().getRole("Authenticated");
		authenticated.addPrivilege(privilege(PrivilegeConstants.GET_LOCATIONS));
		Context.getUserService().saveRole(authenticated);
		for (String type : new String[] { DELIVERY, "birth-record", "death-notification" }) { type(type); }
		form(THIRD_STAGE, DELIVERY);
		form("3-third-stage-of-labor-and-delivery.v1-2", DELIVERY);
		form("3-third-stage-of-labor-and-delivery.v1-3", DELIVERY);
		form("birth-record", "birth-record");
		form("death-notification", "death-notification");
		concept("concept.mch.baby-delivered", "N/A");
		concept("concept.ciel.birth-outcome", "Coded");
		concept("concept.ciel.liveborn", "N/A");
		concept("concept.ciel.deceased", "N/A");
		concept("concept.mch.birth-date-of-baby", "Date");
		concept("concept.national.notification-print", "N/A");
		for (String text : new String[] { "number", "source", "reprint-reason" }) { concept("concept.national.notification-" + text, "Text"); }
		ward = Context.getLocationService().getLocation(1);
		Context.flushSession();
	}

	@Test public void twinsAreTwoNotificationsAndAStillbirthIsNone() {
		Encounter birth = birth(THIRD_STAGE, "liveborn", NOT_LIVE, "liveborn");
		List<Map<String, Object>> listed = listed();
		assertEquals(2, listed.size());
		assertEquals(Arrays.<Object> asList(1, 3), Arrays.asList(listed.get(0).get("order"), listed.get(1).get("order")));
		assertEquals(3, listed.get(0).get("of"));
		assertNull("no number before the first print", listed.get(0).get("number"));
		String first = (String) print(listed.get(0), null).get("number");
		String second = (String) print(listed.get(1), null).get("number");
		assertTrue(first, first.startsWith("BN-"));
		assertNotEquals(first, second);
		for (Obs baby : babies(birth)) {
			if (!Arrays.asList(listed.get(0).get("record"), listed.get(1).get("record")).contains(baby.getUuid())) {
				try {
					notifications.print(birth.getUuid(), baby.getUuid(), null);
					fail("a stillbirth was printed");
				}
				catch (VitalNotifications.UnknownRecordException expected) { /* refused by the server too */ }
			}
		}
	}

	/** As a merge, a dose and an imaging result do. */
	@Test public void aPrintHoldsTheClient() {
		birth(THIRD_STAGE, "liveborn");
		Map<String, Object> record = listed().get(0);
		assertFalse(isHeld(PATIENT));
		print(record, null);
		assertTrue(isHeld(PATIENT));
	}

	/** Whether another connection would have to wait for this client. */
	private static boolean isHeld(int person) {
		return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession().doReturningWork(mine -> {
			try (Connection other = DriverManager.getConnection(mine.getMetaData().getURL(), "sa", "");
			        Statement statement = other.createStatement()) {
				other.setAutoCommit(false);
				statement.execute("set lock_timeout 50");
				try { statement.executeQuery("select person_id from person where person_id = " + person + " for update"); }
				catch (SQLException e) { return true; }
				finally { other.rollback(); }
				return false;
			}
		});
	}

	@Test public void earlierVersionsAreListedOnlyWhenTheyHoldAnOutcome() {
		birth("3-third-stage-of-labor-and-delivery.v1-2", "liveborn");
		assertEquals(0, listed().size());
		birth("3-third-stage-of-labor-and-delivery.v1-3", "liveborn");
		birth("birth-record", "liveborn");
		assertEquals(2, listed().size());
	}

	@Test public void aReprintKeepsTheNumberNeedsAReasonAndIsInTheHistory() throws Exception {
		birth(THIRD_STAGE, "liveborn");
		Map<String, Object> record = listed().get(0);
		as("Midwife");
		String number = (String) print(record, "not kept for the first print").get("number");
		for (String none : new String[] { null, "", "  " }) {
			try {
				print(record, none);
				fail("printed again without a reason");
			}
			catch (VitalNotifications.ReasonRequiredException expected) { /* asks for it */ }
		}
		Context.authenticate("admin", "test");
		Map<String, Object> again = print(record, " The paper was lost ");
		assertEquals(number, again.get("number"));
		List<Map<String, Object>> prints = prints(listed().get(0));
		assertEquals(2, prints.size());
		assertEquals("Notification Printer", prints.get(0).get("by"));
		assertNull(prints.get(0).get("reason"));
		assertEquals("Super User", prints.get(1).get("by"));
		assertEquals("The paper was lost", prints.get(1).get("reason"));
		assertTrue(prints.get(1).get("date") instanceof Date);
	}

	/** OpenMRS saves a corrected observation as a new one. A new date of the encounter does that to every answer. */
	@Test public void aCorrectedRecordKeepsItsNumberAndItsHistory() {
		Encounter birth = birth(THIRD_STAGE, "liveborn");
		Map<String, Object> before = listed().get(0);
		String number = (String) print(before, null).get("number");
		Encounter stored = Context.getEncounterService().getEncounter(birth.getEncounterId());
		stored.setEncounterDatetime(daysAgo(4));
		Context.getEncounterService().saveEncounter(stored);
		Context.flushSession();
		Context.clearSession();
		Map<String, Object> after = listed().get(0);
		assertNotEquals("the group was saved again", before.get("record"), after.get("record"));
		assertEquals(number, after.get("number"));
		assertEquals(1, prints(after).size());
		assertEquals(number, print(before, "Wrong date of birth").get("number"));
		assertEquals(2, prints(listed().get(0)).size());
	}

	@Test public void aPrintThatIsVoidedStaysInTheHistory() {
		Encounter birth = birth(THIRD_STAGE, "liveborn");
		print(listed().get(0), null);
		Context.clearSession();
		Context.getAdministrationService().executeSQL("UPDATE obs SET voided = 1 WHERE concept_id = "
		        + stored("concept.national.notification-print").getConceptId() + " AND encounter_id = " + birth.getEncounterId(), false);
		Context.clearSession();
		assertEquals(1, prints(listed().get(0)).size());
	}

	@Test public void aVoidedRecordIsNotPrinted() {
		Encounter birth = birth(THIRD_STAGE, "liveborn");
		Map<String, Object> record = listed().get(0);
		Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounter(birth.getEncounterId()), "test");
		Context.flushSession();
		assertEquals("never printed", 0, listed().size());
		try {
			print(record, null);
			fail("printed a deleted record");
		}
		catch (VitalNotifications.UnknownRecordException expected) { /* gone */ }
	}

	@Test public void aPrintedBirthThatIsCorrectedOrDeletedStaysInTheListAndIsNotPrintedAgain() {
		Encounter birth = birth(THIRD_STAGE, "liveborn", "liveborn");
		Map<String, Object> corrected = print(listed().get(0), null);
		Map<String, Object> deleted = print(listed().get(1), null);
		Context.clearSession();
		Encounter stored = Context.getEncounterService().getEncounter(birth.getEncounterId());
		for (Obs baby : babies(stored)) {
			if (baby.getUuid().equals(corrected.get("record"))) { baby.getGroupMembers().iterator().next().setValueCoded(stored("concept.ciel.deceased")); }
			else { baby.setVoided(true); }
		}
		save(stored);
		Context.clearSession();
		List<Map<String, Object>> rows = listed();
		assertEquals(Arrays.<Object> asList(corrected.get("number"), deleted.get("number")), Arrays.asList(rows.get(0).get("number"), rows.get(1).get("number")));
		for (Map<String, Object> row : rows) {
			assertEquals(false, row.get("valid"));
			assertEquals(1, prints(row).size());
			try {
				print(row, "again");
				fail("printed a record that is no longer valid");
			}
			catch (VitalNotifications.UnknownRecordException expected) { /* kept for its history only */ }
		}
		Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounter(birth.getEncounterId()), "test");
		Context.flushSession();
		Context.clearSession();
		assertEquals("the whole record is deleted", 2, listed().size());
	}

	@Test public void aPrintThatIsNoLongerValidIsShownOnlyToWhoMayOpenItsRecord() throws Exception {
		Encounter birth = birth(THIRD_STAGE, "liveborn");
		print(listed().get(0), null);
		Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounter(birth.getEncounterId()), "test");
		Context.flushSession();
		save(encounter("death-notification", "death-notification"));
		property("liberiaemr.sensitiveValues.rules.national", "{\"answers\":[\"" + uuid("concept.ciel.liveborn") + "\"]}");
		property("liberiaemr.sensitiveValues.enabled", "true");
		assertEquals("a hidden one is not named", 1, listed().size());
		property("liberiaemr.sensitiveValues.enabled", "false");
		assertEquals(2, listed().size());
	}

	@Test public void twoDeathsOfOneClientAreReported() {
		save(encounter("death-notification", "death-notification"));
		assertEquals(false, list().get("severalDeaths"));
		Encounter second = save(encounter("death-notification", "death-notification"));
		assertEquals(true, list().get("severalDeaths"));
		Context.getEncounterService().voidEncounter(second, "entered twice");
		Context.flushSession();
		assertEquals(false, list().get("severalDeaths"));
	}

	@Test public void twoRecordsOfWhatCanBeOneDeliveryAreReported() {
		birth(THIRD_STAGE, "liveborn", "liveborn");
		assertEquals("twins on one record", false, list().get("birthsCloseTogether"));
		birthOn(daysAgo(400));
		assertEquals("recorded today, born last year", false, list().get("birthsCloseTogether"));
		birthOn(daysAgo(3));
		assertEquals(true, list().get("birthsCloseTogether"));
	}

	private void birthOn(Date day) {
		born = day;
		birth("birth-record", "liveborn");
		born = null;
	}

	/** Also for an administrator. Only the print itself writes its history. */
	@Test public void nothingElseWritesTheHistory() throws Throwable {
		Encounter birth = birth(THIRD_STAGE, "liveborn");
		print(listed().get(0), null);
		Context.clearSession();
		Encounter stored = Context.getEncounterService().getEncounter(birth.getEncounterId());
		Obs print = null;
		for (Obs obs : stored.getObsAtTopLevel(false)) {
			if (uuid("concept.national.notification-print").equals(obs.getConcept().getUuid())) { print = obs; }
		}
		Obs existing = print;
		Obs source = null;
		for (Obs member : existing.getGroupMembers()) { if (uuid("concept.national.notification-source").equals(member.getConcept().getUuid())) { source = member; } }
		Obs changed = source;
		refused(() -> Context.getObsService().voidObs(existing, "test"));
		refused(() -> Context.getObsService().purgeObs(changed));
		refused(() -> Context.getObsService().saveObs(answer(stored, stored("concept.national.notification-print")), null));
		refused(() -> fhir(Obs.class, "createOrUpdate", answer(stored, stored("concept.national.notification-number"))));
		refused(() -> fhir(Obs.class, "delete", changed.getUuid()));
		refused(() -> Context.getEncounterService().purgeEncounter(stored));
		changed.setValueText("another record");
		refused(() -> Context.getEncounterService().saveEncounter(stored));
		refused(() -> Context.getObsService().saveObs(changed, "test"));
		Context.clearSession();
		Encounter forged = encounter(DELIVERY, THIRD_STAGE);
		forged.addObs(answer(forged, stored("concept.national.notification-print")));
		refused(() -> Context.getEncounterService().saveEncounter(forged));
		Context.clearSession();
		Encounter fresh = Context.getEncounterService().getEncounter(birth.getEncounterId());
		for (Obs obs : fresh.getObsAtTopLevel(false)) { if (obs.getUuid().equals(existing.getUuid())) { obs.setVoided(true); } }
		refused(() -> Context.getEncounterService().saveEncounter(fresh));
		Context.clearSession();
		assertEquals(1, prints(listed().get(0)).size());
	}

	private interface Write { void run() throws Throwable; }

	private static void refused(Write write) throws Throwable {
		try { write.run(); }
		catch (APIException refused) {
			assertEquals(PrintHistoryWrites.REFUSED, refused.getMessage());
			return;
		}
		fail("the history was written");
	}

	/** As the FHIR module calls its DAO. */
	private static void fhir(Class<?> type, String method, Object argument) throws Throwable {
		org.aopalliance.intercept.MethodInvocation call = org.mockito.Mockito.mock(org.aopalliance.intercept.MethodInvocation.class);
		org.mockito.Mockito.when(call.getArguments()).thenReturn(new Object[] { argument });
		org.mockito.Mockito.when(call.getMethod()).thenReturn(FhirDao.class.getMethod(method, Object.class));
		new ModuleAccessInstaller.FhirWriteAdvice(type).invoke(call);
	}

	public interface FhirDao {
		void createOrUpdate(Object record);
		void delete(Object uuid);
	}

	@Test public void aDeathIsPrintedFromItsFormAndAskedForWithoutOne() {
		assertEquals(false, list().get("deathWithoutForm"));
		Person person = Context.getPersonService().getPerson(PATIENT);
		person.setDead(true);
		person.setCauseOfDeath(stored("concept.ciel.deceased"));
		Context.getPersonService().savePerson(person);
		Context.flushSession();
		assertEquals(true, list().get("deathWithoutForm"));
		save(encounter("death-notification", "death-notification"));
		assertEquals(false, list().get("deathWithoutForm"));
		Map<String, Object> death = listed().get(0);
		assertEquals("DEATH", death.get("kind"));
		assertTrue(((String) print(death, null).get("number")).startsWith("DN-"));
	}

	@Test public void aFormThatRecordsADeathAsksForTheNotification() {
		Encounter encounter = encounter(DELIVERY, THIRD_STAGE);
		Obs died = answer(encounter, stored("concept.ciel.birth-outcome"));
		died.setValueCoded(stored("concept.ciel.deceased"));
		encounter.addObs(died);
		save(encounter);
		assertEquals(true, list().get("deathWithoutForm"));
	}

	/** Every role in the file: it prints exactly the records that the services let the same user open. */
	@Test public void aRolePrintsExactlyTheRecordsThatItCanOpen() throws Exception {
		String[][] records = { { DELIVERY, THIRD_STAGE }, { "birth-record", "birth-record" }, { "death-notification", "death-notification" } };
		for (String[] record : records) {
			boolean death = record[0].startsWith("death");
			Encounter encounter = death ? save(encounter(record[0], record[1])) : birth(record[1], "liveborn");
			String uuid = death ? encounter.getUuid() : babies(encounter).get(0).getUuid();
			Integer obsId = death ? null : babies(encounter).get(0).getObsId();
			Set<String> printers = new HashSet<>();
			for (String role : rows.keySet()) {
				// Inherits System Developer, which core lets through every check and which is not in this file.
				if ("Application: Has Super User Privileges".equals(role)) { continue; }
				as(role);
				boolean opens = opens(encounter.getEncounterId(), obsId);
				boolean prints = prints(encounter.getUuid(), uuid);
				// A Records Officer reads the encounter and not its answers.
				if (death && opens && !Context.hasPrivilege(PrivilegeConstants.GET_OBS) && !ModulePrivileges.matrixRole()) { opens = false; }
				assertEquals(role + " " + record[0], opens, prints);
				if (prints) { printers.add(role); }
				Context.authenticate("admin", "test");
			}
			Set<String> care = new HashSet<>(Arrays.asList("Nurse", "Midwife", "Physician Assistant", "Clinician", "Facility in-charge",
			    "Systems Administrator", "Registrar", "Records Officer", "Lab Technician", "Pharmacist", "Finance"));
			care.retainAll(printers);
			Set<String> expected = new HashSet<>(Arrays.asList("Nurse", "Clinician", "Facility in-charge", "Systems Administrator"));
			if (!"birth-record".equals(record[0])) { expected.add("Physician Assistant"); }
			if (!death) { expected.add("Midwife"); }
			assertEquals(record[0], expected, care);
		}
	}

	@Test public void aUserWhoMayOpenNoneIsRefused() throws Exception {
		birth(THIRD_STAGE, "liveborn");
		as("Registrar");
		try {
			list();
			fail("a registrar was not refused");
		}
		catch (APIAuthenticationException expected) { /* refused, not an empty list */ }
	}

	@Test public void aHiddenBirthIsNotNamedAndNotPrinted() {
		birth(THIRD_STAGE, "liveborn");
		Map<String, Object> record = listed().get(0);
		property("liberiaemr.sensitiveValues.rules.national", "{\"answers\":[\"" + uuid("concept.ciel.liveborn") + "\"]}");
		property("liberiaemr.sensitiveValues.enabled", "true");
		assertEquals(0, listed().size());
		assertEquals(true, list().get("hidden"));
		try {
			print(record, null);
			fail("printed a hidden birth");
		}
		catch (VitalNotifications.UnknownRecordException expected) { /* not named */ }
	}

	// --- helpers ----------------------------------------------------------------------------------

	private Map<String, Object> list() {
		return notifications.list(Context.getPatientService().getPatient(PATIENT).getUuid());
	}

	@SuppressWarnings("unchecked")
	private List<Map<String, Object>> listed() { return (List<Map<String, Object>>) list().get("results"); }

	@SuppressWarnings("unchecked")
	private static List<Map<String, Object>> prints(Map<String, Object> row) { return (List<Map<String, Object>>) row.get("prints"); }

	private Map<String, Object> print(Map<String, Object> row, String reason) {
		return notifications.print((String) row.get("encounter"), (String) row.get("record"), reason);
	}

	private boolean prints(String encounter, String record) {
		try { return notifications.print(encounter, record, "Test of a role").get("number") != null; }
		catch (VitalNotifications.UnknownRecordException | APIException refused) { return false; }
	}

	private static boolean opens(Integer encounterId, Integer obsId) {
		try {
			return Context.getEncounterService().getEncounter(encounterId) != null
			        && (obsId == null || Context.getObsService().getObs(obsId) != null)
			        && Context.getPatientService().getPatient(PATIENT) != null;
		}
		catch (APIException refused) { return false; }
	}

	private static List<Obs> babies(Encounter encounter) {
		List<Obs> babies = new java.util.ArrayList<>();
		for (Obs obs : encounter.getObsAtTopLevel(false)) {
			if (uuid("concept.mch.baby-delivered").equals(obs.getConcept().getUuid())) { babies.add(obs); }
		}
		return babies;
	}

	private Encounter birth(String form, String... outcomes) {
		Encounter encounter = encounter("birth-record".equals(form) ? form : DELIVERY, form);
		save(encounter);
		for (String outcome : outcomes) {
			Obs baby = answer(encounter, stored("concept.mch.baby-delivered"));
			Obs result = answer(encounter, stored("concept.ciel.birth-outcome"));
			result.setValueCoded(stored("concept.ciel." + outcome));
			baby.addGroupMember(result);
			if (born != null) {
				Obs date = answer(encounter, stored("concept.mch.birth-date-of-baby"));
				date.setValueDatetime(born);
				baby.addGroupMember(date);
			}
			encounter.addObs(baby);
			save(encounter);
		}
		return encounter;
	}

	private Encounter encounter(String type, String form) {
		Encounter encounter = new Encounter();
		encounter.setPatient(Context.getPatientService().getPatient(PATIENT));
		encounter.setEncounterType(Context.getEncounterService().getEncounterTypeByUuid(uuid("encountertype." + type)));
		encounter.setForm(Context.getFormService().getFormByUuid(uuid("form." + form)));
		encounter.setEncounterDatetime(daysAgo(2));
		encounter.setLocation(ward);
		return encounter;
	}

	private static Encounter save(Encounter encounter) {
		Encounter saved = Context.getEncounterService().saveEncounter(encounter);
		Context.flushSession();
		return saved;
	}

	private static Date daysAgo(int days) {
		Calendar date = Calendar.getInstance();
		date.add(Calendar.DAY_OF_MONTH, -days);
		date.set(Calendar.MILLISECOND, 0);
		return date.getTime();
	}

	private static Obs answer(Encounter encounter, Concept question) {
		return new Obs(encounter.getPatient(), question, encounter.getEncounterDatetime(), encounter.getLocation());
	}

	private static void property(String name, String value) {
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(name, value));
		Context.flushSession();
	}

	private static String uuid(String key) { return ContentUuids.get("var." + key + ".uuid"); }

	private static Concept stored(String key) { return Context.getConceptService().getConceptByUuid(uuid(key)); }

	private static void type(String name) {
		EncounterType type = new EncounterType("Test " + name, name);
		type.setUuid(uuid("encountertype." + name));
		Context.getEncounterService().saveEncounterType(type);
	}

	private static void form(String name, String type) {
		Form form = new Form();
		form.setName(name);
		form.setVersion("1.0");
		form.setEncounterType(Context.getEncounterService().getEncounterTypeByUuid(uuid("encountertype." + type)));
		form.setUuid(uuid("form." + name));
		Context.getFormService().saveForm(form);
	}

	private static void concept(String key, String datatype) {
		Concept concept = new Concept();
		concept.setUuid(uuid(key));
		concept.addName(new ConceptName("Test " + key, Context.getLocale()));
		concept.addDescription(new ConceptDescription("Test " + key, Context.getLocale()));
		concept.setDatatype(Context.getConceptService().getConceptDatatypeByName(datatype));
		concept.setConceptClass(Context.getConceptService().getConceptClassByName("Misc"));
		Context.getConceptService().saveConcept(concept);
	}

	private static Privilege privilege(String name) {
		Privilege privilege = Context.getUserService().getPrivilege(name);
		return privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name));
	}

	/** Signs in a new user with this role's own privileges from roles-common.csv. */
	private void as(String roleName) throws Exception {
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>())) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		String username = "notification-user-" + System.nanoTime();
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Notification", null, "Printer"));
		user.getPerson().setGender("F");
		user.setUsername(username);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(username, PASSWORD);
	}
}
