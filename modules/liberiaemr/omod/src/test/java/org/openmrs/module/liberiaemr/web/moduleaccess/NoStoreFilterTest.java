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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.zip.GZIPOutputStream;
import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import org.junit.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.filter.ShallowEtagHeaderFilter;

/** Clinical responses are not kept by the browser. The filter of the REST module runs inside, as on the server. */
public class NoStoreFilterTest {
	private static final String VISIT = "/ws/rest/v1/visit/x";
	private static final String FHIR = "/ws/fhir2/R4/Observation/x";

	@Test public void restAndFhirAreCoveredAndTheFrontendIsNot() {
		for (String path : new String[] { VISIT, FHIR, "/openmrs/ws/rest/v1/liberiaemr/forms", "/ws/rest/v1/attachment/x/bytes",
		        "/ws/rest", "/ws/fhir2", "/ws/fhir2/R3/Patient", "/ms/fhir2Servlet/Patient", "/ms/fhir2R3Servlet/Patient",
		        "/ws/rest;jsessionid=1/v1/visit" }) {
			assertTrue(path, NoStoreFilter.covered(path));
		}
		for (String path : new String[] { null, "", "/", "/openmrs/spa/home", "/openmrs/spa/openmrs.4f2a.js", "/moduleResources/x/logo.png",
		        "/health/started", "/ws/restful", "/scripts/openmrs.js" }) {
			assertFalse(path, NoStoreFilter.covered(path));
		}
	}

	/** The path the container dispatches on counts too, however the address was written. */
	@Test public void anAddressWithEscapesIsCovered() throws Exception {
		MockHttpServletRequest request = request("GET", VISIT);
		request.setRequestURI("/openmrs/ws/%72est/v1/visit/x");
		assertEquals("no-store", run(request, text("{}")).getHeader("Cache-Control"));
	}

	@Test public void twoSessionsWithTheSameAddressEachGetTheirOwnWholeAnswer() throws Exception {
		FilterChain resource = (req, res) -> {
			res.setContentType("application/json");
			res.getOutputStream().write(("{\"session\":\"" + ((HttpServletRequest) req).getSession().getId() + "\"}").getBytes(StandardCharsets.UTF_8));
		};
		for (String path : new String[] { VISIT, FHIR }) {
			MockHttpServletRequest first = request("GET", path);
			first.setSession(new MockHttpSession(null, "one"));
			String validator = etag(first, resource);
			MockHttpServletResponse kept = run(first, resource);
			whole(kept);
			assertEquals("{\"session\":\"one\"}", kept.getContentAsString());

			for (String asked : new String[] { validator, "*", "W/" + validator, "\"other\", " + validator }) {
				MockHttpServletRequest second = request("GET", path);
				second.setSession(new MockHttpSession(null, "two"));
				second.addHeader("If-None-Match", asked);
				second.addHeader("If-Modified-Since", 4102444800000L);
				MockHttpServletResponse answer = run(second, resource);
				whole(answer);
				assertEquals("{\"session\":\"two\"}", answer.getContentAsString());
				assertEquals("application/json", answer.getContentType());
			}
		}
	}

	/** Without this filter the same request is answered with 304, so the test above would notice. */
	@Test public void theRestModuleAloneAnswersNotChanged() throws Exception {
		MockHttpServletRequest again = request("GET", VISIT);
		again.addHeader("If-None-Match", etag(request("GET", VISIT), text("{}")));
		MockHttpServletResponse answer = new MockHttpServletResponse();
		new ShallowEtagHeaderFilter().doFilter(again, answer, text("{}"));
		assertEquals(304, answer.getStatus());
	}

	@Test public void theResourceDoesNotSeeTheQuestion() throws Exception {
		MockHttpServletRequest request = request("GET", FHIR);
		request.addHeader("if-none-match", "\"1\"");
		request.addHeader("If-Modified-Since", 1000L);
		request.addHeader("Accept", "application/fhir+json");
		run(request, (req, res) -> {
			HttpServletRequest seen = (HttpServletRequest) req;
			assertNull(seen.getHeader("If-None-Match"));
			assertFalse(seen.getHeaders("If-None-Match").hasMoreElements());
			assertEquals(-1, seen.getDateHeader("If-Modified-Since"));
			assertEquals(Collections.singletonList("Accept"), Collections.list(seen.getHeaderNames()));
			assertEquals("application/fhir+json", seen.getHeader("Accept"));
		});
	}

	/** A change that must only happen when nobody else changed the record. */
	@Test public void aChangeKeepsItsConditions() throws Exception {
		MockHttpServletRequest request = request("PUT", FHIR);
		request.addHeader("If-None-Match", "*");
		request.addHeader("If-Match", "W/\"2\"");
		MockHttpServletResponse answer = run(request, (req, res) -> {
			assertEquals("*", ((HttpServletRequest) req).getHeader("If-None-Match"));
			assertEquals("W/\"2\"", ((HttpServletRequest) req).getHeader("If-Match"));
			((HttpServletResponse) res).setStatus(201);
		});
		assertEquals(201, answer.getStatus());
		assertEquals("no-store", answer.getHeader("Cache-Control"));
	}

	/** Another module's filter casts the request of an upload, so there may be nothing around it. */
	@Test public void aChangeIsPassedOnAsItIs() throws Exception {
		for (String method : new String[] { "POST", "PUT", "PATCH", "DELETE" }) {
			MockHttpServletRequest request = request(method, "/ws/rest/v1/attachment");
			run(request, (req, res) -> assertSame(method, request, req));
		}
	}

