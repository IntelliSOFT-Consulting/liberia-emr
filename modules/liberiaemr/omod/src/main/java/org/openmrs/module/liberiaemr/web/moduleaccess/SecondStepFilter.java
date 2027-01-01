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

import java.io.IOException;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.SecondStep;

/**
 * Passes the code of a request on to the sign-in (LE-712). The user is signed in further inside, by the filters of REST and
 * FHIR or by the legacy login page. Whichever it is, the code comes in the header that the OpenMRS authentication module uses.
 */
public class SecondStepFilter implements Filter {
	static final String CODE_HEADER = "X-Totp-Code";

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		FilterMarks.ran(request, SecondStepFilter.class);
		if (Context.isAuthenticated()) {
			chain.doFilter(request, response);
			return;
		}
		if (!PasswordChangeFilter.inSession(SecondStep::prepare) && (http.getHeader("Authorization") != null || http.getRequestURI().contains("loginServlet"))) {
			RestAddresses.refuse((HttpServletResponse) response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
			    "Signing in is not possible at the moment. An administrator has to look at the log of the server");
			return;
		}
		SecondStep.begin(http.getHeader(CODE_HEADER));
		try { chain.doFilter(request, response); }
		finally { SecondStep.end(); }
	}
}
