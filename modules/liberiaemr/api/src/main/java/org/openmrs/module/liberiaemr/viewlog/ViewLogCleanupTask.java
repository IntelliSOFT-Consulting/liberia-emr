/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.viewlog;

import java.util.Date;
import java.util.concurrent.TimeUnit;

import org.openmrs.api.context.Context;
import org.openmrs.scheduler.SchedulerService;
import org.openmrs.scheduler.TaskDefinition;
import org.openmrs.scheduler.tasks.AbstractTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Once a day, removes the lines of the log of opened records that are older than the retention setting. Without one it does nothing. */
public class ViewLogCleanupTask extends AbstractTask {

	public static final String NAME = "LiberiaEMR View Log Clean-up";

	/** Three months, as the MOH ICT SOP asks for (control C2). */
	static final int SHORTEST_DAYS = 90;

	private static final Logger log = LoggerFactory.getLogger(ViewLogCleanupTask.class);

	@Override
	public void execute() {
		try {
			run(Context.getRegisteredComponent("liberiaemr.ViewLogStore", ViewLogStore.class), new Date());
		}
		catch (Exception e) {
			log.error("The clean-up of the log of opened records stopped", e);
		}
	}

	static int run(ViewLogStore store, Date now) {
		int days = store.number(ViewLogStore.GP_RETENTION_DAYS, 0);
		if (days == 0) {
			return 0;
		}
		if (days < SHORTEST_DAYS) {
			log.error("{} is {}. Fewer than {} days are not allowed, so nothing is removed", ViewLogStore.GP_RETENTION_DAYS, days, SHORTEST_DAYS);
			return 0;
		}
		Date before = new Date(now.getTime() - TimeUnit.DAYS.toMillis(days));
		store.noteCleanup(before, days);
		int removed = 0;
		for (int some = store.clean(before); some > 0; some = store.clean(before)) {
			removed += some;
		}
		log.info("The log of opened records: {} lines older than {} days were removed", removed, days);
		return removed;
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
			task.setDescription("Removes old lines of the log of opened records, when a retention is set");
			task.setTaskClass(ViewLogCleanupTask.class.getName());
			task.setStartTime(new Date());
			task.setRepeatInterval(TimeUnit.DAYS.toSeconds(1));
			task.setStartOnStartup(true);
			task.setStarted(true);
			scheduler.saveTaskDefinition(task);
			scheduler.scheduleTask(task);
		}
		catch (Exception e) {
			log.error("Failed to schedule the clean-up of the log of opened records", e);
		}
	}
}
