/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.api.listener;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Proxy;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Location;
import org.openmrs.LocationTag;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.User;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentAudit;
import org.openmrs.module.appointments.model.AppointmentSearchRequest;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentServiceType;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.appointments.service.AppointmentServiceDefinitionService;
import org.openmrs.module.appointments.service.AppointmentsService;

/** LE-16: one next-visit date gives one appointment, also after the form is edited. */
public class NextContactDateEventListenerTest {

	/** Forms book on a background thread, as this user of core. */
	private static final User DAEMON = new User();

	static {
		DAEMON.setUuid("A4F30A1B-5EB9-11DF-A648-37A07F9C90FB");
	}

	private final List<Appointment> saved = new ArrayList<>();

	private final Patient patient = new Patient();

	private final AppointmentServiceDefinition outpatient = new AppointmentServiceDefinition();

	private AppointmentsService appointments;

	@Before
	public void setUp() {
		patient.setUuid("patient");
		outpatient.setUuid("outpatient");
		// Keeps saved appointments in a list and answers search() as the module's DAO does.
		appointments = (AppointmentsService) Proxy.newProxyInstance(getClass().getClassLoader(),
		    new Class<?>[] { AppointmentsService.class }, (proxy, method, args) -> {
			    if ("validateAndSave".equals(method.getName())) {
				    ((Appointment) args[0]).setCreator(((Appointment) args[0]).getCreator() == null ? DAEMON
				            : ((Appointment) args[0]).getCreator());
				    if (!saved.contains(args[0])) {
					    saved.add((Appointment) args[0]);
				    } else {
					    ((Appointment) args[0]).setChangedBy(DAEMON);
				    }
				    history((Appointment) args[0], DAEMON, "{}");
				    return args[0];
			    }
			    if ("search".equals(method.getName()) && args[0] instanceof AppointmentSearchRequest) {
				    return search((AppointmentSearchRequest) args[0]);
			    }
			    if ("changeStatus".equals(method.getName())) {
				    ((Appointment) args[0]).setStatus(AppointmentStatus.valueOf((String) args[1]));
				    ((Appointment) args[0]).setChangedBy(DAEMON);
				    history((Appointment) args[0], DAEMON, "a time");
				    return null;
			    }
			    throw new UnsupportedOperationException(method.toString());
		    });
	}

	/** The module adds to the history at every save. */
	private static void history(Appointment appointment, User user, String notes) {
		AppointmentAudit entry = new AppointmentAudit();
		entry.setId(appointment.getAppointmentAudits().size() + 1);
		entry.setStatus(appointment.getStatus());
		entry.setCreator(user);
		entry.setNotes(notes);
		appointment.getAppointmentAudits().add(entry);
	}

	private List<Appointment> search(AppointmentSearchRequest request) {
		return saved.stream().filter(a -> a.getPatient().getUuid().equals(request.getPatientUuid()))
		        .filter(a -> request.getStatus() == null || a.getStatus() == request.getStatus())
		        .filter(a -> !a.getStartDateTime().before(request.getStartDate()))
		        .filter(a -> !a.getStartDateTime().after(request.getEndDate())).collect(Collectors.toList());
	}

	private static Date at(int day, int hour) {
		return Date.from(LocalDateTime.of(LocalDate.now().getYear() + 1, 1, day, hour, 0).atZone(ZoneId.systemDefault()).toInstant());
	}

	private Obs save(Date nextVisit, Obs previousVersion) {
		Obs obs = new Obs();
		obs.setValueDatetime(nextVisit);
		obs.setPreviousVersion(previousVersion);
		return replace(previousVersion, obs);
	}

	/** Books as the listener does. The client's record then holds the new date and not the old one. */
	private Obs replace(Obs previousVersion, Obs obs) {
		live.remove(previousVersion);
		live.add(obs);
		NextContactDateEventListener.bookOrMove(booked(obs));
		return obs;
	}

