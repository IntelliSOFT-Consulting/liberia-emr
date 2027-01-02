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
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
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
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.PasswordAge;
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
	static final String PASSWORD = "/ws/rest/v1/password";
	/** What signing in, signing out and changing the password need, and what needs no account at all. */
	static final Set<String> SERVED = Collections.unmodifiableSet(new HashSet<>(Arrays.asList("GET /ws/rest/v1/session",
	    "DELETE /ws/rest/v1/session", "POST " + PASSWORD, "POST /ws/liberiaemr/passwordReset/request",
	    "POST /ws/liberiaemr/passwordReset/confirm", "GET /ws/liberiaemr/health")));
	static final String LEGACY_CHANGE = "/admin/users/changePassword.form";
	/** The page to change the password, signing out, the files of a page, and what is no legacy page. */
	private static final Pattern LEGACY_SERVED = Pattern.compile("(?i)/admin/users/changePassword\\.form|(/ms(/legacyui)?)?/logout|/csrfguard"
	        + "|/spa(/.*)?|/health(/.*)?|.*\\.(js|withjstl|css|gif|jpe?g|png|ico|svg|woff2?|ttf|map)");
	private static final Pattern WEB_SERVICES = Pattern.compile("/ws(?:[/;]|$)|/(?:" + NoStoreFilter.FHIR_PATH + ")(?:[/;]|$)");
	private static final String MESSAGE = "You must change your password before you can continue.";
	/** With the code and the message. */
	private static final String REST_BODY = "{\"error\":{\"message\":\"%2$s\",\"code\":\"%1$s\",\"detail\":\"\"}}";
	private static final String FHIR_BODY = "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\",\"code\":\"forbidden\","
	        + "\"details\":{\"coding\":[{\"code\":\"%1$s\"}]},\"diagnostics\":\"%2$s\"}]}";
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
			// The legacy pages look for the mark themselves, and do not know the age.
			if (page(path) && !PasswordChange.asked(user) && waiting(http, user)) {
				((HttpServletResponse) response).sendRedirect((http.getContextPath() == null ? "" : http.getContextPath()) + LEGACY_CHANGE);
				return;
			}
			chain.doFilter(request, response);
			return;
		}
		boolean served = served(http, path, SERVED);
		// Also for what is served, so that the session no longer says it once the password is changed.
		if (waiting(http, user) && !served) {
			refuse(http, (HttpServletResponse) response, CODE, MESSAGE);
			return;
		}
		RequestUserContext own = RequestUserContext.begin();
		if (!served) { RequestUserContext.endWhenWaiting(path); }
		try { chain.doFilter(request, response); }
		catch (RequestUserContext.Waiting signedIn) {
			if (signedIn.secondStep) { throw signedIn; }
			if (LOGGED.add(signedIn.user)) {
				log.warn("User " + signedIn.user + " must change the password. Until then its requests are refused."
				        + " If a service signs in with this account, name it in " + PasswordAge.GP_SERVICES);
			}
			response.reset();
			refuse(http, (HttpServletResponse) response, CODE, MESSAGE);
		}
		finally { RequestUserContext.end(own); }
	}

	/** Whether this is a page that waits for the new password, and not what the page for it needs. */
	static boolean page(String path) { return path != null && !LEGACY_SERVED.matcher(path).matches(); }

	static boolean webService(String path) { return path != null && WEB_SERVICES.matcher(path).find(); }

	/** The path as the container resolved it and as it was written must both be exactly the one that is served. */
	static boolean served(HttpServletRequest http, String path, Set<String> which) {
		String context = http.getContextPath() == null ? "" : http.getContextPath();
		return which.contains(http.getMethod() + " " + path) && (context + path).equals(http.getRequestURI());
	}

	/** For each request, because any of them can read the user again. Without a user, the next one signs in. */
	private static void remember(HttpSession session, User user) {
		if (session == null) { return; }
		if (user == null) { session.removeAttribute(UNMARKED); }
		else if (!PasswordChange.asked(user) && !user.getUuid().equals(session.getAttribute(UNMARKED)) && !tooOld(user)) {
			session.setAttribute(UNMARKED, user.getUuid());
		}
	}

	/** Whether this user signed in to this session before the account was marked. */
	public static boolean notYet(HttpServletRequest http, User user) {
		HttpSession session = http.getSession(false);
		return user != null && session != null && user.getUuid().equals(session.getAttribute(UNMARKED));
	}

	/** Costs nothing in a session that began without the mark and with a password that was not too old. */
	private static boolean waiting(HttpServletRequest http, User user) {
		boolean notYet = notYet(http, user);
		return (!notYet || PasswordChange.asked(user)) && waiting(user) && !notYet;
	}

	/** Whether this user has to change the password, because of the mark or because it is too old. */
	static boolean waiting(User user) {
		if (user == null) { return false; }
		return inSession(() -> {
			if (PasswordChange.asked(user)) {
				if (PasswordChange.stored(user)) { return PasswordChange.enforced(); }
				PasswordChange.done(user);
			}
			return tooOld(user) && PasswordChange.enforced();
		});
	}

	/** See {@link PasswordAge}. Asked at the sign-in, and again until the password is changed. */
	private static boolean tooOld(User user) {
		PasswordAge.Due due = inSession(() -> PasswordAge.due(user));
		return due != null && due.passed;
	}

	static <T> T inSession(Supplier<T> ask) {
		boolean opened = !Context.isSessionOpen();
		if (opened) { Context.openSession(); }
		try { return ask.get(); }
		finally {
			if (opened) { Context.closeSession(); }
		}
	}

	static void refuse(HttpServletRequest http, HttpServletResponse response, String code, String message) throws IOException {
		String path = ClinicalResponseFilter.resolved(http);
		boolean fhir = FHIR.matcher(path == null ? "" : path).find() || FHIR.matcher(http.getRequestURI()).find();
		response.setStatus(HttpServletResponse.SC_FORBIDDEN);
		response.setContentType("application/json;charset=UTF-8");
		ClinicalResponseFilter.write(response, String.format(fhir ? FHIR_BODY : REST_BODY, code, message).getBytes(StandardCharsets.UTF_8));
	}
}