	/** O3 forms ask to be kept and checked again, and FHIR sends its own no-store. One value is sent. */
	@Test public void whatTheResourceSaysOnCachingIsReplaced() throws Exception {
		MockHttpServletResponse answer = run(request("GET", "/ws/rest/v1/o3/forms/x"), (req, res) -> {
			HttpServletResponse http = (HttpServletResponse) res;
			http.setHeader("Cache-Control", "no-cache; private");
			http.addHeader("cache-control", "max-age=60");
			http.addHeader("ETag", "W/\"3\"");
			http.setDateHeader("Last-Modified", 1000L);
			http.addDateHeader("Last-Modified", 1000L);
			http.setHeader("Vary", "Accept-Encoding");
			http.getOutputStream().write('x');
		});
		whole(answer);
		assertEquals("Accept-Encoding", answer.getHeader("Vary"));
	}

	@Test public void aCompressedBodyArrivesAsItIs() throws Exception {
		ByteArrayOutputStream packed = new ByteArrayOutputStream();
		try (GZIPOutputStream gzip = new GZIPOutputStream(packed)) { gzip.write("{\"a\":1}".getBytes(StandardCharsets.UTF_8)); }
		MockHttpServletRequest request = request("GET", VISIT);
		request.addHeader("Accept-Encoding", "gzip");
		MockHttpServletResponse answer = run(request, (req, res) -> {
			((HttpServletResponse) res).setHeader("Content-Encoding", "gzip");
			res.getOutputStream().write(packed.toByteArray());
		});
		whole(answer);
		assertArrayEquals(packed.toByteArray(), answer.getContentAsByteArray());
		assertEquals("gzip", answer.getHeader("Content-Encoding"));
		assertEquals(packed.size(), answer.getContentLength());
	}

	@Test public void errorsAreNotKeptEither() throws Exception {
		for (int status : new int[] { 401, 403, 404, 410, 500 }) {
			MockHttpServletResponse answer = run(request("GET", VISIT), (req, res) -> ((HttpServletResponse) res).sendError(status, "No"));
			assertEquals(status, answer.getStatus());
			assertEquals("no-store", answer.getHeader("Cache-Control"));
			answer = run(request("GET", VISIT), (req, res) -> {
				res.reset();
				((HttpServletResponse) res).setStatus(status);
			});
			assertEquals("no-store", answer.getHeader("Cache-Control"));
		}
	}

	@Test public void aDownloadKeepsItsNameTypeAndContent() throws Exception {
		byte[] file = new byte[70000];
		file[0] = '%';
		file[69999] = 7;
		MockHttpServletResponse answer = run(request("GET", "/ws/rest/v1/patientdocuments/patientIdSticker"), (req, res) -> {
			res.setContentType("application/pdf");
			((HttpServletResponse) res).setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"card.pdf\"");
			res.getOutputStream().write(file);
		});
		whole(answer);
		assertArrayEquals(file, answer.getContentAsByteArray());
		assertEquals("application/pdf", answer.getContentType());
		assertEquals("attachment; filename=\"card.pdf\"", answer.getHeader(HttpHeaders.CONTENT_DISPOSITION));
		assertEquals(file.length, answer.getContentLength());
	}

	@Test public void theFilesOfTheFrontendStayCached() throws Exception {
		MockHttpServletRequest request = request("GET", "/spa/openmrs.4f2a.js");
		request.addHeader("If-None-Match", "\"1\"");
		MockHttpServletResponse answer = new MockHttpServletResponse();
		new NoStoreFilter().doFilter(request, answer, (req, res) -> {
			assertEquals("\"1\"", ((HttpServletRequest) req).getHeader("If-None-Match"));
			((HttpServletResponse) res).setHeader("Cache-Control", "max-age=31536000");
			((HttpServletResponse) res).setHeader("ETag", "\"1\"");
			((HttpServletResponse) res).setStatus(304);
		});
		assertEquals(304, answer.getStatus());
		assertEquals("max-age=31536000", answer.getHeader("Cache-Control"));
		assertEquals("\"1\"", answer.getHeader("ETag"));
	}

	private static void whole(MockHttpServletResponse answer) {
		assertEquals(200, answer.getStatus());
		assertEquals(Collections.singletonList("no-store"), answer.getHeaders("Cache-Control"));
		assertNull(answer.getHeader("ETag"));
		assertNull(answer.getHeader("Last-Modified"));
	}

	private static String etag(MockHttpServletRequest request, FilterChain resource) throws Exception {
		MockHttpServletResponse answer = new MockHttpServletResponse();
		new ShallowEtagHeaderFilter().doFilter(request, answer, resource);
		assertNotNull(answer.getHeader("ETag"));
		request.removeAttribute(ShallowEtagHeaderFilter.class.getName() + ".STREAMING");
		return answer.getHeader("ETag");
	}

	private static MockHttpServletResponse run(MockHttpServletRequest request, FilterChain resource) throws Exception {
		MockHttpServletResponse answer = new MockHttpServletResponse();
		new NoStoreFilter().doFilter(request, answer, (req, res) -> new ShallowEtagHeaderFilter().doFilter(req, res, resource));
		return answer;
	}

	private static FilterChain text(String body) {
		return (req, res) -> res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
	}

	private static MockHttpServletRequest request(String method, String path) {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs" + path);
		request.setServletPath(path);
		return request;
	}
}