	@Test
	public void newDate_booksOneScheduledAppointmentAtEight() {
		save(at(10, 0), null);
		assertEquals(1, saved.size());
		assertEquals(at(10, 8), saved.get(0).getStartDateTime());
		assertEquals(AppointmentStatus.Scheduled, saved.get(0).getStatus());
		assertEquals(outpatient, saved.get(0).getService());
	}

	@Test
	public void editedDate_movesTheAppointment() {
		Obs first = save(at(10, 0), null);
		Obs second = save(at(17, 0), first);
		save(at(24, 0), second);
		assertEquals(1, saved.size());
		assertEquals(at(24, 8), saved.get(0).getStartDateTime());
		assertEquals(at(24, 8).getTime() + 30 * 60 * 1000, saved.get(0).getEndDateTime().getTime());
	}

	@Test
	public void editThatKeepsTheDate_booksNothing() {
		Obs first = save(at(10, 0), null);
		saved.get(0).setStatus(AppointmentStatus.CheckedIn);
		save(at(10, 0), first);
		assertEquals(1, saved.size());
	}

	@Test
	public void editAfterAttendance_keepsTheOldAppointmentAndBooksTheNewDate() {
		Obs first = save(at(10, 0), null);
		saved.get(0).setStatus(AppointmentStatus.Completed);
		save(at(17, 0), first);
		assertEquals(2, saved.size());
		assertEquals(at(10, 8), saved.get(0).getStartDateTime());
		assertEquals(at(17, 8), saved.get(1).getStartDateTime());
	}

	@Test
	public void editedDate_leavesAnotherServicesAppointmentAlone() {
		AppointmentServiceDefinition other = new AppointmentServiceDefinition();
		other.setUuid("antenatal");
		Appointment antenatal = new Appointment();
		antenatal.setPatient(patient);
		antenatal.setService(other);
		antenatal.setStartDateTime(at(10, 8));
		saved.add(antenatal);

		Obs first = new Obs();
		first.setValueDatetime(at(10, 0));
		save(at(17, 0), first);
		assertEquals(2, saved.size());
		assertEquals(at(10, 8), antenatal.getStartDateTime());
	}

	@Test
	public void mergedRecord_keepsTheNextVisit() {
		Patient duplicate = new Patient();
		duplicate.setUuid("duplicate");
		Obs first = new Obs();
		first.setPerson(duplicate);
		first.setValueDatetime(at(10, 0));
		Obs merged = new Obs();
		merged.setPerson(patient);
		merged.setValueDatetime(at(10, 0));
		merged.setPreviousVersion(first);
		NextContactDateEventListener.bookOrMove(booked(merged));
		assertEquals(1, saved.size());
		assertEquals(patient, saved.get(0).getPatient());
	}

	@Test
	public void pastDate_booksNothing() {
		save(new Date(System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000), null);
		assertEquals(0, saved.size());
	}

	@Test
	public void location_isTheEncountersOnlyWhereClientsAreBooked() {
		LocationTag tag = new LocationTag();
		tag.setName("Appointment Location");
		Location clinic = new Location();
		clinic.addTag(tag);
		Location ward = new Location();
		for (Location location : new Location[] { clinic, ward }) {
			Encounter encounter = new Encounter();
			encounter.setLocation(location);
			Obs obs = new Obs();
			obs.setEncounter(encounter);
			obs.setValueDatetime(at(10, 0));
			NextContactDateEventListener.bookOrMove(booked(obs));
		}
		assertEquals(clinic, saved.get(0).getLocation());
		assertNull(saved.get(1).getLocation());
	}

	// Each form books its own service.

	private static final Map<String, String> SERVICES = NextContactDateEventListener
	        .parseServices("{\"anc-visit\":\"antenatal\",\"retired-visit\":\"retired\",\"unknown-visit\":\"nowhere\"}");

	private final AppointmentServiceDefinition antenatalCare = service("antenatal", false);

	private static AppointmentServiceDefinition service(String uuid, boolean voided) {
		AppointmentServiceDefinition service = new AppointmentServiceDefinition();
		service.setUuid(uuid);
		service.setVoided(voided);
		return service;
	}

