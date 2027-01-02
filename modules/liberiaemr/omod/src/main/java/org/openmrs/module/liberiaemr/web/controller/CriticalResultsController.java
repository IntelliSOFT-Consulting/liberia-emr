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
import javax.servlet.http.HttpServletRequest;
import org.openmrs.module.liberiaemr.criticalresults.CriticalResults;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Critical laboratory results (LE-720). {@link CriticalResults} decides who sees and confirms what. At central the results of a
 * client show who confirmed them; nothing is confirmed there, and there is no list across facilities.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/criticalresults")
public class CriticalResultsController {

	@Autowired
	private CriticalResults results;

	void setResults(CriticalResults results) { this.results = results; }

	@RequestMapping(value = "/open", method = RequestMethod.GET)
	@ResponseBody
	public Map<String, Object> open(HttpServletRequest request) {
		Map<String, Object> body = state(!central() && results.mayRead());
		if (Boolean.TRUE.equals(body.get("enabled"))) { body.put("results", results.open(patient -> shown(request, patient))); }
		return body;
	}

	@RequestMapping(value = "/patient/{patient}", method = RequestMethod.GET)
	@ResponseBody
	public Map<String, Object> ofClient(@PathVariable("patient") String patient, HttpServletRequest request) {
		Map<String, Object> body = state(true);
		if (Boolean.TRUE.equals(body.get("enabled"))) { body.put("results", results.ofClient(patient, shown(request, patient), !central())); }
		return body;
	}

	@RequestMapping(value = "/patient/{patient}/result/{result}/seen", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> confirm(@PathVariable("patient") String patient, @PathVariable("result") String result,
	        HttpServletRequest request) {
		if (central()) { return error(HttpStatus.FORBIDDEN, "A critical result is confirmed at the facility where the client is"); }
		return new ResponseEntity<Map<String, Object>>(results.confirm(patient, result, shown(request, patient)), HttpStatus.OK);
	}

	@ExceptionHandler(CriticalResults.Refused.class)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> refused(CriticalResults.Refused e) {
		return error(HttpStatus.valueOf(e.getStatus()), e.getMessage());
	}

	private Map<String, Object> state(boolean here) {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("enabled", here && results.enabled());
		if (Boolean.TRUE.equals(body.get("enabled")) && results.problem() != null) { body.put("problem", results.problem()); }
		return body;
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		Map<String, Object> body = new LinkedHashMap<String, Object>(Collections.<String, Object> singletonMap("error", message));
		body.put("code", status.name());
		return new ResponseEntity<Map<String, Object>>(body, status);
	}

	private static boolean shown(HttpServletRequest request, String patient) { return SensitiveReveals.left(request, patient) > 0; }

	private boolean central() { return instanceRole() == InstanceRole.CENTRAL; }

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() { return InstanceRole.current(); }
}
