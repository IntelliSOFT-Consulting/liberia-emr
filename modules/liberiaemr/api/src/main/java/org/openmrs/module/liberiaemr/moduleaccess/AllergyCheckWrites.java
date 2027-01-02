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

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.Order;
import org.openmrs.api.OrderService;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.allergycheck.AllergyCheck;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * Asks {@link AllergyCheck} before OpenMRS saves a prescription (LE-721). An encounter and an order group save each of their new
 * orders through these methods, so every way passes here. It runs inside the transaction and after the module guard.
 */
public final class AllergyCheckWrites implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(AllergyCheckWrites.class);
	private static final Set<String> SAVES = new HashSet<>(Arrays.asList("saveOrder", "saveRetrospectiveOrder"));

	private AllergyCheckWrites() { }

	static void install() {
		Object proxy = Context.getService(OrderService.class);
		if (!(proxy instanceof Advised)) {
			log.error("Prescriptions could not be compared with allergies");
			return;
		}
		((Advised) proxy).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new AllergyCheckWrites()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return SAVES.contains(method.getName()); }
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Object order = invocation.getArguments().length == 0 ? null : invocation.getArguments()[0];
		if (order instanceof Order && !PatientMergeEncounters.running()) {
			Context.getRegisteredComponent("liberiaemr.AllergyCheck", AllergyCheck.class).require((Order) order);
		}
		return invocation.proceed();
	}
}
