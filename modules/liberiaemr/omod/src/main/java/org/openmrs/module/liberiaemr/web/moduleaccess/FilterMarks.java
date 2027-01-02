/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import javax.servlet.Filter;
import javax.servlet.ServletRequest;

/**
 * Which filters of this module ran on a request. Each marks the request as it starts, and the health check
 * ({@code ModuleHealthController}) answers that all is well only when every one of them did.
 *
 * <p>{@link RestAddresses} is not a filter. Spring calls it, also for the health check, and it marks the request too.
 *
 * <p>A filter added to config.xml has to be added here and has to call {@link #ran}; FilterOrderTest checks both.
 */
public final class FilterMarks {
	private static final String MARK = FilterMarks.class.getName() + ".";
	static final List<Class<? extends Filter>> FILTERS = Collections.unmodifiableList(Arrays.<Class<? extends Filter>> asList(
	    NoStoreFilter.class, PasswordChangeFilter.class, SecondStepFilter.class, ViewLogFilter.class, SensitiveValueFilter.class,
	    ClinicalResponseFilter.class, OrderCareSettingFilter.class, BillingVisitFilter.class));

	private FilterMarks() { }

	static void ran(ServletRequest request, Class<?> filter) {
		request.setAttribute(MARK + filter.getName(), filter);
	}

	/** Compares the classes themselves, so that only the filters of the running module count. */
	public static boolean complete(ServletRequest request) {
		for (Class<? extends Filter> filter : FILTERS) {
			if (request.getAttribute(MARK + filter.getName()) != filter) { return false; }
		}
		return request.getAttribute(MARK + RestAddresses.class.getName()) == RestAddresses.class;
	}
}
