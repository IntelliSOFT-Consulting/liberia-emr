/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import java.io.Serializable;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpSession;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;

/**
 * The one patient whose sensitive values this session may see, and until when (ADR 0016). It is kept in
 * the web session, so logging out ends it, and it names its user, so the next user of a session that was
 * not closed does not inherit it. A new reveal replaces the last one.
 */
public final class SensitiveReveals {
	private static final String ATTRIBUTE = SensitiveReveals.class.getName();

	private static final class Reveal implements Serializable {
		private static final long serialVersionUID = 1L;
		private final String user;
		private final String patient;
		private final long until;

		private Reveal(String user, String patient, long until) {
			this.user = user;
			this.patient = patient;
			this.until = until;
		}
	}

	private SensitiveReveals() { }

	public static boolean permitted() { return ModulePrivileges.own(SensitiveSettings.PRIVILEGE); }

	/** @param until when it ends, in milliseconds */
	public static void start(HttpServletRequest request, String patient, long until) {
		request.getSession(true).setAttribute(ATTRIBUTE, new Reveal(user(), patient, until));
	}

	public static void end(HttpServletRequest request) {
		HttpSession session = request.getSession(false);
		if (session != null) { session.removeAttribute(ATTRIBUTE); }
	}

	/** Milliseconds left for this patient, this user, and this session. 0 when the values are hidden. */
	public static long left(HttpServletRequest request, String patient) {
		HttpSession session = request.getSession(false);
		Object stored;
		try { stored = session == null ? null : session.getAttribute(ATTRIBUTE); }
		catch (IllegalStateException e) {
			// The session ended during this request.
			return 0;
		}
		if (!(stored instanceof Reveal) || patient == null) { return 0; }
		Reveal reveal = (Reveal) stored;
		long left = reveal.until - System.currentTimeMillis();
		// The privilege is read again, so taking it away ends a reveal at once.
		return left > 0 && patient.equals(reveal.patient) && reveal.user.equals(user()) && permitted() ? left : 0;
	}

	private static String user() {
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		return user == null ? "" : user.getUuid();
	}
}
