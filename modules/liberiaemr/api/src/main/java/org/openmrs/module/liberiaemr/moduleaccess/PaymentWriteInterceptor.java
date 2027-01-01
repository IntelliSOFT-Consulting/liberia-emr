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

import java.io.Serializable;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.lang3.StringUtils;
import org.hibernate.EmptyInterceptor;
import org.hibernate.type.Type;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.Daemon;
import org.springframework.stereotype.Component;

/**
 * A saved payment stays as it was recorded. It can only be cancelled (voided), by a user whose own roles hold
 * {@value #CANCEL_PRIVILEGE}, and with a reason. A bill that has payments follows the same rule.
 * <p>
 * The check is on the database write, so it is the same for every service and request. Super users and
 * daemon threads keep what OpenMRS and the billing module allow them.
 */
@Component("liberiaemrPaymentWriteInterceptor")
public class PaymentWriteInterceptor extends EmptyInterceptor {

	private static final long serialVersionUID = 1L;

	public static final String CANCEL_PRIVILEGE = "Cancel Cashier Payments";

	static final String SAVED = "A saved payment cannot be changed or deleted. The Facility in-charge can cancel it";

	static final String REASON = "Enter a reason to cancel the payment";

	/** What the REST module sends as the reason when the caller gave none. */
	private static final String NO_REASON = "web service call";

	private static final String MODEL = "org.openmrs.module.billing.api.model.";

	/** By name, because the billing module is optional and this class must load without it. */
	private static final String PAYMENT = MODEL + "Payment";

	private static final String PAYMENT_ATTRIBUTE = MODEL + "PaymentAttribute";

	private static final String BILL = MODEL + "Bill";

	/** OpenMRS sets these on any save of the bill. */
	private static final Set<String> AUDIT = names("changedBy", "dateChanged");

	private static final Set<String> VOID = names("voided", "voidedBy", "dateVoided", "voidReason");

	/** A new payment is money received now, by the user who is signed in. */
	@Override
	public boolean onSave(Object entity, Serializable id, Object[] state, String[] propertyNames, Type[] types) {
		if (!is(entity, PAYMENT) || exempt()) { return false; }
		BigDecimal tendered = (BigDecimal) value(state, propertyNames, "amountTendered");
		if (tendered == null || tendered.signum() <= 0) { throw new APIException("The amount paid must be more than 0"); }
		if (Boolean.TRUE.equals(value(state, propertyNames, "voided"))) { throw new APIException(SAVED); }
		set(state, propertyNames, "creator", signedIn());
		set(state, propertyNames, "dateCreated", now());
		return true;
	}

	@Override
	public void onDelete(Object entity, Serializable id, Object[] state, String[] propertyNames, Type[] types) {
		boolean kept = is(entity, PAYMENT) || is(entity, PAYMENT_ATTRIBUTE)
		        || is(entity, BILL) && hasPayments(state, propertyNames);
		if (kept && !exempt()) { throw new APIException(SAVED); }
	}

	@Override
	public boolean onFlushDirty(Object entity, Serializable id, Object[] currentState, Object[] previousState,
	        String[] propertyNames, Type[] types) {
		boolean payment = is(entity, PAYMENT);
		if (!payment && !is(entity, PAYMENT_ATTRIBUTE) && !is(entity, BILL) || exempt()) { return false; }
		if (is(entity, BILL)) {
			// The other fields of a bill are the billing module's to decide.
			if (!hasPayments(currentState, propertyNames)) { return false; }
			if (previousState != null && same(value(currentState, propertyNames, "voided"),
			    value(previousState, propertyNames, "voided"))) {
				return false;
			}
		}
		else {
			Set<String> changed = changed(currentState, previousState, propertyNames, types);
			if (changed.isEmpty()) { return false; }
			if (!payment || !VOID.containsAll(changed)) { throw new APIException(SAVED); }
		}
		// Left: what makes a payment, or a bill that has payments, void. Nothing brings either back.
		if (previousState == null || Boolean.TRUE.equals(value(previousState, propertyNames, "voided"))
		        || !Boolean.TRUE.equals(value(currentState, propertyNames, "voided"))) {
			throw new APIException(SAVED);
		}
		if (!ModulePrivileges.own(CANCEL_PRIVILEGE)) {
			throw new APIAuthenticationException("Privilege required: " + CANCEL_PRIVILEGE);
		}
		String reason = (String) value(currentState, propertyNames, "voidReason");
		if (StringUtils.isBlank(reason) || NO_REASON.equals(reason.trim())) { throw new APIException(REASON); }
		set(currentState, propertyNames, "voidedBy", signedIn());
		set(currentState, propertyNames, "dateVoided", now());
		return true;
	}

	private static boolean exempt() {
		if (Daemon.isDaemonThread()) { return true; }
		User user = signedIn();
		return user != null && user.isSuperUser();
	}

	private static User signedIn() { return Context.isAuthenticated() ? Context.getAuthenticatedUser() : null; }

	/** In whole seconds, as OpenMRS stores a date. */
	private static Date now() { return new Date(System.currentTimeMillis() / 1000 * 1000); }

	private static boolean hasPayments(Object[] state, String[] names) {
		Collection<?> payments = (Collection<?>) value(state, names, "payments");
		return payments != null && !payments.isEmpty();
	}

	/** Everything, when the earlier values are not known. */
	private static Set<String> changed(Object[] current, Object[] previous, String[] names, Type[] types) {
		Set<String> changed = new HashSet<>();
		for (int i = 0; i < names.length; i++) {
			if (AUDIT.contains(names[i]) || types[i].isCollectionType()) { continue; }
			if (previous == null || !same(current[i], previous[i])) { changed.add(names[i]); }
		}
		return changed;
	}

	private static boolean same(Object current, Object previous) {
		if (current instanceof BigDecimal && previous instanceof BigDecimal) {
			return ((BigDecimal) current).compareTo((BigDecimal) previous) == 0;
		}
		if (current instanceof Date && previous instanceof Date) {
			return ((Date) current).getTime() / 1000 == ((Date) previous).getTime() / 1000;
		}
		return Objects.equals(current, previous);
	}

	private static boolean is(Object entity, String name) {
		for (Class<?> type = entity == null ? null : entity.getClass(); type != null; type = type.getSuperclass()) {
			if (name.equals(type.getName())) { return true; }
		}
		return false;
	}

	private static Object value(Object[] state, String[] names, String name) { return state[index(names, name)]; }

	private static void set(Object[] state, String[] names, String name, Object value) { state[index(names, name)] = value; }

	/** Fails when the billing module no longer has the property, so that a renamed one cannot end the check silently. */
	private static int index(String[] names, String name) {
		int index = Arrays.asList(names).indexOf(name);
		if (index < 0) { throw new IllegalStateException("The billing record has no property " + name); }
		return index;
	}

	private static Set<String> names(String... names) {
		return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(names)));
	}
}
