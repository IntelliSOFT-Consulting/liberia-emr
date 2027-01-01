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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.UserContext;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** What a merge opens, and for whom (LE-351). The merge itself is in PrivateConsultationRolesTest. */
public class PatientMergeEncountersTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String PRIVATE = "Manage Private Consultation";
	private static final String NOTHING = "[]";

	public interface Merge { void mergePatients() throws Exception; }

	@Before public void aUserWhoMayMergeAndHoldsAJobRole() throws Exception {
		Role role = new Role("Registrar", "QA");
		for (String name : Arrays.asList(PrivilegeConstants.EDIT_PATIENTS, PrivilegeConstants.DELETE_PATIENTS,
		    PrivilegeConstants.GET_ENCOUNTERS, PrivilegeConstants.EDIT_ENCOUNTERS)) { role.addPrivilege(privilege(name)); }
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Merges", null, "Clients"));
		user.getPerson().setGender("F");
		user.setUsername("merges-clients");
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		EncounterType stored = Context.getEncounterService().getEncounterType(1);
		stored.setViewPrivilege(privilege(PRIVATE));
		stored.setEditPrivilege(privilege(PRIVATE));
		Context.getEncounterService().saveEncounterType(stored);
		Context.flushSession();
		Context.authenticate("merges-clients", PASSWORD);
	}

	private static Privilege privilege(String name) {
		Privilege held = Context.getUserService().getPrivilege(name);
		return held != null ? held : Context.getUserService().savePrivilege(new Privilege(name, name));
	}

	/** Which of the checks of this module let a private consultation through on the thread that asks. */
	private static String opened() {
		EncounterType type = new EncounterType("private", "private");
		type.setUuid(ContentUuids.get("var.encountertype.private-consultation.uuid"));
		type.setViewPrivilege(new Privilege(PRIVATE));
		Encounter hidden = new Encounter();
		hidden.setEncounterType(type);
		List<String> opened = new ArrayList<>();
		if (Context.hasPrivilege(PRIVATE)) { opened.add("the user context"); }
		if (ModulePrivileges.current().contains(PRIVATE)) { opened.add("the privileges of the modules"); }
		if (EncounterViewPrivilege.refused(Collections.singletonList(hidden)).isEmpty()) { opened.add("the view privilege"); }
		if (new ModuleAccessGuard().keepEncounter(hidden, ModulePrivileges.current(), true)) { opened.add("the guard"); }
		return opened.toString();
	}

	private static Session session() { return Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession(); }

	private static EncounterType type() { return session().get(EncounterType.class, 1); }

	private static void merge(Merge merge) throws Exception {
		ProxyFactory factory = new ProxyFactory(merge);
		factory.addInterface(Merge.class);
		factory.addAdvice(new PatientMergeEncounters());
		((Merge) factory.getProxy()).mergePatients();
	}

	/** Another tab of the same browser: another thread, and the same user context. */
	private static <T> T inAnotherRequest(Callable<T> read) throws Exception {
		UserContext shared = Context.getUserContext();
		FutureTask<T> task = new FutureTask<>(() -> {
			Context.openSession();
			try {
				Context.setUserContext(shared);
				return read.call();
			}
			finally { Context.closeSession(); }
		});
		Thread thread = new Thread(task);
		thread.start();
		return task.get();
	}

	@Test public void anotherRequestOfTheSameSessionReadsNothingHiddenDuringAMerge() throws Exception {
		assertEquals(NOTHING, opened());
		merge(() -> {
			assertEquals("[the privileges of the modules, the view privilege, the guard]", opened());
			assertEquals("the other request", NOTHING, inAnotherRequest(PatientMergeEncountersTest::opened));
		});
		assertEquals("after the merge", NOTHING, opened());
	}

	/**
	 * MariaDB keeps what a connection saw in its first read until a commit. H2 does the same when it is asked for this isolation
	 * level. So what is saved while a merge waits is seen only when nothing that was read before is still open.
	 */
	@Test public void aMergeSeesWhatWasSavedAfterTheReadsBeforeIt() throws Exception {
		String url = session().doReturningWork(connection -> connection.getMetaData().getURL());
		try (Connection other = DriverManager.getConnection(url, "sa", ""); Statement saved = other.createStatement()) {
			String before = described();
			try {
				for (boolean superUser : new boolean[] { false, true }) {
					String after = "QA " + superUser;
					assertEquals(after, inAnotherRequest(() -> {
						if (superUser) { Context.authenticate("admin", "test"); }
						String[] seen = new String[1];
						session().doWork(connection -> {
							connection.setAutoCommit(false);
							connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
						});
						try {
							if (superUser) { described(); }
							merge(() -> {
								assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
								saved.execute("update encounter_type set description = '" + after + "' where encounter_type_id = 2");
								seen[0] = new TransactionTemplate(Context.getRegisteredComponent("transactionManager",
								    PlatformTransactionManager.class)).execute(status -> described());
							});
						}
						finally {
							session().doWork(connection -> {
								connection.rollback();
								connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
							});
						}
						return seen[0];
					}));
				}
			}
			finally { saved.execute("update encounter_type set description = '" + before + "' where encounter_type_id = 2"); }
		}
	}

	private static String described() {
		return (String) session().createNativeQuery("select description from encounter_type where encounter_type_id = 2").uniqueResult();
	}

	@Test public void nothingStaysOpenAfterAMergeThatFails() throws Exception {
		try {
			merge(() -> {
				assertNull(type().getViewPrivilege());
				throw new IllegalStateException("QA");
			});
			fail("should have failed");
		}
		catch (IllegalStateException expected) { assertEquals("QA", expected.getMessage()); }
		assertFalse(PatientMergeEncounters.running());
		assertEquals(NOTHING, opened());
		EncounterType type = type();
		assertEquals(PRIVATE, type.getViewPrivilege().getPrivilege());
		assertEquals(PRIVATE, type.getEditPrivilege().getPrivilege());
		assertFalse("it can be changed again", session().isReadOnly(type));
	}
}
