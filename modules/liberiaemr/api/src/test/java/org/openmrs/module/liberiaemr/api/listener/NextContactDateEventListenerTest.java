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

import java.lang.reflect.Proxy;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentSearchRequest;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.appointments.service.AppointmentsService;

/** LE-16: one next-visit date gives one appointment, also after the form is edited. */
public class NextContactDateEventListenerTest {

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
				    if (!saved.contains(args[0])) {
					    saved.add((Appointment) args[0]);
				    }
				    return args[0];
			    }
			    if ("search".equals(method.getName()) && args[0] instanceof AppointmentSearchRequest) {
				    return search((AppointmentSearchRequest) args[0]);
			    }
			    throw new UnsupportedOperationException(method.toString());
		    });
	}

	private List<Appointment> search(AppointmentSearchRequest request) {
		return saved.stream().filter(a -> a.getPatient().getUuid().equals(request.getPatientUuid()))
		        .filter(a -> a.getStatus() == request.getStatus())
		        .filter(a -> !a.getStartDateTime().before(request.getStartDate()))
		        .filter(a -> !a.getStartDateTime().after(request.getEndDate())).collect(Collectors.toList());
	}

	private static Date at(int day, int hour) {
		return Date.from(LocalDateTime.of(2027, 1, day, hour, 0).atZone(ZoneId.systemDefault()).toInstant());
	}

	private Obs save(Date nextVisit, Obs previousVersion) {
		Obs obs = new Obs();
		obs.setValueDatetime(nextVisit);
		obs.setPreviousVersion(previousVersion);
		NextContactDateEventListener.bookOrMove(obs, patient, outpatient, appointments);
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
}
