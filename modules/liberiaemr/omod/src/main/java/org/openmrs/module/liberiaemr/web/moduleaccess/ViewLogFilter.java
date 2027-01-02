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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.Writer;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletOutputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.module.liberiaemr.viewlog.RecordNames;
import org.openmrs.module.liberiaemr.viewlog.ViewEvent;
import org.openmrs.module.liberiaemr.viewlog.ViewLogWriter;
import org.openmrs.module.webservices.rest.web.ConversionUtil;

/**
 * Notes who was given which record, over REST, FHIR and the older pages. It changes neither the request nor the
 * answer: when the answer is on its way, the names in the address, and a copy of the answer, go to {@link ViewLogWriter},
 * which reads the uuids in them and writes the log on a thread of its own.
 *
 * <p>An answer without a client in its address is a search or a working list, and is not an opened record. Records of a
 * module with its own view privilege are found in every answer.
 */
public class ViewLogFilter implements Filter {
	private static final Pattern FHIR = Pattern.compile("/(?:" + NoStoreFilter.FHIR_PATH + ")(?:[/;]|$)");
	/** The files of the frontend and of the older pages, which hold no records. */
	private static final Pattern FILES = Pattern.compile("^(/spa/|/images/|/scripts/|/openmrs\\.|/.*\\.(js|css|png|gif|ico|svg|woff2?|map)$)");
	/** Looking at this log is written to the audit log, by who looked. */
	private static final Pattern OWN = Pattern.compile("/ws/rest/v1/liberiaemr/viewlog([/.]|$)");
	private static final Pattern RECORD = Pattern.compile("/ws/rest/v1/(encounter|obs|patientdiagnoses)([/.]|$)");
	/** One record by its number, as the identity review and the sync conflicts have it. */
	private static final Pattern BY_NUMBER = Pattern.compile("/\\d+(/|$)");
	private static final Pattern FILE = Pattern.compile("^(image|audio|video|font)/|^application/(pdf|zip|octet-stream|vnd\\.)", Pattern.CASE_INSENSITIVE);
	/** The apps of the distribution send it with each REST request. */
	private static final String FROM_A_PAGE = "Disable-WWW-Authenticate";
	private static final Map<String, String> NUMBERS = new HashMap<>();
	static {
		NUMBERS.put("patientid", "patient");
		NUMBERS.put("personid", "patient");
		NUMBERS.put("encounterid", "encounter");
		NUMBERS.put("visitid", "visit");
		NUMBERS.put("obsid", "obs");
		NUMBERS.put("orderid", "order");
	}
	/** Central's answers to another facility are in the audit log one by one. Only there is the account of the facility left out. */
	private static final String SERVICE = "Remote History Service";
	private static final Pattern REMOTE_HISTORY = Pattern.compile("/ws/rest/v1/liberiaemr/remotehistory/[^/]+/?$");
	/** The results page. Its answer gives the concepts of the values, and not the records they are from. */
	private static final Pattern TREE = Pattern.compile("/ws/rest/v1/obstree([/.]|$)");
	/** The longest answer that is read for uuids. */
	private static final int MOST_BYTES = 20 * 1024 * 1024;

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		FilterMarks.ran(request, ViewLogFilter.class);
		String path = String.valueOf(ClinicalResponseFilter.resolved(http));
		boolean covered = NoStoreFilter.covered(http.getRequestURI()) || NoStoreFilter.covered(path);
		if ((covered ? OWN : FILES).matcher(path).find() || "OPTIONS".equals(http.getMethod())) {
			chain.doFilter(request, response);
			return;
		}
		RequestUserContext own = RequestUserContext.begin();
		RequestUserContext context = RequestUserContext.current();
		Integer place = context == null ? null : context.getLocationId();
		HttpServletResponse answer = (HttpServletResponse) response;
		Copy copy = covered ? new Copy(answer) : null;
		boolean ended = false;
		try {
			chain.doFilter(request, covered ? copy : response);
			ended = true;
		}
		finally {
			if (context != null && (ended || response.isCommitted()) && answer.getStatus() < HttpServletResponse.SC_BAD_REQUEST) {
				try { note(http, path, answer, copy, context.answeredUser(), place); }
				catch (RuntimeException e) { ViewLogWriter.get().lose(1, e); }
			}
			RequestUserContext.end(own);
		}
	}

	private static void note(HttpServletRequest http, String path, HttpServletResponse answer, Copy copy, User user, Integer place) {
		if (user == null || user.getUserId() == null || (REMOTE_HISTORY.matcher(path).find() && service(user))) { return; }
		boolean fhir = copy != null && (FHIR.matcher(path).find() || FHIR.matcher(http.getRequestURI()).find());
		ViewEvent event = new ViewEvent(user, place, way(http, path, answer, copy != null, fhir));
		Set<String> inPath = new HashSet<>(RecordNames.in(path));
		inPath.addAll(RecordNames.in(http.getRequestURI()));
		event.asked(inPath);
		boolean unnamed = false;
		for (Map.Entry<String, String[]> parameter : http.getParameterMap().entrySet()) {
			String number = copy == null ? NUMBERS.get(parameter.getKey().toLowerCase(Locale.ROOT)) : null;
			for (String value : parameter.getValue()) {
				if (value == null) { continue; }
				event.asked(RecordNames.in(value));
				if (number != null && value.matches("\\d{1,9}")) { event.number(number, Integer.parseInt(value)); }
				unnamed |= copy != null && "v".equals(parameter.getKey()) && value.startsWith("custom:")
				        && RecordNames.leavesOutUuid(ClinicalResponseFilter.asRestReads(value), RECORD.matcher(path).find());
			}
		}
		if (copy != null) {
			if (copy.tooLong) { ViewLogWriter.get().lose(1, new IllegalStateException("The answer is too long to be read")); }
			event.answer(copy.body.toByteArray()).unnamed(unnamed);
			if (TREE.matcher(path).find() && !SensitiveValueFilter.emrapi(path)) {
				event.tree(day(http.getParameter("fromDate")), day(http.getParameter("toDate")));
			}
			event.clientInAnswer(!inPath.isEmpty() || BY_NUMBER.matcher(path).find() || !"GET".equals(http.getMethod())
			        || http.getParameter("_getpages") != null);
		}
		if (event.namesSomething()) { ViewLogWriter.get().add(event); }
	}

	private static Date day(String value) { return value == null ? null : (Date) ConversionUtil.convert(value, Date.class); }

	private static boolean service(User user) {
		for (Role role : user.getRoles() == null ? Collections.<Role> emptySet() : user.getRoles()) {
			if (SERVICE.equals(role.getRole())) { return true; }
		}
		return false;
	}

	private static int way(HttpServletRequest http, String path, HttpServletResponse answer, boolean covered, boolean fhir) {
		if (!covered) { return ViewEvent.OLDER; }
		String disposition = answer.getHeader("Content-Disposition");
		String type = answer.getContentType();
		if ((disposition != null && disposition.toLowerCase(Locale.ROOT).startsWith("attachment"))
		        || (type != null && type.toLowerCase(Locale.ROOT).startsWith("application/pdf")) || path.contains("$everything")) {
			return ViewEvent.EXPORT;
		}
		if (http.getHeader(FROM_A_PAGE) != null) { return ViewEvent.PAGE; }
		return fhir ? ViewEvent.FHIR : ViewEvent.REST;
	}

	/** Passes the answer on as it comes, and keeps a copy of a text. */
	static final class Copy extends HttpServletResponseWrapper {
		ByteArrayOutputStream body = new ByteArrayOutputStream(1024);
		boolean tooLong;
		private ServletOutputStream stream;
		private PrintWriter writer;
		private Boolean text;

		Copy(HttpServletResponse response) { super(response); }

		private boolean text() {
			if (text == null) { text = getContentType() == null || !FILE.matcher(getContentType()).find(); }
			return text;
		}

		/** Whether these bytes are kept. Above the limit the copy is let go, so that a large export is not held here. */
		private boolean keeps(int more) {
			if (tooLong || !text()) { return false; }
			if (body.size() + (long) more > MOST_BYTES) {
				tooLong = true;
				body = new ByteArrayOutputStream(0);
			}
			return !tooLong;
		}

		private void startAgain() {
			body = new ByteArrayOutputStream(1024);
			tooLong = false;
		}

		@Override
		public ServletOutputStream getOutputStream() throws IOException {
			if (stream == null) {
				ServletOutputStream out = super.getOutputStream();
				stream = new ServletOutputStream() {
					@Override
					public void write(int b) throws IOException {
						out.write(b);
						if (keeps(1)) { body.write(b); }
					}

					@Override
					public void write(byte[] bytes, int from, int length) throws IOException {
						out.write(bytes, from, length);
						if (keeps(length)) { body.write(bytes, from, length); }
					}

					@Override
					public void flush() throws IOException { out.flush(); }

					@Override
					public void close() throws IOException { out.close(); }

					@Override
					public boolean isReady() { return out.isReady(); }

					@Override
					public void setWriteListener(WriteListener listener) { out.setWriteListener(listener); }
				};
			}
			return stream;
		}

		@Override
		public PrintWriter getWriter() throws IOException {
			if (writer == null) {
				PrintWriter out = super.getWriter();
				writer = new PrintWriter(new Writer() {
					@Override
					public void write(char[] letters, int from, int length) {
						out.write(letters, from, length);
						// A uuid is written in ASCII. Any other letter only ends it.
						boolean kept = keeps(length);
						for (int i = from; kept && i < from + length; i++) { body.write(letters[i] < 128 ? letters[i] : ' '); }
					}

					@Override
					public void flush() { out.flush(); }

					@Override
					public void close() { out.close(); }
				}, false);
			}
			return writer;
		}

		@Override
		public void flushBuffer() throws IOException {
			if (writer != null) { writer.flush(); }
			super.flushBuffer();
		}

		@Override
		public void reset() {
			super.reset();
			startAgain();
		}

		@Override
		public void resetBuffer() {
			super.resetBuffer();
			startAgain();
		}
	}
}
