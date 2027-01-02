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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ClientSearches;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.module.webservices.rest.web.v1_0.controller.BaseRestController;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.MappedInterceptor;

/**
 * Checks who may use REST addresses. All of them need a signed-in user, except {@link #OPEN}, and those in
 * {@link #RULES} also a privilege. A list of clinical records names one patient: see {@link ClientLists}. The service or resource behind an address still makes its own checks.
 *
 * <p>A resource is served at one address. Addresses below a form resource's value are not served.
 *
 * <p>Spring calls this between its choice of a controller and the call itself. So it runs inside the filters of the
 * REST module, which sign in a request that brings its own user name and password, and it reads the address as Spring
 * understood it, not as it was written.
 */
public final class RestAddresses implements HandlerInterceptor {
	/** What signing in and out needs. PasswordChangeFilter, where it is present, serves the same two. */
	static final Set<String> OPEN = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
	    "GET /rest/v1/session", "HEAD /rest/v1/session", "DELETE /rest/v1/session")));
	private static final List<String> READS = Arrays.asList("GET", "HEAD", "OPTIONS");
	/** Every method of these addresses. */
	private static final Map<Pattern, String> RULES = new LinkedHashMap<>();
	/** Everything but reading. Whoever opens a form reads the first two. */
	private static final Map<Pattern, String> WRITE_RULES = new LinkedHashMap<>();
	static {
		WRITE_RULES.put(address("clobdata"), PrivilegeConstants.MANAGE_FORMS);
		WRITE_RULES.put(address("form/[^/]+/resource"), PrivilegeConstants.MANAGE_FORMS);
		WRITE_RULES.put(address("providerattributetype"), PrivilegeConstants.MANAGE_PROVIDERS);
		// The sync receiver uses both after it stores a record.
		RULES.put(address("(cleardbcache|searchindexupdate)"), PrivilegeConstants.MANAGE_SEARCH_INDEX);
		RULES.put(address("databasechange"), PrivilegeConstants.GET_DATABASE_CHANGES);
		// SchedulerService asks for Manage Scheduler as well, which the stock reports need for their own jobs.
		RULES.put(address("(taskdefinition|taskaction)"), PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES);
	}

	private static Pattern address(String name) {
		return Pattern.compile("/rest/v1/" + name + "(/.*)?", Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
	}

	/** Purging a cohort. Core checks its other changes, and names this privilege without asking for it. */
	private static final Pattern COHORT = address("cohort/[^/]+");

	/** For webModuleApplicationContext.xml. Every handler mapping picks up a bean of this type. */
	public static MappedInterceptor interceptor() { return new MappedInterceptor(null, new RestAddresses()); }

	@Override
	public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws IOException {
		FilterMarks.ran(request, RestAddresses.class);
		if (elsewhere(request, handler)) { return refuse(response, HttpServletResponse.SC_NOT_FOUND, "Not found"); }
		String address = address(request);
		if (address == null) { return true; }
		if (!Context.isAuthenticated()) {
			if (OPEN.contains(request.getMethod() + " " + address)) { return true; }
			// As REST itself does it: the apps ask for an answer without this header.
			if (handler instanceof HandlerMethod && BaseRestController.class.isAssignableFrom(((HandlerMethod) handler).getBeanType())
			        && !"true".equals(request.getHeader("Disable-WWW-Authenticate"))) {
				response.addHeader("WWW-Authenticate", "Basic realm=\"OpenMRS at /ws/rest\"");
			}
			return refuse(response, HttpServletResponse.SC_UNAUTHORIZED, "User is not logged in");
		}
		String privilege = privilege(RULES, address);
		if (privilege == null && !READS.contains(request.getMethod())) { privilege = privilege(WRITE_RULES, address); }
		if ("DELETE".equals(request.getMethod()) && request.getParameter("purge") != null && COHORT.matcher(address).matches()) {
			privilege = PrivilegeConstants.PURGE_COHORTS;
		}
		if (privilege != null && !Context.hasPrivilege(privilege)) {
			return refuse(response, HttpServletResponse.SC_FORBIDDEN, "Privilege required: " + privilege);
		}
		if ("POST".equals(request.getMethod()) && !RestReferences.plainParameter(request, resource(request))) {
			return refuse(response, HttpServletResponse.SC_BAD_REQUEST, "Send other records as their uuid");
		}
		return !ClientLists.refused(request, address, String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE)))
		        || refuse(response, HttpServletResponse.SC_FORBIDDEN, ClientSearches.MESSAGE);
	}

	/**
	 * Whether a controller offers the general resources ({@code /rest/v1/{resource}}) below an address of its own. It does
	 * when it extends the general controller and does not name its own namespace.
	 */
	private static boolean elsewhere(HttpServletRequest request, Object handler) {
		Object bean = handler instanceof HandlerMethod ? ((HandlerMethod) handler).getBean() : null;
		String pattern = String.valueOf(request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE));
		return bean instanceof BaseRestController && RestConstants.VERSION_1.equals(((BaseRestController) bean).getNamespace())
		        && pattern.contains("{resource}") && !pattern.startsWith("/rest/v1/{resource}");
	}

	private static String privilege(Map<Pattern, String> rules, String address) {
		for (Map.Entry<Pattern, String> rule : rules.entrySet()) {
			if (rule.getKey().matcher(address).matches()) { return rule.getValue(); }
		}
		return null;
	}

	/**
	 * The pattern that Spring chose, such as {@code /rest/v1/{resource}/{uuid}}, with the values it read from the path.
	 * Null when this is not a REST address.
	 */
	private static String address(HttpServletRequest request) {
		String path = ClinicalResponseFilter.resolved(request);
		boolean rest = path != null && path.startsWith("/ws/rest/");
		Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
		if (pattern == null) { return rest ? path.substring("/ws".length()) : null; }
		String address = pattern.toString();
		if (!rest && !address.startsWith("/rest/")) { return null; }
		Object values = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
		if (values instanceof Map) {
			for (Map.Entry<?, ?> value : ((Map<?, ?>) values).entrySet()) {
				address = address.replace("{" + value.getKey() + "}", String.valueOf(value.getValue()));
			}
		}
		return address.replaceAll("(\\.\\*)?/?$", "");
	}

	private static String resource(HttpServletRequest request) {
		Object values = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
		return values instanceof Map ? String.valueOf(((Map<?, ?>) values).get("resource")) : "";
	}

	static boolean refuse(HttpServletResponse response, int status, String message) throws IOException {
		// The REST module goes on after it has answered that a session ended.
		if (response.isCommitted()) { return false; }
		response.setStatus(status);
		response.setContentType("application/json;charset=UTF-8");
		ClinicalResponseFilter.write(response, ("{\"error\":{\"message\":\"[" + message + "]\",\"code\":\"\",\"detail\":\"\"}}")
		        .getBytes(StandardCharsets.UTF_8));
		return false;
	}
}
