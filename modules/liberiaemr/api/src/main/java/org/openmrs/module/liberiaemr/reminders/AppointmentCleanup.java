/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.reminders;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import org.openmrs.OpenmrsObject;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentAudit;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.appointments.service.AppointmentsService;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList.Sql;
import org.openmrs.module.liberiaemr.reminders.ReminderOutcomes.Client;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cancels future appointments that have lost their purpose, so that nobody is listed as missed and no family is called
 * (LE-701): docs/metadata-specs/appointments.md, section 3.1. {@link AppointmentCleanupTask} calls it.
 * <p>
 * Nothing here says why: not the log, not the appointment, not its history. The history gets {@link #NOTE}, which is how
 * a later run knows what this step did. So an appointment that staff put back stays, and only what was cancelled here is
 * restored.
 */
@Component("liberiaemr.AppointmentCleanup")
public class AppointmentCleanup {

	/** In the history of an appointment. Stored on servers, so it must never change. */
	static final String NOTE = "Changed automatically by the system";

	/**
	 * Held while a booking is looked at and changed in the background, by the forms' listener or by the clean-up. The
	 * events of one save arrive on several threads in any order.
	 */
	public static final Object BOOKING = new Object();

	/** One statement for so many clients. */
	private static final int BATCH = 500;

	/** A form books in the background, a little after its own records are saved. */
	private static final long FORM_DELAY_MILLIS = 10 * 60 * 1000L;

	@Autowired
	private DbSessionFactory sessionFactory;

	/** One future appointment that is Scheduled or Cancelled. */
	private static final class Booking {

		int id;

		String uuid;

		int client;

		AppointmentStatus status;

		Timestamp created;

		boolean byForm;

		String service;

		/** What this step did last, or null. */
		AppointmentStatus done;

		Timestamp doneAt;

		/** Somebody or something changed it after that. */
		boolean changedSince;
	}

	/** @return the uuids of the appointments that {@link #apply} should look at */
	@Transactional(readOnly = true)
	public List<String> due(final Date now) {
		return sessionFactory.getCurrentSession().doReturningWork(connection -> {
			List<String> due = new ArrayList<String>();
			Map<Integer, List<Booking>> clients = bookings(connection, now, null);
			List<Integer> ids = new ArrayList<Integer>(clients.keySet());
			for (int from = 0; from < ids.size(); from += BATCH) {
				List<Integer> some = ids.subList(from, Math.min(ids.size(), from + BATCH));
				Map<Integer, Client> records = ReminderOutcomes.read(connection, some);
				for (Integer client : some) {
					for (Booking booking : clients.get(client)) {
						if (wanted(booking, clients.get(client), records.get(client)) != booking.status) {
							due.add(booking.uuid);
						}
					}
				}
			}
			return due;
		});
	}

	/**
	 * Reads one appointment and its client again, and changes it if that is still right. The caller holds
	 * {@link #BOOKING}; the row is locked against everybody else.
	 *
	 * @return the new status, or null if nothing was changed
	 */
	@Transactional
	public AppointmentStatus apply(final String uuid, final Date now) {
		Context.clearSession();
		AppointmentStatus status = sessionFactory.getCurrentSession().doReturningWork(connection -> {
			Integer client = lock(connection, uuid);
			if (client == null) {
				return null;
			}
			List<Booking> bookings = bookings(connection, now, client).get(client);
			if (bookings != null) {
				Client records = ReminderOutcomes.read(connection, Collections.singleton(client)).get(client);
				for (Booking booking : bookings) {
					if (booking.uuid.equals(uuid)) {
						AppointmentStatus wanted = wanted(booking, bookings, records);
						return wanted == booking.status ? null : wanted;
					}
				}
			}
			return null;
		});
		if (status != null) {
			change(uuid, status);
		}
		return status;
	}

	/** Through the module, so that its rules and its history hold. */
	protected void change(String uuid, AppointmentStatus status) {
		AppointmentsService service = Context.getService(AppointmentsService.class);
		Appointment appointment = service.getAppointmentByUuid(uuid);
		service.changeStatus(appointment, status.name(), new Date());
		AppointmentAudit note = new AppointmentAudit();
		note.setAppointment(appointment);
		note.setStatus(status);
		note.setNotes(NOTE);
		appointment.getAppointmentAudits().add(note);
	}

	/** @return whether this step cancelled it, and did not restore it since */
	public static boolean isCancelledHere(Appointment appointment) {
		AppointmentAudit last = last(appointment, true);
		return last != null && last.getStatus() == AppointmentStatus.Cancelled;
	}

	/**
	 * Every save of an appointment adds to its history, also one that only changes the provider and leaves the
	 * appointment's own changedBy as it was.
	 *
	 * @return whether the system, and not a person, changed it last
	 */
	public static boolean isLastChangedBySystem(Appointment appointment) {
		if (appointment.getChangedBy() != null && !Daemon.isDaemonUser(appointment.getChangedBy())) {
			return false;
		}
		AppointmentAudit last = last(appointment, false);
		return last == null || last.getCreator() == null || Daemon.isDaemonUser(last.getCreator());
	}

	private static AppointmentAudit last(Appointment appointment, boolean ofThisStep) {
		AppointmentAudit last = null;
		for (AppointmentAudit entry : appointment.getAppointmentAudits()) {
			if ((!ofThisStep || NOTE.equals(entry.getNotes())) && (last == null || id(entry) > id(last))) {
				last = entry;
			}
		}
		return last;
	}

	/** One that is not saved yet is the newest. */
	private static int id(OpenmrsObject entry) {
		return entry.getId() == null ? Integer.MAX_VALUE : entry.getId();
	}

	/** @param others all of the client's future bookings */
	private static AppointmentStatus wanted(final Booking booking, List<Booking> others, Client records) {
		if (booking.status == AppointmentStatus.Scheduled) {
			if (booking.done == AppointmentStatus.Cancelled) {
				// Staff put it back. Only something that was recorded after that time counts.
				return lost(booking, records, recorded -> recorded.after(booking.doneAt)) ? AppointmentStatus.Cancelled
				        : booking.status;
			}
			return lost(booking, records, sinceBooked(booking)) ? AppointmentStatus.Cancelled : booking.status;
		}
		if (booking.done != AppointmentStatus.Cancelled || booking.changedSince
		        || lost(booking, records, sinceBooked(booking))) {
			return booking.status;
		}
		for (Booking other : others) {
			if (other.status == AppointmentStatus.Scheduled && other.service != null && other.service.equals(booking.service)
			        && other.created.after(booking.doneAt)) {
				// Staff have booked the client again.
				return booking.status;
			}
		}
		return AppointmentStatus.Scheduled;
	}

	/** What was recorded before the booking does not count: whoever booked could know it, and meant it. */
	private static Predicate<Timestamp> sinceBooked(Booking booking) {
		Timestamp from = booking.byForm ? new Timestamp(booking.created.getTime() - FORM_DELAY_MILLIS) : booking.created;
		return recorded -> !recorded.before(from);
	}

	private static boolean lost(Booking booking, Client records, Predicate<Timestamp> recorded) {
		return records.died(recorded)
		        || (ReminderOutcomes.isAntenatal(booking.service) && records.pregnancyEndedAfter(booking.created, recorded));
	}

	/** First in its transaction, so that what is read next is what is there once the lock is held. */
	private static Integer lock(Connection connection, String uuid) throws SQLException {
		try (PreparedStatement select = new Sql().add("SELECT patient_id FROM patient_appointment WHERE uuid = ? FOR UPDATE",
		    uuid).prepare(connection); ResultSet row = select.executeQuery()) {
			return row.next() ? row.getInt(1) : null;
		}
	}

	/** By client. The appointments of a merged-away or voided record are left alone; the module does not show them. */
	private static Map<Integer, List<Booking>> bookings(Connection connection, Date now, Integer client) throws SQLException {
		Sql sql = new Sql().add("SELECT a.patient_appointment_id, a.uuid, a.patient_id, a.status, a.date_created, s.uuid, u.uuid"
		        + " FROM patient_appointment a JOIN patient p ON p.patient_id = a.patient_id AND p.voided = 0"
		        + " JOIN users u ON u.user_id = a.creator"
		        + " LEFT JOIN appointment_service s ON s.appointment_service_id = a.appointment_service_id"
		        + " WHERE a.voided = 0 AND a.status IN (?, ?) AND a.start_date_time > ?", AppointmentStatus.Scheduled.name(),
		    AppointmentStatus.Cancelled.name(), new Timestamp(now.getTime()));
		if (client != null) {
			sql.add(" AND a.patient_id = ?", client);
		}
		Map<Integer, Booking> byId = new LinkedHashMap<Integer, Booking>();
		try (PreparedStatement select = sql.prepare(connection); ResultSet row = select.executeQuery()) {
			while (row.next()) {
				Booking booking = new Booking();
				booking.id = row.getInt(1);
				booking.uuid = row.getString(2);
				booking.client = row.getInt(3);
				booking.status = AppointmentStatus.valueOf(row.getString(4));
				booking.created = row.getTimestamp(5);
				booking.service = row.getString(6);
				booking.byForm = Daemon.getDaemonUserUuid().equals(row.getString(7));
				byId.put(booking.id, booking);
			}
		}
		readHistory(connection, byId);
		Map<Integer, List<Booking>> clients = new LinkedHashMap<Integer, List<Booking>>();
		for (Booking booking : byId.values()) {
			// Most cancelled ones were not cancelled here, and are no concern of this step.
			if (booking.status == AppointmentStatus.Scheduled || booking.done != null) {
				clients.computeIfAbsent(booking.client, key -> new ArrayList<Booking>()).add(booking);
			}
		}
		return clients;
	}

	private static void readHistory(Connection connection, Map<Integer, Booking> bookings) throws SQLException {
		List<Integer> ids = new ArrayList<Integer>(bookings.keySet());
		for (int from = 0; from < ids.size(); from += BATCH) {
			Collection<Integer> some = ids.subList(from, Math.min(ids.size(), from + BATCH));
			try (PreparedStatement select = new Sql().addIn("SELECT h.appointment_id, h.status, h.notes, h.date_created"
			        + " FROM patient_appointment_audit h WHERE h.appointment_id", some)
			        .add(" ORDER BY h.patient_appointment_audit_id").prepare(connection); ResultSet row = select.executeQuery()) {
				while (row.next()) {
					Booking booking = bookings.get(row.getInt(1));
					boolean here = NOTE.equals(row.getString(3));
					if (here) {
						booking.done = AppointmentStatus.valueOf(row.getString(2));
						booking.doneAt = row.getTimestamp(4);
					}
					booking.changedSince = !here;
				}
			}
		}
	}
}
