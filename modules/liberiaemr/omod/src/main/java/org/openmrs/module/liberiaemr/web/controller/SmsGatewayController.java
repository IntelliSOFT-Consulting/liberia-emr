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

import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.reminders.ReminderSender;
import org.openmrs.module.liberiaemr.sms.SmsGatewayService;
import org.openmrs.module.liberiaemr.sms.SmsResult;
import org.openmrs.module.liberiaemr.sms.SmsStatus;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * For the administrator of the SMS gateway (ADR 0017): its state, the balance, the send records, and one
 * test message with a fixed text. There is no address that sends a text of the caller's choice, and there
 * must not be one. Every call needs Manage SMS Gateway.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/sms")
public class SmsGatewayController {

	static final String PRIVILEGE = "Manage SMS Gateway";

	@Autowired
	private SmsGatewayService service;

	@Autowired
	private ReminderSender reminders;

	void setService(SmsGatewayService service) {
		this.service = service;
	}

	void setReminders(ReminderSender reminders) {
		this.reminders = reminders;
	}

	@RequestMapping(value = "/status", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> status() {
		return permitted() ? ok(service.getStatus()) : forbidden();
	}

	@RequestMapping(value = "/balance", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> balance() {
		return permitted() ? ok(service.getBalance()) : forbidden();
	}

	@RequestMapping(value = "/messages", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> messages(@RequestParam(value = "limit", defaultValue = "50") int limit) {
		if (!permitted()) {
			return forbidden();
		}
		return ok(Collections.<String, Object> singletonMap("results", service.getMessages(Math.min(Math.max(1, limit),
		    200))));
	}

	/** The reminder job: its settings, what is missing, and how many were due and sent. Nothing about a client. */
	@RequestMapping(value = "/reminders", method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> reminders() {
		return permitted() ? ok(reminders.getStatus()) : forbidden();
	}

	/**
	 * @param body {"to": "the number"} and nothing else
	 * @return 200 with the outcome, also when the provider refused; 400 for a bad request or number, 429
	 *         for a second test too soon, 503 when the gateway is off or not configured
	 */
	@RequestMapping(value = "/test", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> test(@RequestBody(required = false) Map<String, Object> body) {
		if (!permitted()) {
			return forbidden();
		}
		if (body == null || body.size() != 1 || !(body.get("to") instanceof String)) {
			return error(HttpStatus.BAD_REQUEST, "Send {\"to\": \"<phone number>\"} only: the text is fixed");
		}
		SmsResult result = service.sendTest((String) body.get("to"), currentUser());
		Map<String, Object> answer = new LinkedHashMap<String, Object>();
		answer.put("status", result.getStatus().name());
		answer.put("reason", result.getReason());
		answer.put("provider", result.getProvider());
		answer.put("providerMessageId", result.getProviderMessageId());
		answer.put("to", result.getMaskedNumber());
		answer.put("uuid", result.getUuid());
		Date next = result.getNextAttempt();
		answer.put("nextAttempt", next == null ? null : next.getTime());
		return new ResponseEntity<Map<String, Object>>(answer, httpStatus(result));
	}

	private static HttpStatus httpStatus(SmsResult result) {
		if (result.getStatus() != SmsStatus.NOT_SENT) {
			return HttpStatus.OK;
		}
		if (SmsResult.REASON_LIMIT.equals(result.getReason())) {
			return HttpStatus.TOO_MANY_REQUESTS;
		}
		if (SmsResult.REASON_OFF.equals(result.getReason()) || SmsResult.REASON_NOT_CONFIGURED.equals(result
		        .getReason())) {
			return HttpStatus.SERVICE_UNAVAILABLE;
		}
		return HttpStatus.BAD_REQUEST;
	}

	/** Overridden in tests, which have no OpenMRS context. */
	protected boolean permitted() {
		return Context.isAuthenticated() && Context.hasPrivilege(PRIVILEGE);
	}

	protected User currentUser() {
		return Context.getAuthenticatedUser();
	}

	private static ResponseEntity<Map<String, Object>> ok(Map<String, Object> body) {
		return new ResponseEntity<Map<String, Object>>(body, HttpStatus.OK);
	}

	private static ResponseEntity<Map<String, Object>> forbidden() {
		return error(HttpStatus.FORBIDDEN, PRIVILEGE + " is required");
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
