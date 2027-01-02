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
import java.util.Arrays;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A merge moves every encounter of the client, also those that the user may not read (LE-351). Core lists and saves the
 * encounters as the user, so without this an encounter with a view privilege would stay on the record that is merged away.
 *
 * <p>Core asks the roles of the user for the privileges of an encounter type, so for the length of the merge the types are
 * read without them in this Hibernate session. They are marked read-only meanwhile and are never written. This module's own
 * checks ask {@link #running}. It belongs to this thread: a temporary privilege would belong to the user context, which other
 * requests of the same browser session can share. Nothing is returned to the user.
 *
 * <p>Since 2.8.9 core also moves the conditions, allergies and dispenses of the client, and asks for the privilege of each. Whoever may
 * merge has them for the length of the merge.
 *
 * <p>{@link Lock} then holds the clients. It comes too late when a merge is called inside a transaction that has read already, as by
 * {@code AdtService.mergePatients} of emrapi; no page of this distribution calls that.
 */
final class PatientMergeEncounters implements MethodInterceptor {
	private static final ThreadLocal<Boolean> RUNNING = new ThreadLocal<>();
	private static final List<String> MOVES = Arrays.asList(PrivilegeConstants.GET_CONDITIONS, PrivilegeConstants.EDIT_CONDITIONS,
	    PrivilegeConstants.GET_ALLERGIES, PrivilegeConstants.EDIT_ALLERGIES, PrivilegeConstants.GET_MEDICATION_DISPENSE,
	    PrivilegeConstants.EDIT_MEDICATION_DISPENSE);

	/** True on the thread that is merging, until the merge returns. */
	static boolean running() { return RUNNING.get() != null; }

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		User user = Context.getAuthenticatedUser();
		// Core refuses everybody else. A merge edits one client and voids the other.
		boolean opens = user != null && !user.isSuperUser() && ModulePrivileges.own(PrivilegeConstants.EDIT_PATIENTS)
		        && ModulePrivileges.own(PrivilegeConstants.DELETE_PATIENTS);
		List<?> types = hidden(opens);
		if (!opens) { return invocation.proceed(); }
		Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
		List<OpenType> opened = new ArrayList<>();
		List<String> added = new ArrayList<>();
		Boolean before = RUNNING.get();
		try {
			for (String privilege : MOVES) {
				if (ModulePrivileges.own(privilege)) { continue; }
				Context.addProxyPrivilege(privilege);
				added.add(privilege);
			}
			for (Object type : types) {
				OpenType open = new OpenType(session, (EncounterType) type);
				opened.add(open);
				open.open();
			}
			RUNNING.set(Boolean.TRUE);
			return invocation.proceed();
		}
		finally {
			if (before == null) { RUNNING.remove(); }
			for (String privilege : added) { Context.removeProxyPrivilege(privilege); }
			for (OpenType type : opened) { type.close(); }
		}
	}

	/**
	 * The encounter types with a privilege, or none when they are not asked for. In a transaction of its own, for everybody: what
	 * was read on this connection outside a transaction keeps a view of the database in MariaDB, and the merge would go on
	 * with it after it has waited for {@link Lock}. The commit ends that view. It does not write the caller's edits.
	 */
	private static List<?> hidden(boolean asked) {
		Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
		FlushMode before = session.getHibernateFlushMode();
		try {
			return new TransactionTemplate(Context.getRegisteredComponent("transactionManager", PlatformTransactionManager.class)).execute(status -> {
				session.setHibernateFlushMode(FlushMode.MANUAL);
				return asked ? session.createQuery("from EncounterType t where t.viewPrivilege is not null or t.editPrivilege is not null").list()
				        : Collections.emptyList();
			});
		}
		finally { session.setHibernateFlushMode(before); }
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
