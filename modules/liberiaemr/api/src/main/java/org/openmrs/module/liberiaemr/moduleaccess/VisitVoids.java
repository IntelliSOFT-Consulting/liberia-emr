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

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.SessionFactory;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

/**
 * A visit in which something was recorded is not voided, because core would void its encounters with it (LE-351). The
 * answer is the same for every such visit and every user. A super user may still do it. A visit without encounters, or
 * whose encounters are voided already, is voided as before, and so is one whose encounters were moved to another visit.
 */
final class VisitVoids implements MethodInterceptor {
	static final String REFUSED = "This visit cannot be deleted, because something was recorded in it. Ask a system administrator.";

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Object named = invocation.getArguments()[0];
		// Without Delete Visits core refuses the call, and says so.
		if (named != null && limited() && Context.hasPrivilege(PrivilegeConstants.DELETE_VISITS)) { check(named); }
		return invocation.proceed();
	}

	private static boolean limited() {
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		return user == null || !user.isSuperUser();
	}

	/** Counted past the services, which would leave out what the user may not read. Flushed first, so a moved encounter counts where it is now. */
	private static void check(Object named) {
		boolean visit = named instanceof Visit;
		Object key = visit ? ((Visit) named).getUuid() : named;
		Number held = (Number) Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createQuery("select count(e) from Encounter e where e.voided = false and e.visit.uuid = :uuid")
		        .setParameter("uuid", key).uniqueResult();
		if (held.longValue() == 0) { return; }
		Errors errors = new BindException(named, "visit");
		errors.reject("liberiaemr.visit.holdsRecords", REFUSED);
		throw new ValidationException(REFUSED, errors);
	}
}
