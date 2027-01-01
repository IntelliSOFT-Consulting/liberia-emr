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

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.atomic.AtomicBoolean;

import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.programs.ProgramAutoCloseTask;
import org.openmrs.module.liberiaemr.sms.SmsConsent;
import org.openmrs.module.liberiaemr.sms.SmsGatewayService;
import org.openmrs.module.liberiaemr.sms.SmsPurpose;
import org.openmrs.module.liberiaemr.sms.SmsRequest;
import org.openmrs.module.liberiaemr.sms.SmsResult;
import org.openmrs.module.liberiaemr.sms.SmsStatus;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Sends the appointment reminders of a facility (LE-16): docs/metadata-specs/appointments.md, section 5.5. Off by
 * default. {@link ReminderSenderTask} calls {@link #run} every few minutes. Each call looks at everybody who is
 * due, so a message that had to wait, a new appointment and a changed answer are picked up by the next call. That
 * nobody gets a message twice rests on the gateway's record, not on anything remembered here.
 * <p>
 * It needs no proxy privilege to run: the scheduler runs a task as the daemon, which may read everything.
 */
@Component("liberiaemr.ReminderSender")
public class ReminderSender {

	static final String TOO_LATE = "TOO_LATE";

	static final String WINDOW_ENDED = "WINDOW_ENDED";

	private static final int DAYS_KEPT = 7;

	private static final Logger log = LoggerFactory.getLogger(ReminderSender.class);

	@Autowired
	private ReminderAppointments appointments;

	@Autowired
	private SmsGatewayService gateway;

	@Autowired
	private ReminderText text;

	private Clock clock = Clock.systemUTC();

	private final AtomicBoolean running = new AtomicBoolean();

	/** By the day of the appointments. In memory: the next call after a restart counts the open day again. */
	private final TreeMap<LocalDate, ReminderCount> counts = new TreeMap<LocalDate, ReminderCount>();

	private LocalDate warned;

	/** One call of the scheduled task. It does nothing while the job is off or outside the sending window. */
	public void run() {
		if (!running.compareAndSet(false, true)) {
			return;
		}
		try {
			finishCounts();
			ReminderSettings settings = settings();
			if (!settings.isEnabled()) {
				return;
			}
			// A wrong setting is named at any hour. The rest is only looked at when something could be sent.
			if (settings.getProblems().isEmpty() && !settings.isOpen(now().toLocalTime())) {
				return;
			}
			List<String> problems = problems(settings, gateway.getStatus());
			if (!problems.isEmpty()) {
				warn(problems);
				return;
			}
			sendDue(settings);
		}
		finally {
			running.set(false);
		}
	}

	private void sendDue(ReminderSettings settings) {
		ZonedDateTime started = now();
		LocalDate day = started.toLocalDate().plusDays(settings.getDaysBefore());
		Date from = Date.from(day.atStartOfDay(ReminderDecisions.ZONE).toInstant());
		Date before = Date.from(day.plusDays(1).atStartOfDay(ReminderDecisions.ZONE).toInstant());
		ReminderCount count = new ReminderCount(day, started.with(settings.getUntil()), started.toInstant());
		String stopped = null;
		Collection<List<String>> clients = appointments.scheduled(from, before);
		for (List<String> client : clients) {
			count.due();
			stopped = remind(client, day, from, before, count, stopped);
		}
		synchronized (counts) {
			counts.put(day, count);
			while (counts.size() > DAYS_KEPT) {
				counts.pollFirstEntry();
			}
		}
	}

	/**
	 * One message for a client and a day is enough, for the first appointment that may be reminded: the client
	 * comes once.
	 *
	 * @param stopped why nothing more can be sent in this call, or null
	 * @return the same for the next client
	 */
	private String remind(List<String> client, LocalDate day, Date from, Date before, ReminderCount count,
	        String stopped) {
		String reason = null;
		try {
			List<String> order = new ArrayList<String>(client);
			for (String uuid : client) {
				SmsResult earlier = gateway.find(SmsPurpose.APPOINTMENT_REMINDER, key(uuid, day));
				if (earlier != null && earlier.getStatus() != SmsStatus.TRY_LATER) {
					return count(earlier, count, stopped);
				}
				if (earlier != null) {
					// The message that was begun is the one to go on with, if it still may go.
					order.remove(uuid);
					order.add(0, uuid);
				}
			}
			for (String uuid : order) {
				ReminderAppointments.Prepared prepared = appointments.prepare(uuid, from, before, Date.from(clock.instant()));
				String refused = prepared.reason != null ? prepared.reason : tooLate(prepared.start) ? TOO_LATE : null;
				if (refused != null) {
					reason = reason == null ? refused : reason;
					continue;
				}
				if (stopped == null) {
					stopped = stopped();
				}
				if (stopped != null) {
					count.waiting(stopped);
					return stopped;
				}
				return count(gateway.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, key(uuid, day),
				        prepared.phoneNumber, prepared.text, SmsConsent.given())), count, null);
			}
		}
		catch (RuntimeException e) {
			// The class only, and not which client: a message could repeat a value of the record.
			log.warn("An appointment reminder could not be prepared or sent ({})", e.getClass().getName());
			reason = ReminderReason.CHECK_FAILED.name();
		}
		count.notSent(reason);
		return stopped;
	}

	private static String key(String uuid, LocalDate day) {
		return "reminder:" + uuid + ":" + day;
	}

	private boolean tooLate(Date start) {
		return clock.instant().plusSeconds(settings().getMinimumHours() * 3600L).isAfter(start.toInstant());
	}

	/** The switch and the clock are read before every message: a long list must not run on into the evening. */
	private String stopped() {
		ReminderSettings settings = settings();
		if (!settings.isEnabled()) {
			return SmsResult.REASON_OFF;
		}
		return settings.isOpen(now().toLocalTime()) ? null : WINDOW_ENDED;
	}

	/** @return why the next client need not be offered in this call, or null */
	private static String count(SmsResult result, ReminderCount count, String stopped) {
		String reason = result.getReason();
		switch (result.getStatus()) {
			case ACCEPTED:
				count.sent();
				return stopped;
			case SENDING:
			case UNKNOWN:
				count.unknown();
				return stopped;
			case TRY_LATER:
				count.waiting(SmsStatus.TRY_LATER.name());
				return stopped;
			case NOT_SENT:
				if (SmsResult.REASON_WAITING.equals(reason)) {
					count.waiting(SmsStatus.TRY_LATER.name());
					return stopped;
				}
				if (SmsResult.REASON_LIMIT.equals(reason) || SmsResult.REASON_OFF.equals(reason)
				        || SmsResult.REASON_NOT_CONFIGURED.equals(reason)) {
					count.waiting(reason);
					return reason;
				}
				count.notSent(reason);
				return stopped;
			default:
				count.notSent(result.getStatus().name());
				return stopped;
		}
	}

	/** Everything that keeps this server from sending, whether or not the job is on. */
	private List<String> problems(ReminderSettings settings, Map<String, Object> gatewayStatus) {
		List<String> problems = new ArrayList<String>(settings.getProblems());
		if (!isFacility()) {
			problems.add("Only a facility server sends reminders: " + ProgramAutoCloseTask.INSTANCE_ROLE_VARIABLE
			        + " is not facility");
		}
		if (!Boolean.TRUE.equals(gatewayStatus.get("enabled"))) {
			problems.add("The SMS gateway is off: liberiaemr.sms.enabled is not true");
		}
		for (Object problem : (Collection<?>) gatewayStatus.get("problems")) {
			problems.add("SMS gateway: " + problem);
		}
		try {
			text.check();
		}
		catch (IllegalStateException e) {
			problems.add(e.getMessage());
		}
		return problems;
	}

	/** Once a day, so that a server that is half set up says so and does not fill its log. */
	private void warn(List<String> problems) {
		LocalDate today = now().toLocalDate();
		if (!today.equals(warned)) {
			warned = today;
			log.warn("Appointment reminders are on, but none can be sent: {}", problems);
		}
	}

	private void finishCounts() {
		synchronized (counts) {
			for (ReminderCount count : counts.values()) {
				if (count.finish(clock.instant())) {
					log.info("Appointment reminders for {}: {}", count.getAppointmentDay(), count);
				}
			}
		}
	}

	/**
	 * For an administrator: the settings, what is missing, and the counts of the last days, the newest first. No
	 * name, number or appointment. The caller checks the privilege; reading the settings is part of it.
	 */
	public Map<String, Object> getStatus() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		Context.addProxyPrivilege(PrivilegeConstants.GET_LOCATIONS);
		try {
			ReminderSettings settings = settings();
			Map<String, Object> gatewayStatus = gateway.getStatus();
			List<String> problems = problems(settings, gatewayStatus);
			Map<String, Object> status = new LinkedHashMap<String, Object>();
			status.put("enabled", settings.isEnabled());
			status.put("daysBefore", settings.getDaysBefore());
			status.put("sendFrom", settings.getFrom().toString());
			status.put("sendUntil", settings.getUntil().toString());
			status.put("minimumHoursBefore", settings.getMinimumHours());
			status.put("problems", problems);
			// True with the provider log too: "sent" then counts messages that went nowhere.
			status.put("sendsNothing", !settings.isEnabled() || !problems.isEmpty()
			        || Boolean.TRUE.equals(gatewayStatus.get("sendsNothing")));
			List<Map<String, Object>> days = new ArrayList<Map<String, Object>>();
			synchronized (counts) {
				for (ReminderCount count : counts.descendingMap().values()) {
					days.add(count.toMap());
				}
			}
			status.put("days", days);
			return status;
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_LOCATIONS);
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	private ZonedDateTime now() {
		return clock.instant().atZone(ReminderDecisions.ZONE);
	}

	private static ReminderSettings settings() {
		return new ReminderSettings(Context.getAdministrationService());
	}

	/** Anything but facility is a no: central has no appointments of its own, and must never remind. */
	protected boolean isFacility() {
		String role = System.getenv(ProgramAutoCloseTask.INSTANCE_ROLE_VARIABLE);
		return role != null && "facility".equalsIgnoreCase(role.trim());
	}

	/** For tests. */
	void setClock(Clock clock) {
		this.clock = clock;
	}

	void setAppointments(ReminderAppointments appointments) {
		this.appointments = appointments;
	}
}
