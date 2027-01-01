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

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.api.ValidationException;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.ModelAndView;

/**
 * Says why a user's new password was refused, as a REST error. REST 3.5.0 fails on this exception, because it holds no
 * field errors, and OpenMRS then answers with its error page, which does not reach the user.
 *
 * <p>A bean in webModuleApplicationContext.xml. Spring asks it before the handlers of REST and of OpenMRS.
 */
public class RefusedPasswordResolver implements HandlerExceptionResolver, Ordered {
	static final String CODE = "liberiaemr.passwordRefused";
	private static final Log log = LogFactory.getLog(RefusedPasswordResolver.class);
	private static final ObjectMapper MAPPER = new ObjectMapper();

	@Override
	public int getOrder() { return HIGHEST_PRECEDENCE; }

	/** Up to REST 3.0.0 the module has an exception of its own, which later versions still hold. */
	private static boolean isRefusal(Exception ex) {
		return ex instanceof ValidationException ? ((ValidationException) ex).getErrors() == null
		        : ex instanceof org.openmrs.module.webservices.validation.ValidationException
		                && ((org.openmrs.module.webservices.validation.ValidationException) ex).getErrors() == null;
	}

	/** The answer of REST, with the reason. */
	public static ObjectNode reason(String message) {
		ObjectNode body = MAPPER.createObjectNode();
		body.putObject("error").put("message", message).put("code", CODE).put("detail", "");
		return body;
	}

	@Override
	public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
		if (!isRefusal(ex) || response.isCommitted()
		        || !PasswordChangeFilter.PASSWORD.equals(ClinicalResponseFilter.resolved(request))) {
			return null;
		}
		response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
		response.setContentType("application/json;charset=UTF-8");
		try { ClinicalResponseFilter.write(response, MAPPER.writeValueAsBytes(reason(ex.getMessage()))); }
		catch (IOException e) { log.warn("The reason of a refused password was not sent", e); }
		return new ModelAndView();
	}
}
