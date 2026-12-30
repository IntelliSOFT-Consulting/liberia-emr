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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.audit.AuditLogWriter;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals;
import org.openmrs.module.web.WebModuleUtil;
import org.openmrs.module.web.filter.ModuleFilterMapping;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.util.PrivilegeConstants;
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
 * Shows one patient's sensitive values to a permitted user for a few minutes, and hides them again
 * (ADR 0016). Every reveal is in the audit log before a value is sent. The log never has the value.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/sensitivevalues")
public class SensitiveValuesController {
	/** The event's name in the audit log viewer. */
	static final String EVENT = "org.openmrs.module.liberiaemr.SensitiveValuesShown";
	private static final Log log = LogFactory.getLog(SensitiveValuesController.class);

	@Autowired
	private AuditLogWriter audit;

	void setAudit(AuditLogWriter audit) { this.audit = audit; }

	/** What the chart needs to draw its control. Off, it says only that. */
	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> status(@RequestParam(value = "patient", required = false) String patient,
	        HttpServletRequest request) {
		if (!Context.isAuthenticated()) { return error(HttpStatus.UNAUTHORIZED, "Not authenticated"); }
		SensitiveSettings settings = SensitiveSettings.read();
		Map<String, Object> status = new LinkedHashMap<>();
		status.put("enabled", settings.enabled());
		if (settings.enabled()) {
			status.put("permitted", SensitiveReveals.permitted());
			status.put("minutes", settings.minutes());
			status.put("secondsLeft", seconds(SensitiveReveals.left(request, patient)));
			if (settings.rules().hidesEverything()) { status.put("problem", settings.rules().problem()); }
			if (Context.hasPrivilege(PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES)) { status.put("warnings", warnings(settings)); }
		}
		return new ResponseEntity<>(status, HttpStatus.OK);
	}

	/** {@code {"patient": uuid}} */
	@RequestMapping(method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> show(@RequestBody Map<String, Object> body, HttpServletRequest request) {
		if (!Context.isAuthenticated()) { return error(HttpStatus.UNAUTHORIZED, "Not authenticated"); }
		if (!SensitiveReveals.permitted()) { return error(HttpStatus.FORBIDDEN, SensitiveSettings.PRIVILEGE + " is required"); }
		SensitiveSettings settings = SensitiveSettings.read();
		if (!settings.enabled()) { return error(HttpStatus.CONFLICT, "Sensitive values are not hidden on this server"); }
		Object patient = body == null ? null : body.get("patient");
		// The service applies the caller's own right to see the patient.
		if (!(patient instanceof String) || Context.getPatientService().getPatientByUuid((String) patient) == null) {
			return error(HttpStatus.NOT_FOUND, "No such patient");
		}
		Date now = new Date();
		long length = settings.minutes() * 60000L;
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("patient", patient);
		details.put("minutes", settings.minutes());
		try { audit.record(EVENT, (String) patient, Context.getAuthenticatedUser(), details, now); }
		catch (RuntimeException e) {
			log.error("A reveal of sensitive values could not be audited, so it was refused", e);
			return error(HttpStatus.SERVICE_UNAVAILABLE, "This could not be recorded in the audit log, so the values stay hidden");
		}
		SensitiveReveals.start(request, (String) patient, now.getTime() + length);
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("secondsLeft", seconds(length)), HttpStatus.CREATED);
	}

	@RequestMapping(method = RequestMethod.DELETE)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> hide(HttpServletRequest request) {
		SensitiveReveals.end(request);
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("secondsLeft", 0L), HttpStatus.OK);
	}

	/** For an administrator: rules that protect nothing, and a server that would send FHIR past the filter. */
	private static List<String> warnings(SensitiveSettings settings) {
		List<String> warnings = new ArrayList<>();
		for (String unknown : SensitiveRecords.unknown(settings.rules())) { warnings.add("Not on this server: " + unknown); }
		String before = before(WebModuleUtil.getFilterMappings());
		if (before != null) { warnings.add("The module filter '" + before + "' runs before the one that hides values"); }
		return warnings;
	}

	/** The first filter of another module that runs before ours and that serves records, or null. */
	static String before(Iterable<ModuleFilterMapping> mappings) {
		for (ModuleFilterMapping mapping : mappings) {
			if ("sensitiveValueFilter".equals(mapping.getFilterName())) { return null; }
			for (String pattern : mapping.getUrlPatterns()) {
				if (pattern.contains("fhir2") || pattern.contains("/ws/")) { return mapping.getFilterName(); }
			}
		}
		return null;
	}

	private static long seconds(long millis) { return (millis + 999) / 1000; }

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
