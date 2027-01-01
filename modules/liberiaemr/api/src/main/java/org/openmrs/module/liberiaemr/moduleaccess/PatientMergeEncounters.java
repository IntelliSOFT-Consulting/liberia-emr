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
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.openmrs.EncounterType;
import org.openmrs.Patient;
import org.openmrs.Privilege;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;

/**
 * A merge moves every encounter of the client, also those that the user may not read (LE-351). Core lists and saves the
 * encounters as the user, so without this an encounter with a view privilege would stay on the record that is merged away.
 *
 * <p>Core asks the roles of the user for the privileges of an encounter type, so for the length of the merge the types are
 * read without them in this Hibernate session. They are marked read-only meanwhile and are never written. This module's own
 * checks ask {@link #running}. It belongs to this thread: a temporary privilege would belong to the user context, which other
 * requests of the same browser session can share. Nothing is returned to the user.
 */
final class PatientMergeEncounters implements MethodInterceptor {
	private static final ThreadLocal<Boolean> RUNNING = new ThreadLocal<>();

	/** True on the thread that is merging, until the merge returns. */
	static boolean running() { return RUNNING.get() != null; }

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
		Boolean before = RUNNING.get();
		try {
			for (Object type : session.createQuery("from EncounterType t where t.viewPrivilege is not null or t.editPrivilege is not null")
			        .setHibernateFlushMode(FlushMode.MANUAL).list()) {
				OpenType open = new OpenType(session, (EncounterType) type);
				opened.add(open);
				open.open();
			}
			RUNNING.set(Boolean.TRUE);
			return invocation.proceed();
		}
		finally {
			if (before == null) { RUNNING.remove(); }
			for (OpenType type : opened) { type.close(); }
		}
	}

	/**
	 * Holds the clients from the first moment of the merge, as {@code MedicationChart} and {@code Imaging} do for a save. Without it, a
	 * dose or a result that is saved while the merge runs could stay on the record that is merged away. It runs inside the
	 * transaction of the merge, before anything there is read. In the order of their numbers, so that two merges cannot wait for each other.
	 */
	static final class Lock implements MethodInterceptor {
		@Override
		public Object invoke(MethodInvocation invocation) throws Throwable {
			Set<Integer> clients = new TreeSet<>();
			for (Object argument : invocation.getArguments()) {
				for (Object client : argument instanceof Collection ? (Collection<?>) argument : Collections.singletonList(argument)) {
					if (client instanceof Patient && ((Patient) client).getPatientId() != null) { clients.add(((Patient) client).getPatientId()); }
				}
			}
			Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
			for (Integer client : clients) {
				session.createNativeQuery("select person_id from person where person_id = :id for update").setParameter("id", client)
				        .setHibernateFlushMode(FlushMode.MANUAL).list();
			}
			return invocation.proceed();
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
