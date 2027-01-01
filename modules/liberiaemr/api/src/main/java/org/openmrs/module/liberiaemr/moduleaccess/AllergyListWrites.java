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
 * {@code PatientService.setAllergies} writes the whole allergy list of a patient, and is how REST records "no known
 * allergies". It asks for the same privileges as {@code saveAllergy}, which adds or corrects one entry: Add Allergies
 * or Edit Allergies. This applies to every user, not only to the matrix roles. OpenMRS and FHIR check every other
 * allergy write themselves.
 */
public final class AllergyListWrites implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(AllergyListWrites.class);

	private AllergyListWrites() { }

	static void install() {
		Object proxy = Context.getService(PatientService.class);
		if (!(proxy instanceof Advised)) {
			log.error("Module access could not advise allergy lists");
			return;
		}
		((Advised) proxy).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(new AllergyListWrites()) {
			@Override
			public boolean matches(Method method, Class<?> targetClass) { return "setAllergies".equals(method.getName()); }
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		if (!Context.hasPrivilege(PrivilegeConstants.ADD_ALLERGIES) && !Context.hasPrivilege(PrivilegeConstants.EDIT_ALLERGIES)) {
			throw new APIAuthenticationException("Privileges required: " + PrivilegeConstants.ADD_ALLERGIES + ","
			        + PrivilegeConstants.EDIT_ALLERGIES);
		}
		return invocation.proceed();
	}
}
