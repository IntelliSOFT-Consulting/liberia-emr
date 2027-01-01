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

import java.math.BigDecimal;
import java.util.Collection;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.springframework.beans.BeanWrapper;
import org.springframework.beans.PropertyAccessorFactory;

/**
 * Before a bill is saved: a paid bill with a cancelled payment, and not enough other payments, is no longer
 * paid. Billing 2.3.0 raises the status when a payment is added and does not lower it when one is voided, so the
 * bill would show as paid. It goes back to posted, the status of a bill that waits for payment.
 */
public final class BillPaymentStatus implements MethodInterceptor {

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Object[] arguments = invocation.getArguments();
		if (arguments.length > 0 && arguments[0] != null) { reopen(arguments[0]); }
		return invocation.proceed();
	}

	/** By property name, because the billing module is optional. */
	static void reopen(Object bill) {
		BeanWrapper properties = PropertyAccessorFactory.forBeanPropertyAccess(bill);
		if (!is(properties, "status", "PAID") || !anyVoided((Collection<?>) properties.getPropertyValue("payments"))) {
			return;
		}
		BigDecimal paid = (BigDecimal) properties.getPropertyValue("totalPayments");
		if (paid.compareTo((BigDecimal) properties.getPropertyValue("amountAfterDiscount")) >= 0) { return; }
		properties.setPropertyValue("status", "POSTED");
		for (Object item : (Collection<?>) properties.getPropertyValue("lineItems")) {
			BeanWrapper line = item == null ? null : PropertyAccessorFactory.forBeanPropertyAccess(item);
			if (line != null && is(line, "status", "PAID")) { line.setPropertyValue("status", "PENDING"); }
		}
	}

	private static boolean anyVoided(Collection<?> payments) {
		return payments != null && payments.stream().anyMatch(payment -> payment != null && Boolean.TRUE
		        .equals(PropertyAccessorFactory.forBeanPropertyAccess(payment).getPropertyValue("voided")));
	}

	private static boolean is(BeanWrapper properties, String name, String value) {
		return value.equals(String.valueOf(properties.getPropertyValue(name)));
	}
}
