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

import java.util.List;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.FlushMode;
import org.hibernate.SessionFactory;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.util.OpenmrsConstants;
import org.openmrs.util.PrivilegeConstants;

/**
 * A user who must change the password. An administrator marks the account with the user property that OpenMRS has
 * for it. The mark ends when the user chooses another password.
 */
public final class PasswordChange {
	/** Whether the server waits for the new password before it serves records: true or false. */
	public static final String GP_ENFORCED = "liberiaemr.passwordChange.enforced";
	private static final String MARK = OpenmrsConstants.USER_PROPERTY_CHANGE_PASSWORD;

	private PasswordChange() { }

	/** What this user object says. The one of a session is as old as the sign-in: see {@link #stored}. */
	public static boolean asked(User user) { return user != null && Boolean.parseBoolean(user.getUserProperty(MARK)); }

	/** What the database says now. Reads without flushing the caller's edits. */
	public static boolean stored(User user) {
		List<?> marks = factory().getCurrentSession()
		        .createNativeQuery("select property_value from user_property where user_id = :user and property = :mark")
		        .setParameter("user", user.getUserId()).setParameter("mark", MARK).setHibernateFlushMode(FlushMode.MANUAL)
		        .getResultList();
		return !marks.isEmpty() && Boolean.parseBoolean(String.valueOf(marks.get(0)));
	}

	public static boolean enforced() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try { return Boolean.parseBoolean(Context.getAdministrationService().getGlobalProperty(GP_ENFORCED, "false").trim()); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES); }
	}

	/** Ends the mark on this user object. */
	public static void done(User user) { user.removeUserProperty(MARK); }

	private static SessionFactory factory() { return Context.getRegisteredComponents(SessionFactory.class).get(0); }

	/** Whether this is the account of the caller. */
	private static boolean own(Object user) {
		User caller = Context.getAuthenticatedUser();
		return caller != null && user instanceof User && caller.getUserId().equals(((User) user).getUserId());
	}

	/**
	 * Ends the mark in the transaction of the change. Only for a caller who gave the old password, because OpenMRS
	 * has then checked it and has refused the same one again.
	 */
	static final class Changed implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Object result = invocation.proceed();
			Object[] sent = invocation.getArguments();
			User caller = Context.getAuthenticatedUser();
			boolean byCaller = sent.length == 2 ? sent[0] instanceof String : sent.length == 3 && sent[1] != null && own(sent[0]);
			if (byCaller && caller != null) { done(factory().getCurrentSession().get(User.class, caller.getUserId())); }
			return result;
		}
	}

	/** Saving one's own account keeps the mark as it is stored, whatever an open page still remembers. */
	static final class Saved implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Object saved = invocation.getArguments()[0];
			if (own(saved)) {
				if (stored((User) saved)) { ((User) saved).setUserProperty(MARK, "true"); }
				else { done((User) saved); }
			}
			return invocation.proceed();
		}
	}
}
