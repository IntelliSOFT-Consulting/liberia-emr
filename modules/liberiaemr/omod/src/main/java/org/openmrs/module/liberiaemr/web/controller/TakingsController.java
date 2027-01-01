/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.controller;

import javax.servlet.http.HttpServletResponse;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.takings.TakingsCsv;
import org.openmrs.module.liberiaemr.takings.TakingsStore;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * The takings of one day (LE-34), as JSON and as CSV. {@link TakingsStore} decides whose takings the caller
 * may read, for both. Bills are not sent to central, so there the list answers {@code available: false}.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/takings")
public class TakingsController {

	private static final Logger log = LoggerFactory.getLogger(TakingsController.class);

	@Autowired
	private TakingsStore store;

	void setStore(TakingsStore store) {
		this.store = store;
	}

	/**
	 * @param date {@code yyyy-MM-dd} in the server's time zone; today when left out, and never later
	 * @param cashier the uuid of one cashier's user; left out, every cashier the caller may read
	 */
	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> day(@RequestParam(value = "date", required = false) String date,
	        @RequestParam(value = "cashier", required = false) String cashier) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("available", false),
			        HttpStatus.OK);
		}
		try {
			Map<String, Object> body = new LinkedHashMap<String, Object>();
			body.put("available", true);
			body.putAll(store.day(parse(date), StringUtils.trimToNull(cashier)));
			return new ResponseEntity<Map<String, Object>>(body, HttpStatus.OK);
		}
		catch (APIAuthenticationException e) {
			return error(HttpStatus.FORBIDDEN, e.getMessage());
		}
		catch (IllegalArgumentException e) {
			return error(HttpStatus.BAD_REQUEST, e.getMessage());
		}
	}

	/** Written to the response itself, as the audit log's export is: the REST module has no converter for a file. */
	@RequestMapping(value = "/export", method = RequestMethod.GET)
	public void export(@RequestParam(value = "date", required = false) String date,
	        @RequestParam(value = "cashier", required = false) String cashier, HttpServletResponse response)
	        throws IOException {
		if (instanceRole() == InstanceRole.CENTRAL) {
			write(response, HttpStatus.NOT_FOUND, "text/plain", "Takings are kept at the facilities");
			return;
		}
		try {
			LocalDate day = parse(date);
			Map<String, Object> takings = store.day(day, StringUtils.trimToNull(cashier));
			log.info("Takings of {} exported by {}, scope {}", day, currentUsername(), takings.get("scope"));
			response.setHeader("Content-Disposition", "attachment; filename=\"takings-" + day + ".csv\"");
			write(response, HttpStatus.OK, "text/csv", TakingsCsv.of(takings));
		}
		catch (APIAuthenticationException e) {
			write(response, HttpStatus.FORBIDDEN, "text/plain", e.getMessage());
		}
		catch (IllegalArgumentException e) {
			write(response, HttpStatus.BAD_REQUEST, "text/plain", e.getMessage());
		}
	}

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() {
		return InstanceRole.current();
	}

	/** Overridden in tests, which have no OpenMRS context. */
	protected String currentUsername() {
		return Context.getAuthenticatedUser().getUsername();
	}

	private static LocalDate parse(String date) {
		LocalDate today = LocalDate.now();
		if (StringUtils.isBlank(date)) {
			return today;
		}
		LocalDate day;
		try {
			day = LocalDate.parse(date.trim());
		}
		catch (DateTimeParseException e) {
			throw new IllegalArgumentException("date must be yyyy-MM-dd");
		}
		if (day.isAfter(today) || day.getYear() < 1900) {
			throw new IllegalArgumentException("date must be today or an earlier day");
		}
		return day;
	}

	private static void write(HttpServletResponse response, HttpStatus status, String type, String text)
	        throws IOException {
		response.setStatus(status.value());
		response.setContentType(type + ";charset=UTF-8");
		response.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
