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
import java.util.Map;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.audit.AuditLogQuery;
import org.openmrs.module.liberiaemr.audit.AuditLogStore;
import org.openmrs.module.liberiaemr.viewlog.ViewLogStore;
import org.openmrs.module.liberiaemr.viewlog.ViewLogWriter;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Who opened a client's record (LE-717), for the readers of the audit log: Get Audit Logs is needed. It only reads.
 * The search is sent as a body, because an address is kept in the log of the web server and can hold an identifier.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/viewlog")
public class ViewLogController {

	private static final Logger log = LoggerFactory.getLogger(ViewLogController.class);

	@Autowired
	private ViewLogStore store;

	@RequestMapping(value = "/search", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> search(@RequestBody Map<String, Object> body) {
		if (!Context.isAuthenticated() || !Context.hasPrivilege(AuditLogStore.PRIVILEGE)) {
			return error(HttpStatus.FORBIDDEN, AuditLogStore.PRIVILEGE + " is required");
		}
		AuditLogQuery query;
		try {
			query = AuditLogQuery.parse(text(body, "from"), text(body, "to"), text(body, "user"), null, null, null,
			    number(body, "startIndex"), number(body, "limit"));
		}
		catch (IllegalArgumentException e) {
			return error(HttpStatus.BAD_REQUEST, e.getMessage());
		}
		try {
			Map<String, Object> page = store.list(query, text(body, "client"));
			page.put("writing", ViewLogWriter.get().isWriting());
			return new ResponseEntity<Map<String, Object>>(page, HttpStatus.OK);
		}
		catch (IllegalStateException e) {
			log.error("The log of opened records is not shown, because the audit log cannot be written", e);
			return error(HttpStatus.SERVICE_UNAVAILABLE, "The audit log cannot be written on this server, so this log is not shown");
		}
	}

	private static String text(Map<String, Object> body, String name) {
		return body.get(name) == null ? null : StringUtils.trimToNull(String.valueOf(body.get(name)));
	}

	private static Integer number(Map<String, Object> body, String name) {
		Object value = body.get(name);
		if (value == null || value instanceof Integer) {
			return (Integer) value;
		}
		throw new IllegalArgumentException(name + " must be a whole number");
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
