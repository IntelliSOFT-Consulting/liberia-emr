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
import java.util.Locale;
import java.util.Map;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.SecondStep;
import org.openmrs.module.liberiaemr.web.moduleaccess.SecondStepFilter;
import org.openmrs.module.webservices.rest.web.v1_0.controller.openmrs1_9.SessionController1_9;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * Tells the login app in the session what the second step needs: the outcome of a sign-in that it stopped, and for a
 * signed-in user whether it is set up. Nothing is added while the second step is off.
 */
@ControllerAdvice(assignableTypes = SessionController1_9.class)
public class SecondStepSessionAdvice implements ResponseBodyAdvice<Object> {
	static final String SECOND_STEP = "secondStep";

	@Override
	public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) { return true; }

	@Override
	@SuppressWarnings("unchecked")
	public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType type,
	        Class<? extends HttpMessageConverter<?>> converter, ServerHttpRequest request, ServerHttpResponse response) {
		if (!(body instanceof Map)) { return body; }
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		Map<String, Object> told = user == null ? stopped(SecondStep.current())
		        // Not for the short form that an open page asks for every minute.
		        : ((Map<?, ?>) body).get("user") instanceof Map && SecondStep.enabled() ? settled(user, request) : null;
		if (told != null) { ((Map<String, Object>) body).put(SECOND_STEP, told); }
		return body;
	}

	public static Map<String, Object> stopped(SecondStep.Attempt attempt) {
		if (attempt == null || attempt.outcome() == null) { return null; }
		Map<String, Object> told = new LinkedHashMap<>();
		told.put("outcome", attempt.outcome().name().toLowerCase(Locale.ROOT));
		if (attempt.outcome() == SecondStep.Outcome.LOCKED) { told.put("minutes", attempt.minutes()); }
		// To be compared with the phone: a code is right only when both show the same time.
		told.put("serverTime", System.currentTimeMillis());
		return told;
	}

	private static Map<String, Object> settled(User user, ServerHttpRequest request) {
		Map<String, Object> told = new LinkedHashMap<>();
		told.put("available", SecondStep.available());
		told.put("enrolled", SecondStep.enrolled(user));
		boolean notYet = request instanceof ServletServerHttpRequest
		        && SecondStepFilter.notYet(((ServletServerHttpRequest) request).getServletRequest(), user);
		if (!notYet && SecondStep.required(user)) { told.put("required", true); }
		return told;
	}
}
