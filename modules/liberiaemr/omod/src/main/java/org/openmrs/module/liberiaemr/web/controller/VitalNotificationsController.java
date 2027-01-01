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
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.module.liberiaemr.notification.VitalNotifications;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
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
 * Printed birth and death notifications (LE-709): which ones a patient has, their numbers and their prints. The answers
 * on the paper are read from the encounter itself. Nothing is sent to another system. Central answers that it has no
 * such page: a print recorded there would not reach the facility.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/vitalnotifications")
public class VitalNotificationsController {

	@Autowired
	private VitalNotifications notifications;

	void setNotifications(VitalNotifications notifications) {
		this.notifications = notifications;
	}

	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> list(@RequestParam(value = "patient", required = false) String patient) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return new ResponseEntity<>(Collections.<String, Object> singletonMap("available", false), HttpStatus.OK);
		}
		if (StringUtils.isBlank(patient)) {
			return error(HttpStatus.BAD_REQUEST, "patient is required");
		}
		try {
			Map<String, Object> body = new LinkedHashMap<>();
			body.put("available", true);
			body.putAll(notifications.list(patient));
			return new ResponseEntity<>(body, HttpStatus.OK);
		}
		catch (APIAuthenticationException e) {
			return error(HttpStatus.FORBIDDEN, e.getMessage());
		}
		catch (VitalNotifications.UnknownRecordException e) {
			return error(HttpStatus.NOT_FOUND, e.getMessage());
		}
	}

	/** {@code {"encounter": uuid, "record": uuid, "reason": text}}. The reason is needed from the second print on. */
	@RequestMapping(method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> print(@RequestBody Map<String, Object> body) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return error(HttpStatus.CONFLICT, "Notifications are printed at the facility");
		}
		String encounter = text(body, "encounter");
		String record = text(body, "record");
		if (encounter == null || record == null) {
			return error(HttpStatus.BAD_REQUEST, "encounter and record are required");
		}
		try {
			return new ResponseEntity<>(notifications.print(encounter, record, text(body, "reason")), HttpStatus.CREATED);
		}
		catch (APIAuthenticationException e) {
			return error(HttpStatus.FORBIDDEN, e.getMessage());
		}
		catch (VitalNotifications.UnknownRecordException e) {
			return error(HttpStatus.NOT_FOUND, e.getMessage());
		}
		catch (VitalNotifications.ReasonRequiredException e) {
			return error(HttpStatus.CONFLICT, e.getMessage());
		}
	}

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() {
		return InstanceRole.current();
	}

	private static String text(Map<String, Object> body, String name) {
		Object value = body == null ? null : body.get(name);
		return value instanceof String ? StringUtils.trimToNull((String) value) : null;
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
