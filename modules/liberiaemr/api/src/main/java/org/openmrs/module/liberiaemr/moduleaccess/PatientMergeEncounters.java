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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.openmrs.EncounterType;
import org.openmrs.Privilege;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;

/**
 * A merge moves every encounter of the client, also those that the user may not read (LE-351). Core lists and saves the
 * encounters as the user, so without this an encounter with a view privilege would stay on the record that is merged away.
 *
 * <p>For the length of the merge the thread holds the privileges of the modules and of the encounter types. Core asks the
 * roles of the user for the privileges of an encounter type, and a proxy does not count there, so the types are also read
 * without them in this session. They are marked read-only meanwhile and are never written. Nothing is returned to the user.
 */
final class PatientMergeEncounters implements MethodInterceptor {
	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		User user = Context.getAuthenticatedUser();
		// Core refuses everybody else. A merge edits one client and voids the other.
		if (user == null || user.isSuperUser() || !ModulePrivileges.own(PrivilegeConstants.EDIT_PATIENTS)
		        || !ModulePrivileges.own(PrivilegeConstants.DELETE_PATIENTS)) {
			return invocation.proceed();
		}
		Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
		List<OpenType> opened = new ArrayList<>();
		List<String> proxied = new ArrayList<>();
		try {
			Set<String> needed = new LinkedHashSet<>();
			for (ModuleAccess module : ModuleAccess.values()) {
				if (!module.clinical()) { continue; }
				needed.addAll(module.readPrivileges());
				needed.addAll(module.writePrivileges());
			}
			for (Object type : session.createQuery("from EncounterType t where t.viewPrivilege is not null or t.editPrivilege is not null")
			        .setHibernateFlushMode(FlushMode.MANUAL).list()) {
				OpenType open = new OpenType(session, (EncounterType) type);
				opened.add(open);
				open.names(needed);
				open.open();
			}
			for (String privilege : needed) {
				if (ModulePrivileges.own(privilege)) { continue; }
				Context.addProxyPrivilege(privilege);
				proxied.add(privilege);
			}
			return invocation.proceed();
		}
		finally {
			for (String privilege : proxied) { Context.removeProxyPrivilege(privilege); }
			for (OpenType type : opened) { type.close(); }
		}
	}

	/** An encounter type without its privileges, in this session only. */
	private static final class OpenType {
		private final Session session;
		private final EncounterType type;
		private final Privilege view;
		private final Privilege edit;
		private final boolean readOnly;

		OpenType(Session session, EncounterType type) {
			this.session = session;
			this.type = type;
			view = type.getViewPrivilege();
			edit = type.getEditPrivilege();
			readOnly = session.isReadOnly(type);
		}

		void names(Set<String> names) {
			if (view != null) { names.add(view.getPrivilege()); }
			if (edit != null) { names.add(edit.getPrivilege()); }
		}

		void open() {
			session.setReadOnly(type, true);
			type.setViewPrivilege(null);
			type.setEditPrivilege(null);
		}

		void close() {
			type.setViewPrivilege(view);
			type.setEditPrivilege(edit);
			if (session.isOpen() && session.contains(type)) { session.setReadOnly(type, readOnly); }
		}
	}
}
