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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.fail;
import java.math.BigDecimal;
import java.util.Date;
import org.hibernate.type.BigDecimalType;
import org.hibernate.type.StringType;
import org.hibernate.type.TimestampType;
import org.hibernate.type.Type;
import org.junit.Test;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.billing.api.model.CashierItemPrice;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** Billing setup is written by a holder of Manage Cashier Metadata and by nobody else. */
public class BillingMetadataWriteInterceptorTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String MANAGE = "Manage Cashier Metadata";
	private static final String[] NAMES = { "name", "price", "dateChanged" };
	private static final Type[] TYPES = { StringType.INSTANCE, BigDecimalType.INSTANCE, TimestampType.INSTANCE };
	private static final Object[] STORED = { "Registration", new BigDecimal("200.00"), new Date(0) };

	private final BillingMetadataWriteInterceptor interceptor = new BillingMetadataWriteInterceptor();
	private final CashierItemPrice price = new CashierItemPrice();

	@Test public void theInterceptorIsRegisteredWithOpenmrs() {
		assertEquals(1, Context.getRegisteredComponents(BillingMetadataWriteInterceptor.class).size());
	}

	@Test public void signingInIsRequired() {
		Context.logout();
		allWritesRefused("not signed in");
	}

	@Test public void billingRolesWithoutThePrivilegeCannotWrite() {
		for (String role : new String[] { "Nurse", "Finance", "Clinician" }) {
			as(role, "View Cashier Bills", "Manage Cashier Bills", "View Cashier Metadata");
			allWritesRefused(role);
		}
	}

	/** A proxied privilege does not count, only the user's own. */
	@Test public void aProxiedPrivilegeDoesNotCount() {
		as("Finance", "Manage Cashier Bills");
		Context.addProxyPrivilege(MANAGE);
		try { allWritesRefused("proxied privilege"); }
		finally { Context.removeProxyPrivilege(MANAGE); }
	}

	@Test public void aHolderOfThePrivilegeCanWrite() {
		as("Facility in-charge", MANAGE);
		create(price);
		change(price, "50.00");
		delete(price);
	}

	/** The cashier's bill can flush a price it did not change. */
	@Test public void anUnchangedPriceDoesNotStopACashier() {
		as("Finance", "Manage Cashier Bills");
		change(price, "200.00");
		change(price, "200.0");
		interceptor.onFlushDirty(price, 1, new Object[] { "Registration", new BigDecimal("200.00"), new Date() }, STORED,
		    NAMES, TYPES);
	}

	@Test public void otherRecordsAreNotTouched() {
		as("Finance", "Manage Cashier Bills");
		create(new Person());
		change(new Person(), "50.00");
		delete(new Person());
	}

	private void allWritesRefused(String who) {
		refused(who + ": create", new Runnable() { @Override public void run() { create(price); } });
		refused(who + ": change", new Runnable() { @Override public void run() { change(price, "1.50"); } });
		refused(who + ": delete", new Runnable() { @Override public void run() { delete(price); } });
	}

	private void create(Object record) { interceptor.onSave(record, 1, STORED, NAMES, TYPES); }

	private void change(Object record, String amount) {
		interceptor.onFlushDirty(record, 1, new Object[] { "Registration", new BigDecimal(amount), new Date(0) }, STORED,
		    NAMES, TYPES);
	}

	private void delete(Object record) { interceptor.onDelete(record, 1, STORED, NAMES, TYPES); }

	private static void refused(String what, Runnable write) {
		try { write.run(); }
		catch (APIAuthenticationException expected) { return; }
		fail("Expected a refusal: " + what);
	}

	private void as(String roleName, String... privileges) {
		if (!Context.isAuthenticated() || !"admin".equals(Context.getAuthenticatedUser().getSystemId())) {
			Context.logout();
			authenticate();
		}
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : privileges) {
			Privilege privilege = Context.getUserService().getPrivilege(name);
			if (privilege == null) { privilege = Context.getUserService().savePrivilege(new Privilege(name, name)); }
			role.addPrivilege(privilege);
		}
		Context.getUserService().saveRole(role);
		Person person = new Person();
		person.addName(new PersonName("Billing", null, "User"));
		person.setGender("F");
		User user = new User();
		user.setPerson(person);
		user.setUsername("billing" + roleName.toLowerCase().replaceAll("[^a-z]", ""));
		user.addRole(role);
		assertNotNull(Context.getUserService().createUser(user, PASSWORD));
		Context.flushSession();
		Context.logout();
		Context.authenticate(user.getUsername(), PASSWORD);
	}
}
