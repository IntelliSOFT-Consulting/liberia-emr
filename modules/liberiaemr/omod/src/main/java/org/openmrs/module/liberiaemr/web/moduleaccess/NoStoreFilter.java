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
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.regex.Pattern;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletContext;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;

/**
 * Clinical responses are not kept by the browser. Every REST and FHIR response is marked {@code no-store},
 * and each request gets the whole answer.
 *
 * <p>A response that is not kept needs no validator ({@code ETag}, {@code Last-Modified}), so they are left
 * out, and the browser's "has this changed" question is not passed on.
 *
 * <p>First in config.xml, so that it is outside our other filters. It also checks that they are all outside
 * those of the REST and FHIR modules ({@link FilterOrder}).
 */
public class NoStoreFilter implements Filter {
	/** Every address at which the server offers FHIR. */
	static final String FHIR_PATH = "ws/fhir2|(?:ms|moduleServlet)/fhir2(?:R3)?Servlet";
	/** Our own endpoints are REST paths too. The files of the frontend are elsewhere, and stay cached. */
	private static final Pattern COVERED = Pattern.compile("/(?:ws/rest|" + FHIR_PATH + ")(?:[/;]|$)");
	private ServletContext context;

	@Override
	public void init(FilterConfig filterConfig) { context = filterConfig.getServletContext(); }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		// The first of our filters, so everything further inside has the temporary privileges of its own request only.
		RequestUserContext own = RequestUserContext.begin();
		try { filter(request, response, chain); }
		finally { RequestUserContext.end(own); }
	}

	private void filter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		HttpServletResponse answer = (HttpServletResponse) response;
		boolean inOrder = FilterOrder.ensure(context);
		if (inOrder) { FilterMarks.ran(request, NoStoreFilter.class); }
		if (!covered(http.getRequestURI()) && !covered(ClinicalResponseFilter.resolved(http))) {
			chain.doFilter(request, response);
			return;
		}
		HttpServletResponse unkept = noStore(answer);
		String record = inOrder ? null : SensitiveValueFilter.covered(http);
		if (record != null) {
			SensitiveValueFilter.refuse(unkept, record, 503, FilterOrder.MESSAGE, false);
			return;
		}
		chain.doFilter(unconditional(http), unkept);
	}

	static boolean covered(String path) { return path != null && COVERED.matcher(path).find(); }

	/** The response, marked so that the browser does not keep it, and without validators. */
	static HttpServletResponse noStore(HttpServletResponse answer) {
		answer.setHeader("Cache-Control", "no-store");
		return new NoValidator(answer);
	}

	/**
	 * A read without the browser's "has this changed" question. A change is passed on as it is: its conditions protect
	 * what is stored, and the XSSFilter of the Legacy UI module takes an upload only as the request that Spring made of it.
	 */
	static HttpServletRequest unconditional(HttpServletRequest request) {
		return "GET".equals(request.getMethod()) || "HEAD".equals(request.getMethod()) ? new Unconditional(request) : request;
	}

	private static final class Unconditional extends HttpServletRequestWrapper {
		Unconditional(HttpServletRequest request) { super(request); }

		private static boolean conditional(String name) {
			return "If-None-Match".equalsIgnoreCase(name) || "If-Modified-Since".equalsIgnoreCase(name);
		}

		@Override
		public String getHeader(String name) { return conditional(name) ? null : super.getHeader(name); }

		@Override
		public Enumeration<String> getHeaders(String name) {
			return conditional(name) ? Collections.<String> emptyEnumeration() : super.getHeaders(name);
		}

		@Override
		public Enumeration<String> getHeaderNames() {
			Enumeration<String> names = super.getHeaderNames();
			if (names == null) { return null; }
			List<String> kept = new ArrayList<>();
			while (names.hasMoreElements()) {
				String name = names.nextElement();
				if (!conditional(name)) { kept.add(name); }
			}
			return Collections.enumeration(kept);
		}

		@Override
		public long getDateHeader(String name) { return conditional(name) ? -1 : super.getDateHeader(name); }
	}

	/** Leaves out the validators and any other word on caching. */
	private static final class NoValidator extends HttpServletResponseWrapper {
		NoValidator(HttpServletResponse response) { super(response); }

		private static boolean dropped(String name) {
			return "ETag".equalsIgnoreCase(name) || "Last-Modified".equalsIgnoreCase(name) || "Cache-Control".equalsIgnoreCase(name);
		}

		@Override
		public void setHeader(String name, String value) {
			if (!dropped(name)) { super.setHeader(name, value); }
		}

		@Override
		public void addHeader(String name, String value) {
			if (!dropped(name)) { super.addHeader(name, value); }
		}

		@Override
		public void setDateHeader(String name, long value) {
			if (!dropped(name)) { super.setDateHeader(name, value); }
		}

		@Override
		public void addDateHeader(String name, long value) {
			if (!dropped(name)) { super.addDateHeader(name, value); }
		}

		/** An error page starts the response again, without the headers set so far. */
		@Override
		public void reset() {
			super.reset();
			super.setHeader("Cache-Control", "no-store");
		}
	}
}
