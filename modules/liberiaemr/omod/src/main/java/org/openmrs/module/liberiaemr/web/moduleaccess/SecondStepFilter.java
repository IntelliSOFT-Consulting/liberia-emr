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
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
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
import org.openmrs.module.liberiaemr.moduleaccess.SecondStep;

/**
 * Passes the code of a request on to the sign-in (LE-712). The user is signed in further inside, by the filters of REST and
 * FHIR or by the legacy login page. Whichever it is, the code comes in the header that the OpenMRS authentication module uses.
 *
 * <p>A user of a role in {@link SecondStep#GP_ROLES} is served after setting up a second step, in the way of
 * {@link PasswordChangeFilter}: until then the web services answer 403 with a code that the login app knows. It counts from
 * the next sign-in, so the session remembers a user who did not have to.
 */
public class SecondStepFilter implements Filter {
	static final String CODE_HEADER = "X-Totp-Code";
	static final String REQUIRED = "liberiaemr.secondStepRequired";
	static final String PAGE = "/spa/two-factor-auth";
	private static final String MESSAGE = "You must set up an authenticator app before you can continue.";
	/** The uuid of the user who did not have to set it up when the session began. */
	static final String FREE = SecondStepFilter.class.getName() + ".free";
	static final Set<String> SERVED;
	static {
		Set<String> served = new HashSet<>(PasswordChangeFilter.SERVED);
		String own = " /ws/rest/v1/liberiaemr/secondstep";
		served.addAll(Arrays.asList("GET" + own, "POST" + own + "/start", "POST" + own + "/confirm"));
		SERVED = Collections.unmodifiableSet(served);
	}
	private static final Log log = LogFactory.getLog(SecondStepFilter.class);
	/** Accounts already named in the log. */
	private static final Set<Integer> LOGGED = ConcurrentHashMap.newKeySet();

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		HttpServletResponse answer = (HttpServletResponse) response;
		FilterMarks.ran(request, SecondStepFilter.class);
		String path = ClinicalResponseFilter.resolved(http);
		boolean webService = PasswordChangeFilter.webService(path) || PasswordChangeFilter.webService(http.getRequestURI());
		boolean served = ClinicalResponseFilter.describesTheServer(http)
		        || (webService ? PasswordChangeFilter.served(http, path, SERVED) : !PasswordChangeFilter.page(path));
		if (!Context.isAuthenticated()) {
			HttpSession session = http.getSession(false);
			if (session != null) { session.removeAttribute(FREE); }
		}
		// Also for what REST serves, so that the session remembers it once it is set up. The files of the app, and the health
		// of the server, need no setting.
		else if ((!served || path != null && path.startsWith("/ws/rest/")) && waiting(http, Context.getAuthenticatedUser()) && !served) {
			if (webService) { PasswordChangeFilter.refuse(http, answer, REQUIRED, MESSAGE); }
			else { answer.sendRedirect((http.getContextPath() == null ? "" : http.getContextPath()) + PAGE); }
			return;
		}
		RequestUserContext own = RequestUserContext.begin();
		if (webService && !served) { RequestUserContext.endWithoutSecondStep(); }
		SecondStep.begin(http.getHeader(CODE_HEADER));
		try { chain.doFilter(request, response); }
		catch (RequestUserContext.Waiting signedIn) {
			if (!signedIn.secondStep) { throw signedIn; }
			if (LOGGED.add(signedIn.user)) {
				log.warn("User " + signedIn.user + " must set up a second step of signing in. Until then its requests are refused."
				        + " If a service signs in with this account, name it in " + PasswordAge.GP_SERVICES);
			}
			response.reset();
			PasswordChangeFilter.refuse(http, answer, REQUIRED, MESSAGE);
		}
		catch (RequestUserContext.NotPossible refused) { notPossible(answer); }
		catch (ServletException e) {
			// A page of Spring wraps it.
			if (!(e.getRootCause() instanceof RequestUserContext.NotPossible)) { throw e; }
			notPossible(answer);
		}
		finally {
			SecondStep.end();
			RequestUserContext.end(own);
		}
	}

	private static void notPossible(HttpServletResponse response) throws IOException {
		if (response.isCommitted()) { return; }
		response.reset();
		RestAddresses.refuse(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
		    "Signing in is not possible at the moment. An administrator has to look at the log of the server");
	}

	/** Asked by {@link RequestUserContext} at each sign-in. False when the second step is on, or may be, and cannot be asked for. */
	static boolean ready() {
		try { return PasswordChangeFilter.inSession(SecondStep::prepare); }
		catch (RuntimeException e) {
			log.error("The setting of the second step of signing in cannot be read", e);
			return false;
		}
	}

	/** Costs nothing in a session that began without it. */
	private static boolean waiting(HttpServletRequest http, User user) {
		if (notYet(http, user)) { return false; }
		if (required(user)) { return true; }
		HttpSession session = http.getSession(false);
		if (session != null && user != null) { session.setAttribute(FREE, user.getUuid()); }
		return false;
	}

	static boolean required(User user) { return PasswordChangeFilter.inSession(() -> SecondStep.required(user)); }

	/** Whether this user did not have to set it up when the session began. */
	public static boolean notYet(HttpServletRequest http, User user) {
		HttpSession session = http.getSession(false);
		return user != null && session != null && user.getUuid().equals(session.getAttribute(FREE));
	}
}
