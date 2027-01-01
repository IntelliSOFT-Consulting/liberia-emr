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
import org.openmrs.Patient;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;

/**
 * A visit in which something was recorded is not voided, because core would void its encounters with it (LE-351). The
 * answer is the same for every such visit and every user. A super user may still do it. A visit without encounters, or
 * whose encounters are voided already, is voided as before, and so is one whose encounters were moved to another visit.
 *
 * <p>The same holds for a client. REST deletes one by voiding each visit first, every call in a transaction of its own, and
 * gives the visits {@link #WITH_CLIENT} as the reason. So the whole client is checked at the first visit, before anything
 * is voided. Once two records are merged, the one that is voided holds no encounter any more.
 */
final class VisitVoids implements MethodInterceptor {
	static final String REFUSED = "This visit cannot be deleted. Ask a system administrator.";
	static final String CLIENT_REFUSED = "This client cannot be deleted. Ask a system administrator.";
	/** The reason that {@code PatientResource1_9.delete} of webservices.rest gives. */
	static final String WITH_CLIENT = "Patient deleted";

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Object named = invocation.getArguments()[0];
		if (named == null || !limited()) { return invocation.proceed(); }
		// Without the privilege core refuses the call, and says so.
		if (named instanceof Patient) {
			if (Context.hasPrivilege(PrivilegeConstants.DELETE_PATIENTS)) { checkClient((Patient) named); }
		}
		else if (Context.hasPrivilege(PrivilegeConstants.DELETE_VISITS)) {
			Object[] sent = invocation.getArguments();
			if (named instanceof Visit && ((Visit) named).getPatient() != null && sent.length > 1 && WITH_CLIENT.equals(sent[1])) {
				// Otherwise the visits would be gone before core refuses to void the client.
				if (!Context.hasPrivilege(PrivilegeConstants.DELETE_PATIENTS)) {
					throw new APIAuthenticationException("Privileges required: " + PrivilegeConstants.DELETE_PATIENTS);
				}
				checkClient(((Visit) named).getPatient());
			}
			check("e.visit.uuid", named instanceof Visit ? ((Visit) named).getUuid() : named, "visit", REFUSED);
		}
		return invocation.proceed();
	}

	private static boolean limited() {
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		return user == null || !user.isSuperUser();
	}

	private static void checkClient(Patient client) { check("e.patient.uuid", client.getUuid(), "client", CLIENT_REFUSED); }

	/** Counted past the services, which would leave out what the user may not read. Flushed first, so a moved encounter counts where it is now. */
	private static void check(String holder, Object key, String what, String refused) {
		Number held = (Number) Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession()
		        .createQuery("select count(e) from Encounter e where e.voided = false and " + holder + " = :uuid")
		        .setParameter("uuid", key).uniqueResult();
		if (held.longValue() == 0) { return; }
		Errors errors = new BindException(key, what);
		errors.reject("liberiaemr." + what + ".holdsRecords", refused);
		throw new ValidationException(refused, errors);
	}
}