	/** A next-visit date on a form of this encounter type. */
	private static Obs dateOn(String encounterType, Date nextVisit, Obs previousVersion) {
		EncounterType type = new EncounterType();
		type.setUuid(encounterType);
		Encounter encounter = new Encounter();
		encounter.setEncounterType(type);
		Obs obs = new Obs();
		obs.setEncounter(encounter);
		obs.setValueDatetime(nextVisit);
		obs.setPreviousVersion(previousVersion);
		return obs;
	}

	private String serviceOf(Obs obs, Map<String, String> services) {
		AppointmentServiceDefinitionService definitions = (AppointmentServiceDefinitionService) Proxy.newProxyInstance(
		    getClass().getClassLoader(), new Class<?>[] { AppointmentServiceDefinitionService.class },
		    (proxy, method, args) -> "antenatal".equals(args[0]) ? antenatalCare
		            : "retired".equals(args[0]) ? service("retired", true) : null);
		return NextContactDateEventListener.ownService(obs, services, outpatient, definitions).getUuid();
	}

	private Obs saveAntenatal(Date nextVisit, Obs previousVersion) {
		return replace(previousVersion, dateOn("anc-visit", nextVisit, previousVersion));
	}

	@Test
	public void service_isTheOneOfTheEncounterType() {
		assertEquals("antenatal", serviceOf(dateOn("anc-visit", at(10, 0), null), SERVICES));
	}

	@Test
	public void service_isTheDefaultWhenNoneIsNamedOrActive() {
		assertEquals("outpatient", serviceOf(dateOn("opd-visit", at(10, 0), null), SERVICES));
		assertEquals("outpatient", serviceOf(dateOn("retired-visit", at(10, 0), null), SERVICES));
		assertEquals("outpatient", serviceOf(dateOn("unknown-visit", at(10, 0), null), SERVICES));
		assertEquals("outpatient", serviceOf(new Obs(), SERVICES));
	}

	@Test
	public void service_isTheDefaultWhenTheSettingCannotBeRead() {
		for (String setting : new String[] { null, "", "  ", "{", "[]", "anc-visit=antenatal" }) {
			Map<String, String> services = NextContactDateEventListener.parseServices(setting);
			assertTrue(setting, services.isEmpty());
			assertEquals(setting, "outpatient", serviceOf(dateOn("anc-visit", at(10, 0), null), services));
		}
	}

	@Test
	public void antenatalForm_booksAntenatalCareAndAnEditMovesIt() {
		Obs first = saveAntenatal(at(10, 0), null);
		saveAntenatal(at(17, 0), first);
		assertEquals(1, saved.size());
		assertEquals(at(17, 8), saved.get(0).getStartDateTime());
		assertEquals(antenatalCare, saved.get(0).getService());
	}

	@Test
	public void bookingFromBeforeTheChange_isMovedAndGetsTheFormsService() {
		Obs first = save(at(10, 0), null);
		saved.get(0).setServiceType(new AppointmentServiceType());
		saveAntenatal(at(17, 0), first);
		assertEquals(1, saved.size());
		assertEquals(at(17, 8), saved.get(0).getStartDateTime());
		assertEquals(antenatalCare, saved.get(0).getService());
		assertNull(saved.get(0).getServiceType());
	}

	@Test
	public void bookingFromBeforeTheChange_keepsItsServiceWhenTheDateIsKept() {
		Obs first = save(at(10, 0), null);
		saveAntenatal(at(10, 0), first);
		assertEquals(1, saved.size());
		assertEquals(outpatient, saved.get(0).getService());
	}

	@Test
	public void twoFormsForOneDay_eachMoveTheirOwnAppointment() {
		Obs general = save(at(10, 0), null);
		Obs antenatal = saveAntenatal(at(10, 0), null);
		assertEquals(2, saved.size());
		antenatal = saveAntenatal(at(17, 0), antenatal);
		save(at(24, 0), general);
		assertEquals(2, saved.size());
		assertEquals(at(24, 8), saved.get(0).getStartDateTime());
		assertEquals(outpatient, saved.get(0).getService());
		assertEquals(at(17, 8), saved.get(1).getStartDateTime());
		assertEquals(antenatalCare, saved.get(1).getService());
	}

