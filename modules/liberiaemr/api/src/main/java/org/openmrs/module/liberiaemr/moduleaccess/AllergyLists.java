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
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.PatientService;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * The whole allergy list of a patient asks for the same privileges as one entry, for every user and not only for the
 * matrix roles. {@code PatientService.getAllergies} asks for Get Allergies, as {@code getAllergyByUuid} and FHIR do.
 * {@code PatientService.setAllergies}, which is how REST records "no known allergies", asks for Add Allergies or Edit
 * Allergies, as {@code saveAllergy} does. OpenMRS and FHIR check every other allergy read and write themselves.
 */
public final class AllergyLists implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(AllergyLists.class);

	private static final String READ = "getAllergies";

	private AllergyLists() { }

	static void install() {
		Object proxy = Context.getService(PatientService.class);
		if (!(proxy instanceof Advised)) {
			log.error("Module access could not advise allergy lists");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new AllergyLists()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				return READ.equals(method.getName()) || "setAllergies".equals(method.getName());
			}
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		if (READ.equals(invocation.getMethod().getName())) { require(PrivilegeConstants.GET_ALLERGIES); }
		else { require(PrivilegeConstants.ADD_ALLERGIES, PrivilegeConstants.EDIT_ALLERGIES); }
		return invocation.proceed();
	}

	/** Any one of these is enough. */
	private static void require(String... privileges) {
		for (String privilege : privileges) { if (Context.hasPrivilege(privilege)) { return; } }
		throw new APIAuthenticationException("Privileges required: " + String.join(",", privileges));
	}
}
