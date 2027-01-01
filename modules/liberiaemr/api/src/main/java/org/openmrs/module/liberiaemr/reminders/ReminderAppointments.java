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
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.hibernate.jdbc.ReturningWork;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.appointments.service.AppointmentsService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the appointments for the reminder job. Each call is one short transaction, so that no transaction and
 * no connection is held while the gateway waits for the provider.
 */
@Component("liberiaemr.ReminderAppointments")
public class ReminderAppointments {

	/** The wording or the facility is not usable, or the appointment is at another facility. */
	static final String TEXT_NOT_USABLE = "TEXT_NOT_USABLE";

	/** What a reminder needs, or why there is none. Public because Spring's proxy is loaded by another class loader. */
	public static final class Prepared {

		final String reason;

		final Date start;

		final String phoneNumber;

		final String text;

		Prepared(String reason, Date start, String phoneNumber, String text) {
			this.reason = reason;
			this.start = start;
			this.phoneNumber = phoneNumber;
			this.text = text;
		}
	}

	@Autowired
	private DbSessionFactory sessionFactory;

	@Autowired
	private ReminderDecisions decisions;

	@Autowired
	private ReminderText reminderText;

	/**
	 * The module's own searches do not fit: one stops at the page size of REST, the other goes by the end of the
	 * appointment.
	 *
	 * @return the uuids of the Scheduled appointments that start from a time and before another, one list for
	 *         each client, the earliest first
	 */
	@Transactional(readOnly = true)
	public Collection<List<String>> scheduled(final Date from, final Date before) {
		return sessionFactory.getCurrentSession().doReturningWork(new ReturningWork<Collection<List<String>>>() {

			@Override
			public Collection<List<String>> execute(Connection connection) throws SQLException {
				Map<Integer, List<String>> clients = new LinkedHashMap<Integer, List<String>>();
				try (PreparedStatement select = connection.prepareStatement("SELECT patient_id, uuid "
				        + "FROM patient_appointment WHERE voided = ? AND status = ? AND start_date_time >= ? "
				        + "AND start_date_time < ? ORDER BY start_date_time, patient_appointment_id")) {
					select.setBoolean(1, false);
					select.setString(2, AppointmentStatus.Scheduled.name());
					select.setTimestamp(3, new Timestamp(from.getTime()));
					select.setTimestamp(4, new Timestamp(before.getTime()));
					try (ResultSet found = select.executeQuery()) {
						while (found.next()) {
							clients.computeIfAbsent(found.getInt(1), key -> new ArrayList<String>()).add(found.getString(2));
						}
					}
				}
				return clients.values();
			}
		});
	}

	/**
	 * Reads the appointment and the client again, decides, and writes the text. Call it right before sending.
	 *
	 * @param from with before: the day the reminder is for; an appointment that was moved away from it is refused
	 */
	@Transactional(readOnly = true)
	public Prepared prepare(String uuid, Date from, Date before, Date now) {
		// Without this the session would answer with what it read for the list, or for the client's last check.
		Context.clearSession();
		Appointment appointment = load(uuid);
		ReminderDecision decision = decisions.decide(appointment == null ? null : appointment.getPatient(), appointment, now);
		if (!decision.isAllowed()) {
			return new Prepared(decision.getReason().name(), null, null, null);
		}
		Date start = appointment.getStartDateTime();
		if (start.before(from) || !start.before(before)) {
			return new Prepared(ReminderReason.APPOINTMENT_NOT_SCHEDULED.name(), null, null, null);
		}
		try {
			return new Prepared(null, start, decision.getPhoneNumber(), reminderText.forAppointment(appointment));
		}
		catch (IllegalStateException e) {
			return new Prepared(TEXT_NOT_USABLE, null, null, null);
		}
	}

	/** Overridden in tests, which have the table but not the module's mapping. */
	protected Appointment load(String uuid) {
		return Context.getService(AppointmentsService.class).getAppointmentByUuid(uuid);
	}
}
