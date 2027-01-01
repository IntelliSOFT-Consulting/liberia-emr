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

import java.util.LinkedHashMap;
import java.util.Map;
import javax.servlet.http.HttpServletRequest;
import org.openmrs.module.liberiaemr.imaging.Imaging;
import org.openmrs.module.liberiaemr.imaging.ImagingRefused;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * Imaging requests and reports (LE-716). {@link Imaging} decides who may do what. At central the requests of a client are
 * read only, and there is no work list across facilities.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/imaging")
public class ImagingController {

	@Autowired
	private Imaging imaging;

	void setImaging(Imaging imaging) { this.imaging = imaging; }

	@RequestMapping(value = "/open", method = RequestMethod.GET)
	@ResponseBody
	public Map<String, Object> open(HttpServletRequest request) {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("available", !central());
		if (!central()) { body.put("results", imaging.open(patient -> shown(request, patient))); }
		return body;
	}

	@RequestMapping(value = "/patient/{patient}", method = RequestMethod.GET)
	@ResponseBody
	public Map<String, Object> ofClient(@PathVariable("patient") String patient, HttpServletRequest request) {
		return imaging.ofClient(patient, shown(request, patient), !central());
	}

	@RequestMapping(value = "/patient/{patient}/request", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> request(@PathVariable("patient") String patient,
	        @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return central() ? atCentral() : new ResponseEntity<Map<String, Object>>(
		        imaging.request(patient, body, shown(request, patient)), HttpStatus.CREATED);
	}

	/** {@code outcome} is DONE, NOT_DONE or CANCELLED. DONE takes the report with it, or without it until it is written. */
	@RequestMapping(value = "/patient/{patient}/request/{uuid}/result", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> result(@PathVariable("patient") String patient, @PathVariable("uuid") String uuid,
	        @RequestBody Map<String, Object> body, HttpServletRequest request) {
		return central() ? atCentral() : new ResponseEntity<Map<String, Object>>(
		        imaging.result(patient, uuid, body, shown(request, patient)), HttpStatus.CREATED);
	}

	@ExceptionHandler(ImagingRefused.class)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> refused(ImagingRefused e) {
		HttpStatus[] statuses = { HttpStatus.FORBIDDEN, HttpStatus.NOT_FOUND, HttpStatus.BAD_REQUEST, HttpStatus.CONFLICT };
		return answer(statuses[e.getKind().ordinal()], e.getKind().name(), e.getMessage());
	}

	/** A number or a list where words belong. */
	@ExceptionHandler(ClassCastException.class)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> malformed(ClassCastException e) {
		return answer(HttpStatus.BAD_REQUEST, "INVALID", "The request could not be read");
	}

	private static ResponseEntity<Map<String, Object>> atCentral() {
		return answer(HttpStatus.FORBIDDEN, "FORBIDDEN", "Imaging is recorded at the facility where the client is");
	}

	private static ResponseEntity<Map<String, Object>> answer(HttpStatus status, String code, String error) {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("error", error);
		body.put("code", code);
		return new ResponseEntity<Map<String, Object>>(body, status);
	}

	private static boolean shown(HttpServletRequest request, String patient) { return SensitiveReveals.left(request, patient) > 0; }

	private boolean central() { return instanceRole() == InstanceRole.CENTRAL; }

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() { return InstanceRole.current(); }
}
