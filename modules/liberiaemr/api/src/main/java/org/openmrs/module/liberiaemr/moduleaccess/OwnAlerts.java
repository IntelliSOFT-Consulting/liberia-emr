/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.HibernateUtil;
import org.openmrs.notification.Alert;
import org.openmrs.notification.AlertRecipient;
import org.openmrs.notification.AlertService;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * A user reads their own alerts, and a user with Manage Alerts reads all of them. This applies to every user, not
 * only to the matrix roles. An alert that is not the user's own is answered as one that does not exist.
 *
 * <p>Scheduled jobs, and code that adds Manage Alerts for its own call, read all alerts as before. Saving and
 * deleting stay on the Manage Alerts check of OpenMRS.
 */
public final class OwnAlerts implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(OwnAlerts.class);

	/**
	 * As OpenMRS lists them, the last changed first, and then the newest first. OpenMRS leaves the order of alerts that
	 * were never changed to the database, so that two pages could hold the same alert.
	 */
	private static final Comparator<Alert> LAST_CHANGED_FIRST = Comparator
	        .comparing(Alert::getDateChanged, Comparator.nullsLast(Comparator.<Date> reverseOrder()))
	        .thenComparing(Alert::getAlertId, Comparator.reverseOrder());

	private OwnAlerts() { }

	static void install() {
		Object proxy = Context.getService(AlertService.class);
		if (!(proxy instanceof Advised)) {
			log.error("Module access could not advise alert reads");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new OwnAlerts()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				return method.getName().startsWith("get");
			}
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		// OpenMRS itself refuses a caller who is not signed in.
		if (readsAll() || Context.getAuthenticatedUser() == null) { return invocation.proceed(); }
		Object[] args = invocation.getArguments();
		if ("getAllAlerts".equals(invocation.getMethod().getName())) {
			// Asked for this user, so that the alerts of others are not loaded, counted, or paged.
			boolean includeExpired = args.length > 0 && (Boolean) args[0];
			List<Alert> alerts = new ArrayList<>();
			for (Alert alert : Context.getAlertService().getAlerts(Context.getAuthenticatedUser(), true, includeExpired)) {
				// This query goes through the recipients and can give Hibernate proxies, which core 2.6 cannot validate.
				alerts.add(HibernateUtil.getRealObjectFromProxy(alert));
			}
			alerts.sort(LAST_CHANGED_FIRST);
			return alerts;
		}
		return own(invocation.proceed());
	}

	/** Whether the caller reads every alert, with all of its recipients. */
	public static boolean readsAll() { return Context.hasPrivilege(PrivilegeConstants.MANAGE_ALERTS); }

	/** The recipients that the caller may see. A copy: OpenMRS deletes a recipient that is taken out of the alert's own set. */
	public static Set<AlertRecipient> visibleRecipients(Alert alert) {
		Set<AlertRecipient> visible = new LinkedHashSet<>();
		if (alert.getRecipients() == null) { return visible; }
		boolean all = readsAll();
		for (AlertRecipient recipient : alert.getRecipients()) {
			if (all || isCaller(recipient.getRecipient())) { visible.add(recipient); }
		}
		return visible;
	}

	private static Object own(Object result) {
		if (result instanceof Alert) { return visibleRecipients((Alert) result).isEmpty() ? null : result; }
		if (!(result instanceof Collection)) { return result; }
		List<Object> kept = new ArrayList<>();
		for (Object alert : (Collection<?>) result) {
			if (own(alert) != null) { kept.add(alert); }
		}
		return kept;
	}

	private static boolean isCaller(User user) {
		User caller = Context.getAuthenticatedUser();
		return caller != null && user != null && caller.getUserId() != null && caller.getUserId().equals(user.getUserId());
	}
}
