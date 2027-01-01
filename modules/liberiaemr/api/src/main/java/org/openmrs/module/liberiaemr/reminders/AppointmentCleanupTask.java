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

import java.util.Date;
import java.util.concurrent.atomic.AtomicBoolean;

import org.openmrs.api.context.Context;
import org.openmrs.module.appointments.model.AppointmentStatus;
import org.openmrs.scheduler.SchedulerService;
import org.openmrs.scheduler.TaskDefinition;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs {@link AppointmentCleanup} every ten minutes on every server, whether or not reminders are on. It is not a
 * listener: it also sees records that were written without an event, makes up for the time the server was off, and adds
 * nothing to the time a form takes to save.
 */
public class AppointmentCleanupTask extends AbstractTask {

	public static final String NAME = "LiberiaEMR Appointment Clean-up";

	static final long INTERVAL_SECONDS = 600;

	private static final Logger log = LoggerFactory.getLogger(AppointmentCleanupTask.class);

	private static final AtomicBoolean RUNNING = new AtomicBoolean();

	@Override
	public void execute() {
		if (!RUNNING.compareAndSet(false, true)) {
			return;
		}
		try {
			run(Context.getRegisteredComponent("liberiaemr.AppointmentCleanup", AppointmentCleanup.class), new Date());
		}
		catch (Exception e) {
			// Not its message: that may repeat a value of a record.
			log.error("The appointment clean-up stopped ({})", e.getClass().getName());
		}
		finally {
			RUNNING.set(false);
		}
	}

	/** One short transaction for each appointment, so that no lock is held for long and one failure stops no other. */
	static void run(AppointmentCleanup cleanup, Date now) {
		int cancelled = 0;
		int restored = 0;
		for (String uuid : cleanup.due(now)) {
			try {
				AppointmentStatus status;
				synchronized (AppointmentCleanup.BOOKING) {
					status = cleanup.apply(uuid, now);
				}
				if (status == AppointmentStatus.Cancelled) {
					cancelled++;
				} else if (status != null) {
					restored++;
				}
			}
			catch (RuntimeException e) {
				log.warn("An appointment could not be changed ({})", e.getClass().getName());
			}
		}
		if (cancelled + restored > 0) {
			// Counts only. Which ones, or why, would tell on a client.
			log.info("Appointment clean-up: {} cancelled, {} restored", cancelled, restored);
		}
	}

	/** Creates the task on first start. */
	public static void schedule() {
		try {
			SchedulerService scheduler = Context.getSchedulerService();
			if (scheduler.getTaskByName(NAME) != null) {
				return;
			}
			TaskDefinition task = new TaskDefinition();
			task.setName(NAME);
			task.setDescription("Cancels future appointments that are no longer needed");
			task.setTaskClass(AppointmentCleanupTask.class.getName());
			task.setStartTime(new Date());
			task.setRepeatInterval(INTERVAL_SECONDS);
			task.setStartOnStartup(true);
			task.setStarted(true);
			scheduler.saveTaskDefinition(task);
			scheduler.scheduleTask(task);
			log.info("Appointment clean-up task scheduled every {}s", INTERVAL_SECONDS);
		}
		catch (Exception e) {
			log.error("Failed to schedule the appointment clean-up task", e);
		}
	}
}