	@Test
	public void editAfterAttendance_leavesTheOtherFormsOutpatientAppointmentAlone() {
		Obs general = save(at(10, 0), null);
		Obs antenatal = saveAntenatal(at(10, 0), null);
		saved.get(1).setStatus(AppointmentStatus.Completed);
		saveAntenatal(at(17, 0), antenatal);
		assertEquals(3, saved.size());
		assertEquals(at(10, 8), saved.get(0).getStartDateTime());
		assertEquals(outpatient, saved.get(0).getService());
		assertEquals(antenatalCare, saved.get(2).getService());
	}

	@Test
	public void twoFormsFromBeforeTheChange_onlyOneAppointmentMoves() {
		Obs general = save(at(10, 0), null);
		Obs antenatal = save(at(10, 0), null);
		saveAntenatal(at(17, 0), antenatal);
		assertEquals(2, saved.size());
		assertEquals(Arrays.asList("antenatal", "outpatient"),
		    saved.stream().map(a -> a.getService().getUuid()).sorted().collect(Collectors.toList()));
	}

	// A date that is removed with its form, and restored.

	private final List<Obs> live = new ArrayList<>();

	/** Books as the listener does, and keeps the date among those on the client's forms. */
	private Obs enter(String form, Date nextVisit) {
		return replace(null, dateOn(form, nextVisit, null));
	}

	/** What an edit leaves in the database: the old date voided, the new one pointing back to it. */
	private Obs edit(Obs old, Date nextVisit) {
		Obs obs = dateOn(old.getEncounter().getEncounterType().getUuid(), nextVisit, old);
		old.setVoided(true);
		live.remove(old);
		live.add(obs);
		return obs;
	}

	private void handleEdit(Obs obs) {
		NextContactDateEventListener.bookOrMove(booked(obs));
	}

	private AppointmentServiceDefinition serviceFor(Obs obs) {
		return obs.getEncounter() != null && obs.getEncounter().getEncounterType() != null
		        && "anc-visit".equals(obs.getEncounter().getEncounterType().getUuid()) ? antenatalCare : outpatient;
	}

	private NextContactDateEventListener.Booked booked(Obs obs) {
		return new NextContactDateEventListener.Booked(obs, patient, serviceFor(obs), outpatient, live, this::serviceFor,
		        appointments);
	}

	private void remove(Obs obs) {
		obs.setVoided(true);
		live.remove(obs);
		NextContactDateEventListener.cancelRemoved(booked(obs));
	}

	private void restore(Obs obs) {
		obs.setVoided(false);
		live.add(obs);
		NextContactDateEventListener.restore(booked(obs));
	}

	private String statuses() {
		return saved.stream().map(a -> a.getStatus().name()).collect(Collectors.joining(","));
	}

	@Test
	public void removedDate_cancelsTheAppointmentOfTheForm() {
		remove(enter("anc-visit", at(10, 0)));
		assertEquals("Cancelled", statuses());
	}

	@Test
	public void restoredDate_restoresTheSameAppointment() {
		Obs obs = enter("anc-visit", at(10, 0));
		String uuid = saved.get(0).getUuid();
		remove(obs);
		restore(obs);
		restore(obs);
		assertEquals("Scheduled", statuses());
		assertEquals(uuid, saved.get(0).getUuid());
	}

	@Test
	public void restoredDate_leavesACancellationByStaffAlone() {
		Obs obs = enter("anc-visit", at(10, 0));
		saved.get(0).setStatus(AppointmentStatus.Cancelled);
		saved.get(0).setChangedBy(new User(5));
		remove(obs);
		restore(obs);
		assertEquals("Cancelled", statuses());
	}

	@Test
	public void restoredDate_thatIsOverStaysCancelled() {
		Obs obs = enter("anc-visit", at(10, 0));
		remove(obs);
		Date past = new Date(System.currentTimeMillis() - 2L * 24 * 60 * 60 * 1000);
		obs.setValueDatetime(past);
		saved.get(0).setStartDateTime(past);
		restore(obs);
		assertEquals("Cancelled", statuses());
	}

