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

import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;

import org.openmrs.Concept;
import org.openmrs.Patient;
import org.openmrs.PersonAttribute;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.appointments.model.AppointmentServiceDefinition;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.mfl.MflSettings;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Decides whether an appointment reminder may be sent (LE-16). The rules are interim, until the Ministry of
 * Health confirms them: docs/metadata-specs/appointments.md, section 5. It sends nothing.
 * <p>
 * Anything missing, unclear or unreadable means no. The caller needs Get Concepts and Get Global Properties,
 * which a scheduled task has; without them the answer is {@link ReminderReason#CHECK_FAILED}.
 */
@Component("liberiaemr.ReminderDecisions")
public class ReminderDecisions {

	/** Comma-separated UUIDs of the appointment services that may be reminded. Empty means none. */
	public static final String GP_ALLOWED_SERVICES = "liberiaemr.reminders.allowedServiceUuids";

	/** The answer to "May we send you appointment reminders by SMS?". */
	static final String AGREED = "var.personattributetypes.appointment-sms-agreed.uuid";

	static final String PHONE = "var.personattributetypes.telephone-number.uuid";

	static final String YES = "var.concept.ciel.yes.uuid";

	static final String NO = "var.concept.ciel.no.uuid";

	static final String NOT_ASKED = "var.concept.national.not-asked.uuid";

	static final int ADULT = 18;

	/**
	 * An estimated birth date counts from this age only. Ages that are guessed are often rounded to a
	 * multiple of five, so a client written down as 20 may be 17. Our own margin, not the Ministry's.
	 */
	static final int ADULT_IF_ESTIMATED = ADULT + 5;

	/** The time zone of every facility. */
	static final ZoneId ZONE = MflSettings.ZONE;

	private static final Logger log = LoggerFactory.getLogger(ReminderDecisions.class);

	/** @return never null; a failure to decide is a no */
	public ReminderDecision decide(Patient patient, Appointment appointment) {
		try {
			return decide(patient, appointment, new Date());
		}
		catch (RuntimeException e) {
			// Not its message: that may repeat a value of the record.
			log.warn("An appointment reminder could not be checked, so it is not allowed ({})", e.getClass().getName());
			return ReminderDecision.no(ReminderReason.CHECK_FAILED);
		}
	}

	ReminderDecision decide(Patient patient, Appointment appointment, Date now) {
		if (patient == null || appointment == null || appointment.getStartDateTime() == null) {
			return ReminderDecision.no(ReminderReason.CHECK_FAILED);
		}
		if (!Boolean.FALSE.equals(appointment.getVoided()) || appointment.getStatus() != AppointmentStatus.Scheduled) {
			return ReminderDecision.no(ReminderReason.APPOINTMENT_NOT_SCHEDULED);
		}
		if (!appointment.getStartDateTime().after(now)) {
			return ReminderDecision.no(ReminderReason.APPOINTMENT_NOT_AHEAD);
		}
		if (appointment.getPatient() == null || !patient.getUuid().equals(appointment.getPatient().getUuid())) {
			return ReminderDecision.no(ReminderReason.DIFFERENT_PATIENT);
		}
		if (!Boolean.FALSE.equals(patient.getVoided()) || !Boolean.FALSE.equals(patient.getPersonVoided())) {
			return ReminderDecision.no(ReminderReason.PATIENT_VOIDED);
		}
		if (!Boolean.FALSE.equals(patient.getDead()) || patient.getDeathDate() != null) {
			return ReminderDecision.no(ReminderReason.PATIENT_DEAD);
		}
		if (!serviceAllowed(appointment.getService())) {
			return ReminderDecision.no(ReminderReason.SERVICE_NOT_ALLOWED);
		}
		ReminderReason age = age(patient, appointment.getStartDateTime());
		if (age != ReminderReason.ALLOWED) {
			return ReminderDecision.no(age);
		}
		ReminderReason answer = answer(patient);
		if (answer != ReminderReason.ALLOWED) {
			return ReminderDecision.no(answer);
		}
		if (ReminderOutcomes.careEnded(patient, appointment)) {
			return ReminderDecision.no(ReminderReason.CARE_ENDED);
		}
		String phone = phone(patient);
		return phone == null ? ReminderDecision.no(ReminderReason.NO_PHONE) : ReminderDecision.yes(phone);
	}

	private static boolean serviceAllowed(AppointmentServiceDefinition service) {
		if (service == null || service.getUuid() == null || !Boolean.FALSE.equals(service.getVoided())) {
			return false;
		}
		String configured = Context.getAdministrationService().getGlobalProperty(GP_ALLOWED_SERVICES);
		return configured != null
		        && new HashSet<String>(Arrays.asList(configured.trim().split("[\\s,]+"))).contains(service.getUuid());
	}

	/** The age on the day of the appointment. A birthday counts from the start of that day. */
	private static ReminderReason age(Patient patient, Date appointment) {
		if (patient.getBirthdate() == null) {
			return ReminderReason.BIRTH_DATE_UNKNOWN;
		}
		// A birth date has no time: it is read as midnight in the server's own zone.
		LocalDate born = new java.sql.Date(patient.getBirthdate().getTime()).toLocalDate();
		LocalDate day = new Date(appointment.getTime()).toInstant().atZone(ZONE).toLocalDate();
		if (born.isAfter(day)) {
			return ReminderReason.BIRTH_DATE_UNKNOWN;
		}
		int years = Period.between(born, day).getYears();
		if (years < ADULT) {
			return ReminderReason.UNDER_18;
		}
		if (years < ADULT_IF_ESTIMATED && !Boolean.FALSE.equals(patient.getBirthdateEstimated())) {
			return ReminderReason.AGE_UNCERTAIN;
		}
		return ReminderReason.ALLOWED;
	}

	/** Records that came together can hold more than one answer. Then every one of them must be a yes. */
	private static ReminderReason answer(Patient patient) {
		Set<String> answers = values(patient, AGREED);
		if (answers.isEmpty()) {
			return ReminderReason.NOT_ASKED;
		}
		if (answers.contains(id(NO))) {
			return ReminderReason.REFUSED;
		}
		if (answers.contains(id(NOT_ASKED))) {
			return ReminderReason.NOT_ASKED;
		}
		return answers.equals(Collections.singleton(id(YES))) ? ReminderReason.ALLOWED : ReminderReason.CHECK_FAILED;
	}

	/** Whether it is a number that can be sent to is for the gateway to say. */
	private static String phone(Patient patient) {
		Set<String> numbers = values(patient, PHONE);
		String only = numbers.size() == 1 ? numbers.iterator().next() : "";
		return only.matches(".*[0-9].*") ? only : null;
	}

	static Set<String> values(Patient patient, String type) {
		String uuid = ContentUuids.get(type);
		Set<String> values = new LinkedHashSet<String>();
		for (PersonAttribute attribute : patient.getActiveAttributes()) {
			String value = attribute.getValue();
			if (uuid.equals(attribute.getAttributeType().getUuid()) && value != null && !value.trim().isEmpty()) {
				values.add(value.trim());
			}
		}
		return values;
	}

	/** A coded person attribute holds the id of its answer. */
	private static String id(String variable) {
		Concept concept = Context.getConceptService().getConceptByUuid(ContentUuids.get(variable));
		if (concept == null) {
			throw new IllegalStateException(variable + " is not a concept of this server");
		}
		return String.valueOf(concept.getConceptId());
	}
}
