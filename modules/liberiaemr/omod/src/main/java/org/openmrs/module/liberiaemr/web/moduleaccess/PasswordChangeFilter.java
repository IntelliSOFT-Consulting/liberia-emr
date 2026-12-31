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
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.User;
import org.openmrs.api.ValidationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.PasswordChange;

/**
 * A user who must change the password is served after changing it. Until then the web services answer 403 with a
 * code that the login app knows, except for {@link #SERVED}.
 *
 * <p>A mark that is set while the user is signed in counts from the next sign-in, so that it does not interrupt work
 * that is under way. OpenMRS reads the user again when somebody saves their own account, so the session remembers
 * that the user signed in without it.
 *
 * <p>A request that brings its own user name and password is signed in by the filters of the REST and FHIR modules,
 * which are inside this one. {@link RequestUserContext} then ends it here.
 */
public class PasswordChangeFilter implements Filter {
	static final String CODE = "liberiaemr.passwordChangeRequired";
	/** The uuid of the user who signed in to the session without the mark. */
	static final String UNMARKED = PasswordChangeFilter.class.getName() + ".unmarked";
	private static final String PASSWORD = "/ws/rest/v1/password";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	/** What signing in, signing out and changing the password need, and what needs no account at all. */
	static final Set<String> SERVED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("GET /ws/rest/v1/session",
	    "DELETE /ws/rest/v1/session", "POST " + PASSWORD, "POST /ws/liberiaemr/passwordReset/request",
	    "POST /ws/liberiaemr/passwordReset/confirm", "GET /ws/liberiaemr/health")));
	private static final Pattern WEB_SERVICES = Pattern.compile("/ws(?:[/;]|$)|/(?:" + NoStoreFilter.FHIR_PATH + ")(?:[/;]|$)");
	private static final String MESSAGE = "You must change your password before you can continue.";
	private static final String REST_BODY = "{\"error\":{\"message\":\"" + MESSAGE + "\",\"code\":\"" + CODE + "\",\"detail\":\"\"}}";
	private static final String FHIR_BODY = "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\",\"code\":\"forbidden\","
	        + "\"details\":{\"coding\":[{\"code\":\"" + CODE + "\"}]},\"diagnostics\":\"" + MESSAGE + "\"}]}";
	private static final Pattern FHIR = Pattern.compile("/(?:" + NoStoreFilter.FHIR_PATH + ")(?:[/;]|$)");
	private static final Log log = LogFactory.getLog(PasswordChangeFilter.class);
	/** Accounts already named in the log, because a service that signs in with each request would fill it. */
	private static final Set<Integer> LOGGED = ConcurrentHashMap.newKeySet();

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		FilterMarks.ran(request, PasswordChangeFilter.class);
		User user = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		remember(http.getSession(false), user);
		String path = ClinicalResponseFilter.resolved(http);
		if (!webService(path) && !webService(http.getRequestURI()) || ClinicalResponseFilter.describesTheServer(http)) {
			chain.doFilter(request, response);
			return;
		}
		boolean served = served(http, path);
		// Also for what is served, so that the session no longer says it once the password is changed.
		if (waiting(user) && !notYet(http, user) && !served) {
			refuse(http, (HttpServletResponse) response);
			return;
		}
		RequestUserContext own = served ? null : RequestUserContext.begin(path);
		if (own != null) { own.endWhenWaiting(); }
		try {
			if (served && path.equals(PASSWORD)) { change(http, (HttpServletResponse) response, chain); }
			else { chain.doFilter(request, response); }
		}
		catch (RequestUserContext.Waiting signedIn) {
			if (LOGGED.add(signedIn.user)) {
				log.warn("User " + signedIn.user + " must change the password. Until then its requests are refused");
			}
			response.reset();
			refuse(http, (HttpServletResponse) response);
		}
		finally { RequestUserContext.end(own); }
	}

	/**
	 * REST 3.5.0 cannot render the reason why a password was refused, and the request then ends in an error page. The
	 * reason is sent here instead, in the form of a REST error.
	 */
	private static void change(HttpServletRequest http, HttpServletResponse response, FilterChain chain) throws IOException, ServletException {
		try { chain.doFilter(http, response); }
		catch (ServletException e) {
			if (!(e.getRootCause() instanceof ValidationException) || response.isCommitted()) { throw e; }
			response.reset();
			ObjectNode body = MAPPER.createObjectNode();
			body.putObject("error").put("message", e.getRootCause().getMessage()).put("code", "liberiaemr.passwordRefused").put("detail", "");
			response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
			response.setContentType("application/json;charset=UTF-8");
			ClinicalResponseFilter.write(response, MAPPER.writeValueAsBytes(body));
		}
	}

	private static boolean webService(String path) { return path != null && WEB_SERVICES.matcher(path).find(); }

	/** The path as the container resolved it and as it was written must both be exactly the one that is served. */
	private static boolean served(HttpServletRequest http, String path) {
		String context = http.getContextPath() == null ? "" : http.getContextPath();
		return SERVED.contains(http.getMethod() + " " + path) && (context + path).equals(http.getRequestURI());
	}

	/** For each request, because any of them can read the user again. Without a user, the next one signs in. */
	private static void remember(HttpSession session, User user) {
		if (session == null) { return; }
		if (user == null) { session.removeAttribute(UNMARKED); }
		else if (!PasswordChange.asked(user) && !user.getUuid().equals(session.getAttribute(UNMARKED))) {
			session.setAttribute(UNMARKED, user.getUuid());
		}
	}

	/** Whether this user signed in to this session before the account was marked. */
	public static boolean notYet(HttpServletRequest http, User user) {
		HttpSession session = http.getSession(false);
		return user != null && session != null && user.getUuid().equals(session.getAttribute(UNMARKED));
	}

	/** Costs nothing for a user without the mark. */
	static boolean waiting(User user) {
		if (!PasswordChange.asked(user)) { return false; }
		boolean opened = !Context.isSessionOpen();
		if (opened) { Context.openSession(); }
		try {
			if (PasswordChange.stored(user)) { return PasswordChange.enforced(); }
			PasswordChange.done(user);
			return false;
		}
		finally {
			if (opened) { Context.closeSession(); }
		}
	}

	private static void refuse(HttpServletRequest http, HttpServletResponse response) throws IOException {
		String path = ClinicalResponseFilter.resolved(http);
		boolean fhir = FHIR.matcher(path == null ? "" : path).find() || FHIR.matcher(http.getRequestURI()).find();
		response.setStatus(HttpServletResponse.SC_FORBIDDEN);
		response.setContentType("application/json;charset=UTF-8");
		ClinicalResponseFilter.write(response, (fhir ? FHIR_BODY : REST_BODY).getBytes(StandardCharsets.UTF_8));
	}
}