	/** The two events of an edit come in any order, and either way the same appointment moves. */
	@Test
	public void editedDate_isMovedWhicheverEventComesFirst() {
		for (boolean removalFirst : new boolean[] { true, false }) {
			saved.clear();
			live.clear();
			Obs old = enter("anc-visit", at(10, 0));
			Appointment appointment = saved.get(0);
			Obs obs = edit(old, at(17, 0));
			if (removalFirst) {
				NextContactDateEventListener.cancelRemoved(booked(old));
				handleEdit(obs);
			} else {
				handleEdit(obs);
				NextContactDateEventListener.cancelRemoved(booked(old));
			}
			assertEquals("Scheduled", statuses());
			assertEquals(appointment, saved.get(0));
			assertEquals(at(17, 8), appointment.getStartDateTime());
			remove(obs);
			assertEquals("Cancelled", statuses());
		}
	}

	@Test
	public void formDeletedBeforeItsEditWasHandled_cancelsTheAppointmentOfTheEarlierDate() {
		Obs obs = edit(enter("anc-visit", at(10, 0)), at(17, 0));
		remove(obs);
		assertEquals("Cancelled", statuses());
	}

	@Test
	public void removedDate_leavesABookingByHandAlone() {
		Obs obs = enter("anc-visit", at(10, 0));
		saved.get(0).setCreator(new User(5));
		remove(obs);
		assertEquals("Scheduled", statuses());
		assertTrue(booked(obs).made(at(10, 8), antenatalCare).isEmpty());
	}

	@Test
	public void removedDate_leavesAnAttendedAppointmentAlone() {
		for (AppointmentStatus status : new AppointmentStatus[] { AppointmentStatus.CheckedIn, AppointmentStatus.Completed,
		        AppointmentStatus.Missed }) {
			saved.clear();
			live.clear();
			Obs obs = enter("anc-visit", at(10, 0));
			saved.get(0).setStatus(status);
			remove(obs);
			assertEquals(status.name(), statuses());
		}
	}

	@Test
	public void removedDate_leavesAnotherFormsAppointmentAlone() {
		// Each with its own service, then two of one service.
		for (String other : new String[] { "opd-visit", "anc-visit" }) {
			saved.clear();
			live.clear();
			Obs obs = enter("anc-visit", at(10, 0));
			enter(other, at(10, 0));
			remove(obs);
			assertEquals(1, saved.stream().filter(a -> a.getStatus() == AppointmentStatus.Scheduled).count());
			assertEquals(other, serviceFor(live.get(0)), saved.stream()
			        .filter(a -> a.getStatus() == AppointmentStatus.Scheduled).findFirst().get().getService());
			// Staff cancelled one of them: the other form still needs the one that is left.
			restore(obs);
			saved.stream().filter(a -> a.getService() == antenatalCare).findFirst().get()
			        .setStatus(AppointmentStatus.Cancelled);
			remove(obs);
			assertEquals(1, saved.stream().filter(a -> a.getStatus() == AppointmentStatus.Scheduled).count());
		}
	}

	@Test
	public void removedDate_cancelsABookingFromBeforeFormsHadTheirOwnService() {
		Obs obs = enter("opd-visit", at(10, 0));
		obs.getEncounter().getEncounterType().setUuid("anc-visit");
		remove(obs);
		assertEquals("Cancelled", statuses());
		assertEquals(outpatient, saved.get(0).getService());
	}

	@Test
	public void dateEnteredAgain_findsTheAppointmentThatIsStillThere() {
		Obs first = enter("anc-visit", at(10, 0));
		live.remove(first);
		assertEquals(1, booked(dateOn("anc-visit", at(10, 0), null)).spare(at(10, 8)).size());
		live.add(first);
		assertEquals(0, booked(dateOn("anc-visit", at(10, 0), null)).spare(at(10, 8)).size());
	}

	// Changes by staff.

