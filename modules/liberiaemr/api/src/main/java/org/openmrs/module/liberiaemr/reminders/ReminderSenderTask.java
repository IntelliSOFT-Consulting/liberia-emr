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

import org.openmrs.api.context.Context;
import org.openmrs.scheduler.SchedulerService;
import org.openmrs.scheduler.TaskDefinition;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Calls {@link ReminderSender} every ten minutes. The job is a daily one, but a message that has to wait for the
 * provider is offered again inside the window. Every server carries the task harmlessly: while the job is off, a
 * call reads a few cached settings and stops.
 */
public class ReminderSenderTask extends AbstractTask {

	public static final String NAME = "LiberiaEMR Appointment Reminders";

	static final long INTERVAL_SECONDS = 600;

	private static final Logger log = LoggerFactory.getLogger(ReminderSenderTask.class);

	@Override
	public void execute() {
		try {
			Context.getRegisteredComponent("liberiaemr.ReminderSender", ReminderSender.class).run();
		}
		catch (Exception e) {
			// Not its message: that may repeat a value of a record.
			log.error("The appointment reminders stopped ({})", e.getClass().getName());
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
			task.setDescription("Sends appointment reminders by SMS. Does nothing unless " + ReminderSettings.GP_ENABLED
			        + " is true");
			task.setTaskClass(ReminderSenderTask.class.getName());
			task.setStartTime(new Date());
			task.setRepeatInterval(INTERVAL_SECONDS);
			task.setStartOnStartup(true);
			task.setStarted(true);
			scheduler.saveTaskDefinition(task);
			scheduler.scheduleTask(task);
			log.info("Appointment reminder task scheduled every {}s", INTERVAL_SECONDS);
		}
		catch (Exception e) {
			log.error("Failed to schedule the appointment reminder task", e);
		}
	}
}
