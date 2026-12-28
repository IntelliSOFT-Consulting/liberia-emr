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
import java.util.Collections;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import org.hibernate.EmptyInterceptor;
import org.hibernate.type.Type;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Daemon;
import org.springframework.stereotype.Component;

/**
 * Billing setup (services, prices, payment modes, exemptions, cash points) is written only by a user
 * whose own roles hold Manage Cashier Metadata.
 * <p>
 * The check is on the database write, so it is the same for every service and request. The privilege
 * must be the user's own, not a proxy (see {@code BillingVisitFilter}). Daemon threads load the
 * content packages and are allowed.
 */
@Component("liberiaemrBillingMetadataWriteInterceptor")
public class BillingMetadataWriteInterceptor extends EmptyInterceptor {

	private static final long serialVersionUID = 1L;

	private static final String MODEL = "org.openmrs.module.billing.api.model.";

	/** By name, because the billing module is optional and this class must load without it. */
	static final Set<String> GUARDED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(MODEL + "CashierItemPrice",
	    MODEL + "BillableService", MODEL + "PaymentMode", MODEL + "PaymentModeAttributeType", MODEL + "BillExemption",
	    MODEL + "BillExemptionRule", MODEL + "CashPoint")));

	/** OpenMRS sets these on any save. Alone they change no billing setup. */
	private static final Set<String> AUDIT = Collections
	        .unmodifiableSet(new HashSet<>(Arrays.asList("changedBy", "dateChanged")));

	@Override
	public boolean onSave(Object entity, Serializable id, Object[] state, String[] propertyNames, Type[] types) {
		if (guarded(entity)) { requireOwnPrivilege(); }
		return false;
	}

	@Override
	public void onDelete(Object entity, Serializable id, Object[] state, String[] propertyNames, Type[] types) {
		if (guarded(entity)) { requireOwnPrivilege(); }
	}

	@Override
	public boolean onFlushDirty(Object entity, Serializable id, Object[] currentState, Object[] previousState,
	        String[] propertyNames, Type[] types) {
		if (guarded(entity) && changed(currentState, previousState, propertyNames, types)) { requireOwnPrivilege(); }
		return false;
	}

	private static void requireOwnPrivilege() {
		if (!Daemon.isDaemonThread() && !ModulePrivileges.own(BillingMetadataAccess.MANAGE_CASHIER_METADATA)) {
			throw new APIAuthenticationException("Privilege required: " + BillingMetadataAccess.MANAGE_CASHIER_METADATA);
		}
	}

	private static boolean guarded(Object entity) {
		for (Class<?> type = entity == null ? null : entity.getClass(); type != null; type = type.getSuperclass()) {
			if (GUARDED.contains(type.getName())) { return true; }
		}
		return false;
	}

	/** A cashier's flush can touch these records without changing them. That must not fail the bill. */
	private static boolean changed(Object[] current, Object[] previous, String[] names, Type[] types) {
		if (previous == null) { return true; }
		for (int i = 0; i < names.length; i++) {
			if (AUDIT.contains(names[i]) || types[i].isCollectionType()) { continue; }
			if (!same(current[i], previous[i])) { return true; }
		}
		return false;
	}

	private static boolean same(Object current, Object previous) {
		if (current instanceof BigDecimal && previous instanceof BigDecimal) {
			return ((BigDecimal) current).compareTo((BigDecimal) previous) == 0;
		}
		return Objects.equals(current, previous);
	}
}
