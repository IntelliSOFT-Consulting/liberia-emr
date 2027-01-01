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
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.hibernate.type.Type;
import org.hibernate.type.StringType;
import org.junit.Before;
import org.junit.Test;
import org.junit.function.ThrowingRunnable;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.module.billing.api.model.Bill;
import org.openmrs.module.billing.api.model.Payment;
import org.openmrs.module.billing.api.model.PaymentAttribute;
import org.openmrs.test.BaseModuleContextSensitiveTest;

/** What each role can do to a saved payment (LE-693), with the privileges in the real role CSV. */
public class PaymentWriteInterceptorTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";
	private static final String[] PAYMENT = { "amount", "amountTendered", "instanceType", "cashier", "bill", "creator",
	        "dateCreated", "changedBy", "dateChanged", "voided", "voidedBy", "dateVoided", "voidReason" };
	private static final String[] BILL = { "status", "payments", "voided", "voidedBy", "dateVoided", "voidReason" };
	private static final List<?> ONE_PAYMENT = Collections.singletonList(new Payment());
	private static final Date EARLIER = new Date(1700000000000L);

	private final PaymentWriteInterceptor interceptor = new PaymentWriteInterceptor();
	private Map<String, String[]> rows;
	private User other;

	@Before public void roles() throws Exception {
		rows = ModuleEntitlementsTest.roles();
		other = Context.getAuthenticatedUser();
	}

	@Test public void theInterceptorIsRegisteredWithOpenmrs() {
		assertEquals(1, Context.getRegisteredComponents(PaymentWriteInterceptor.class).size());
	}

	/** Every role in the file, so that a role that is added later is covered too. */
	@Test public void onlyTheFacilityInChargeCancelsAPaymentAndNobodyDeletesOne() throws Exception {
		Set<String> cancels = new HashSet<>();
		for (String role : rows.keySet()) {
			// Inherits System Developer, which core lets through every check and which is not in this file.
			if ("Application: Has Super User Privileges".equals(role)) { continue; }
			as(role);
			refused(APIException.class, () -> delete(new Payment(), PAYMENT, stored()));
			refused(APIException.class, () -> delete(new PaymentAttribute(), new String[] { "value" }, new Object[] { "1" }));
			refused(APIException.class, () -> delete(new Bill(), BILL, bill(ONE_PAYMENT, false, null)));
			try {
				cancel("Entered twice");
				cancels.add(role);
			}
			catch (APIAuthenticationException expected) { /* may not */ }
			Context.logout();
			authenticate();
		}
		assertEquals(Collections.singleton("Facility in-charge"), cancels);
	}

	@Test public void signingInIsRequired() {
		Context.logout();
		refused(APIAuthenticationException.class, () -> cancel("Entered twice"));
		refused(APIException.class, () -> delete(new Payment(), PAYMENT, stored()));
	}

	/** A privilege lent to a call is not the user's own. */
	@Test public void aTemporaryPrivilegeDoesNotCount() throws Exception {
		as("Finance");
		Context.addProxyPrivilege(PaymentWriteInterceptor.CANCEL_PRIVILEGE);
		try { refused(APIAuthenticationException.class, () -> cancel("Entered twice")); }
		finally { Context.removeProxyPrivilege(PaymentWriteInterceptor.CANCEL_PRIVILEGE); }
	}

	@Test public void aReasonIsNeededAndTheServerWritesWhoAndWhen() throws Exception {
		as("Facility in-charge");
		for (String reason : new String[] { null, "", "  ", "web service call" }) {
			assertEquals(PaymentWriteInterceptor.REASON, refused(APIException.class, () -> cancel(reason)).getMessage());
		}
		Object[] cancelled = cancel("Entered twice");
		assertEquals(Context.getAuthenticatedUser(), at(PAYMENT, cancelled, "voidedBy"));
		assertTrue(((Date) at(PAYMENT, cancelled, "dateVoided")).getTime() > System.currentTimeMillis() - 60000);
		assertEquals("Entered twice", at(PAYMENT, cancelled, "voidReason"));
	}

	@Test public void aSavedPaymentDoesNotChangeForTheInChargeEither() throws Exception {
		for (String role : new String[] { "Finance", "Facility in-charge" }) {
			as(role);
			for (Object[] change : new Object[][] { { "amount", new BigDecimal("1") }, { "amountTendered", new BigDecimal("1") },
			        { "instanceType", "Mobile Money" }, { "cashier", "another" }, { "bill", "another" }, { "creator", null },
			        { "dateCreated", new Date(0) }, { "voidReason", "x" } }) {
				refused(APIException.class, () -> flush(new Payment(), PAYMENT, with(stored(), change), stored()));
				// With a cancellation in the same write.
				refused(APIException.class, () -> flush(new Payment(), PAYMENT,
				    with(with(with(stored(), "voidReason", "Entered twice"), "voided", true), "amount", new BigDecimal("1")), stored()));
			}
			refused(APIException.class, () -> flush(new PaymentAttribute(), new String[] { "value" }, new Object[] { "2" },
			    new Object[] { "1" }));
			refused(APIException.class, () -> flush(new Payment(), PAYMENT, stored(), null));
			Context.logout();
			authenticate();
		}
	}

	@Test public void aCancelledPaymentStaysAsItIs() throws Exception {
		as("Facility in-charge");
		Object[] cancelled = with(with(stored(), "voided", true), "voidReason", "First reason");
		refused(APIException.class, () -> flush(new Payment(), PAYMENT, with(cancelled, "voidReason", "Second"), cancelled));
		refused(APIException.class, () -> flush(new Payment(), PAYMENT, stored(), cancelled));
	}

	/** A save of the bill writes these on its payments. Part payments must still go through. */
	@Test public void aSaveOfTheBillThatLeavesThePaymentAloneIsAllowed() throws Exception {
		as("Finance");
		Object[] touched = with(with(stored(), "changedBy", other), "dateChanged", new Date());
		assertFalse(flush(new Payment(), PAYMENT, with(touched, "amount", new BigDecimal("200.0")), stored()));
		assertFalse(flush(new Bill(), BILL, bill(ONE_PAYMENT, false, null), bill(Collections.emptyList(), false, null)));
		delete(new Bill(), BILL, bill(Collections.emptyList(), false, null));
		assertFalse(flush(new Bill(), BILL, bill(Collections.emptyList(), true, "Mistake"), bill(Collections.emptyList(), false, null)));
	}

	@Test public void aNewPaymentIsMoneyReceivedNowByTheUser() throws Exception {
		as("Finance");
		Object[] state = with(with(stored(), "creator", other), "dateCreated", new Date(0));
		assertTrue(interceptor.onSave(new Payment(), 1, state, PAYMENT, types(PAYMENT)));
		assertEquals(Context.getAuthenticatedUser(), at(PAYMENT, state, "creator"));
		assertTrue(((Date) at(PAYMENT, state, "dateCreated")).getTime() > System.currentTimeMillis() - 60000);
		for (Object amount : new Object[] { null, BigDecimal.ZERO, new BigDecimal("-200") }) {
			refused(APIException.class, () -> interceptor.onSave(new Payment(), 1, with(stored(), "amountTendered", amount), PAYMENT,
			    types(PAYMENT)));
		}
		refused(APIException.class, () -> interceptor.onSave(new Payment(), 1, with(stored(), "voided", true), PAYMENT, types(PAYMENT)));
	}

	@Test public void aBillWithPaymentsFollowsTheSameRule() throws Exception {
		Object[] before = bill(ONE_PAYMENT, false, null);
		as("Finance");
		refused(APIAuthenticationException.class, () -> flush(new Bill(), BILL, bill(ONE_PAYMENT, true, "Wrong client"), before));
		Context.logout();
		authenticate();
		as("Facility in-charge");
		refused(APIException.class, () -> flush(new Bill(), BILL, bill(ONE_PAYMENT, true, " "), before));
		assertTrue(flush(new Bill(), BILL, bill(ONE_PAYMENT, true, "Wrong client"), before));
		refused(APIException.class, () -> flush(new Bill(), BILL, before, bill(ONE_PAYMENT, true, "Wrong client")));
	}

	/** Technical users keep what OpenMRS and the billing module allow. */
	@Test public void aSuperUserIsNotLimited() {
		assertTrue(Context.getAuthenticatedUser().isSuperUser());
		cancel(null);
		delete(new Payment(), PAYMENT, stored());
	}

	@Test public void otherRecordsAreNotTouched() throws Exception {
		as("Finance");
		delete(new Person(), PAYMENT, stored());
		assertFalse(flush(new Person(), PAYMENT, with(stored(), "amount", BigDecimal.ONE), stored()));
	}

	private static Object[] stored() {
		return new Object[] { new BigDecimal("200.00"), new BigDecimal("100.00"), "Cash", "provider", "bill", "mary", EARLIER,
		        null, null, false, null, null, null };
	}

	private static Object[] bill(Collection<?> payments, boolean voided, String reason) {
		return new Object[] { "PAID", payments, voided, null, null, reason };
	}

	private Object[] cancel(String reason) {
		Object[] state = with(with(stored(), "voided", true), "voidReason", reason);
		flush(new Payment(), PAYMENT, state, stored());
		return state;
	}

	private boolean flush(Object entity, String[] names, Object[] current, Object[] previous) {
		return interceptor.onFlushDirty(entity, 1, current, previous, names, types(names));
	}

	private void delete(Object entity, String[] names, Object[] state) {
		interceptor.onDelete(entity, 1, state, names, types(names));
	}

	private static Type[] types(String[] names) {
		Type[] types = new Type[names.length];
		Arrays.fill(types, StringType.INSTANCE);
		return types;
	}

	private static Object[] with(Object[] state, Object... change) {
		Object[] changed = state.clone();
		changed[Arrays.asList(PAYMENT).indexOf(change[0])] = change[1];
		return changed;
	}

	private static Object at(String[] names, Object[] state, String name) { return state[Arrays.asList(names).indexOf(name)]; }

	private static <T extends Throwable> T refused(Class<T> type, ThrowingRunnable write) { return assertThrows(type, write); }

	/** Signs in as a new user with this role's own privileges from roles-common.csv. */
	private void as(String roleName) throws Exception {
		Role role = Context.getUserService().getRole(roleName);
		if (role == null) { role = new Role(roleName, roleName); }
		for (String name : ModuleEntitlementsTest.grants(roleName, rows, new HashSet<String>())) {
			Privilege privilege = Context.getUserService().getPrivilege(name);
			role.addPrivilege(privilege != null ? privilege : Context.getUserService().savePrivilege(new Privilege(name, name)));
		}
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Payment", null, "User"));
		user.getPerson().setGender("F");
		user.setUsername("payment-" + System.nanoTime());
		user.addRole(role);
		user = Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.logout();
		Context.authenticate(user.getUsername(), PASSWORD);
	}
}
