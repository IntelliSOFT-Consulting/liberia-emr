/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.session;

import java.util.LinkedHashMap;
import java.util.Map;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.PasswordAge;
import org.openmrs.module.liberiaemr.web.moduleaccess.PasswordChangeFilter;
import org.openmrs.module.webservices.rest.web.v1_0.controller.openmrs1_9.SessionController1_9;
import org.openmrs.util.OpenmrsConstants;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Leaves the mark of a password that must be changed out of the session of a user who signed in before it was set, so
 * that the login app does not leave an open page either. See {@link PasswordChangeFilter}.
 */
@ControllerAdvice(assignableTypes = SessionController1_9.class)
public class PasswordChangeSessionAdvice implements ResponseBodyAdvice<Object> {
	static final String DAYS_LEFT = "passwordDaysLeft";
	static final String TOO_OLD = "passwordTooOld";

	@Override
	public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) { return true; }

	@Override
	public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType type,
	        Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		boolean notYet = request instanceof ServletServerHttpRequest
		        && PasswordChangeFilter.notYet(((ServletServerHttpRequest) request).getServletRequest(), user);
		if (notYet) { leaveOut(body); }
		// Not for the short form that an open page asks for every minute.
		if (user != null && body instanceof Map && ((Map<?, ?>) body).get("user") instanceof Map) {
			tell(body, PasswordAge.due(user), notYet);
		}
		return body;
	}

	/**
	 * A password that is too old is shown as the mark is, so that every login app that knows the mark asks for a new one.
	 * Before that, the days that are left are told.
	 */
	@SuppressWarnings("unchecked")
	static void tell(Object body, PasswordAge.Due due, boolean notYet) {
		if (due == null) { return; }
		if (due.soon) { ((Map<String, Object>) body).put(DAYS_LEFT, due.daysLeft); }
		if (!due.passed || notYet) { return; }
		((Map<String, Object>) body).put(TOO_OLD, true);
		Map<String, Object> user = (Map<String, Object>) ((Map<String, Object>) body).get("user");
		Object properties = user.get("userProperties");
		Map<Object, Object> marked = properties instanceof Map ? new LinkedHashMap<>((Map<?, ?>) properties) : new LinkedHashMap<>();
		marked.put(OpenmrsConstants.USER_PROPERTY_CHANGE_PASSWORD, "true");
		user.put("userProperties", marked);
	}

	/** The rendered properties can be those of the user itself, so they are copied. */
	@SuppressWarnings("unchecked")
	static void leaveOut(Object body) {
		Object user = body instanceof Map ? ((Map<String, Object>) body).get("user") : null;
		Object properties = user instanceof Map ? ((Map<String, Object>) user).get("userProperties") : null;
		if (!(properties instanceof Map) || !((Map<?, ?>) properties).containsKey(OpenmrsConstants.USER_PROPERTY_CHANGE_PASSWORD)) {
			return;
		}
		Map<Object, Object> left = new LinkedHashMap<>((Map<?, ?>) properties);
		left.remove(OpenmrsConstants.USER_PROPERTY_CHANGE_PASSWORD);
		((Map<String, Object>) user).put("userProperties", left);
	}
}
