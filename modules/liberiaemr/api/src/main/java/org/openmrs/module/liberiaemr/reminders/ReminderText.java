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

import java.text.Normalizer;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

import org.openmrs.Location;
import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.Appointment;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.springframework.stereotype.Component;

/**
 * The words of an appointment reminder: the facility, the date and the time, and nothing else, whoever's phone
 * it is (LE-16). The wording is a setting, but only these three can be put into it. The name used is that of
 * the facility, never of the clinic or ward that was booked, because that would name the service.
 */
@Component("liberiaemr.ReminderText")
public class ReminderText {

	/** The wording, with {facility}, {date} and {time}. */
	public static final String GP_TEMPLATE = "liberiaemr.reminders.messageTemplate";

	/** One SMS in the basic (GSM-7) alphabet. */
	public static final int MAX_LENGTH = 160;

	/** A facility name cut shorter than this would no longer say where to go. */
	private static final int MIN_FACILITY_LENGTH = 30;

	private static final String FACILITY = "{facility}";

	private static final String DATE = "{date}";

	private static final String TIME = "{time}";

	/** The characters that ASCII and the basic alphabet share. Each takes one place of the 160. */
	private static final String PLAIN = " !\"#$%&'()*+,\\-./0-9:;<=>?@A-Z_a-z";

	private static final Pattern NOT_PLAIN = Pattern.compile("[^" + PLAIN + "]");

	private static final DateTimeFormatter DATE_FORMAT = DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.ENGLISH);

	private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);

	/**
	 * @return the finished text
	 * @throws IllegalStateException when the wording or the facility is not usable; then nothing may be sent
	 */
	public String forAppointment(Appointment appointment) {
		Location facility = facility();
		if (appointment.getLocation() != null && !isIn(appointment.getLocation(), facility)) {
			throw new IllegalStateException("The appointment is not at this facility");
		}
		return build(Context.getAdministrationService().getGlobalProperty(GP_TEMPLATE), facility.getName(),
		    appointment.getStartDateTime());
	}

	/** @throws IllegalStateException when no reminder can be written on this server; it names the setting, not a client */
	public void check() {
		build(Context.getAdministrationService().getGlobalProperty(GP_TEMPLATE), facility().getName(), new Date());
	}

	private static Location facility() {
		String facilityUuid = FacilityList.facilityLocationUuid();
		Location facility = facilityUuid == null ? null : Context.getLocationService().getLocationByUuid(facilityUuid);
		if (facility == null) {
			throw new IllegalStateException("This server does not know which facility it is");
		}
		return facility;
	}

	private static boolean isIn(Location place, Location facility) {
		// The limit only ends a loop in the parents.
		for (int level = 0; place != null && level < 20; level++) {
			if (facility.getUuid().equals(place.getUuid())) {
				return true;
			}
			place = place.getParentLocation();
		}
		return false;
	}

	static String build(String template, String facilityName, Date start) {
		if (template == null || start == null) {
			throw new IllegalStateException("The reminder has no wording or no date");
		}
		for (String part : new String[] { FACILITY, DATE, TIME }) {
			if (template.split(Pattern.quote(part), -1).length != 2) {
				throw new IllegalStateException("The reminder wording must hold " + part + " once");
			}
		}
		if (NOT_PLAIN.matcher(template.replace(FACILITY, "").replace(DATE, "").replace(TIME, "")).find()) {
			throw new IllegalStateException("The reminder wording may hold only plain letters, digits and punctuation, "
			        + "and {facility}, {date} and {time}");
		}
		ZonedDateTime when = new Date(start.getTime()).toInstant().atZone(ReminderDecisions.ZONE);
		String text = template.trim().replace(DATE, DATE_FORMAT.format(when)).replace(TIME, TIME_FORMAT.format(when));
		int room = MAX_LENGTH - (text.length() - FACILITY.length());
		if (room < MIN_FACILITY_LENGTH) {
			throw new IllegalStateException("The reminder wording is too long for one SMS");
		}
		String facility = plain(facilityName);
		if (facility.isEmpty()) {
			throw new IllegalStateException("The facility has no name to show");
		}
		return text.replace(FACILITY, facility.length() <= room ? facility : facility.substring(0, room).trim());
	}

	/** Accents are dropped: one letter outside the basic alphabet cuts an SMS to 70 characters. */
	private static String plain(String name) {
		if (name == null) {
			return "";
		}
		String plain = Normalizer.normalize(name, Normalizer.Form.NFD).replaceAll("\\p{M}", "").replace('\u2019', '\'')
		        .replace('\u2013', '-');
		return NOT_PLAIN.matcher(plain).replaceAll(" ").replaceAll(" +", " ").trim();
	}
}