	private static void changedByStaff(Appointment appointment) {
		appointment.setChangedBy(new User(5));
		history(appointment, new User(5), "{}");
	}

	@Test
	public void removedDate_leavesAnAppointmentThatStaffChangedLast() {
		Obs obs = enter("anc-visit", at(10, 0));
		changedByStaff(saved.get(0));
		remove(obs);
		assertEquals("Scheduled", statuses());
		// It is still there when the date is entered again.
		assertEquals(1, booked(dateOn("anc-visit", at(10, 0), null)).spare(at(10, 8)).size());
	}

	/** Adding a provider leaves the appointment's own changedBy as it was. */
	@Test
	public void removedDate_leavesAnAppointmentWhoseProviderStaffChanged() {
		Obs obs = enter("anc-visit", at(10, 0));
		history(saved.get(0), new User(5), "{}");
		remove(obs);
		assertEquals("Scheduled", statuses());
	}

	@Test
	public void removedDate_cancelsAnAppointmentThatTheFormMovedLast() {
		Obs obs = enter("anc-visit", at(10, 0));
		changedByStaff(saved.get(0));
		obs = edit(obs, at(17, 0));
		handleEdit(obs);
		assertEquals(DAEMON, saved.get(0).getChangedBy());
		remove(obs);
		assertEquals("Cancelled", statuses());
	}

	// A date that is edited again before its first edit is handled.

	@Test
	public void dateEditedTwiceBeforeItIsHandled_movesTheOneAppointment() {
		Obs first = enter("anc-visit", at(10, 0));
		Obs last = edit(edit(first, at(17, 0)), at(24, 0));
		NextContactDateEventListener.cancelRemoved(booked(first));
		handleEdit(last);
		assertEquals("Scheduled", statuses());
		assertEquals(at(24, 8), saved.get(0).getStartDateTime());
		// The second edit kept the date of the first.
		handleEdit(edit(edit(last, at(28, 0)), at(28, 0)));
		assertEquals("Scheduled", statuses());
		assertEquals(at(28, 8), saved.get(0).getStartDateTime());
	}

	@Test
	public void dateEditedAwayAndBackBeforeItIsHandled_changesNothing() {
		Obs last = edit(edit(enter("anc-visit", at(10, 0)), at(17, 0)), at(10, 0));
		handleEdit(last);
		assertEquals("Scheduled", statuses());
		assertEquals(at(10, 8), saved.get(0).getStartDateTime());
	}

	@Test
	public void dateEditedTwice_leavesAnotherFormsAppointmentAlone() {
		for (String other : new String[] { "opd-visit", "anc-visit" }) {
			saved.clear();
			live.clear();
			Obs first = enter("anc-visit", at(10, 0));
			// Staff cancelled it, so the one that is left is the other form's.
			saved.get(0).setStatus(AppointmentStatus.Cancelled);
			enter(other, at(10, 0));
			handleEdit(edit(edit(first, at(17, 0)), at(24, 0)));
			assertEquals(other, "Cancelled,Scheduled,Scheduled", statuses());
			assertEquals(other, at(10, 8), saved.get(1).getStartDateTime());
			assertEquals(other, at(24, 8), saved.get(2).getStartDateTime());
		}
	}

	@Test
	public void dateEditedTwice_leavesABookingByHandAlone() {
		Obs first = enter("anc-visit", at(10, 0));
		saved.get(0).setCreator(new User(5));
		handleEdit(edit(edit(first, at(17, 0)), at(24, 0)));
		assertEquals(2, saved.size());
		assertEquals(at(10, 8), saved.get(0).getStartDateTime());
	}

	/** What the clean-up cancelled is for the clean-up to restore. */
	@Test
	public void restoredDate_leavesACancellationByTheCleanUpAlone() {
		Obs obs = enter("anc-visit", at(10, 0));
		saved.get(0).setStatus(AppointmentStatus.Cancelled);
		saved.get(0).setChangedBy(DAEMON);
		history(saved.get(0), DAEMON, "Changed automatically by the system");
		remove(obs);
		restore(obs);
		assertEquals("Cancelled", statuses());
	}
}
