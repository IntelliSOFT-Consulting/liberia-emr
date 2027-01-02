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
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

import javax.servlet.http.HttpServletRequest;

import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.allergycheck.AllergyCheck;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * What the allergy check says, for the order form, the dispensing page and the medication chart (LE-721). The check itself is on
 * the save of a prescription ({@link AllergyCheck}). Reading needs Get Allergies, as the allergies themselves do.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/allergycheck/{patient}")
public class AllergyCheckController {

	private static final int MOST = 200;

	@Autowired
	private AllergyCheck check;

	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> compare(@PathVariable("patient") String patient,
	        @RequestParam(value = "drug", required = false) List<String> drugs,
	        @RequestParam(value = "order", required = false) List<String> orders, HttpServletRequest request) {
		if (!Context.hasPrivilege(PrivilegeConstants.GET_ALLERGIES)) {
			return error(HttpStatus.FORBIDDEN, PrivilegeConstants.GET_ALLERGIES + " is required");
		}
		if ((drugs == null) == (orders == null) || (drugs == null ? orders : drugs).size() > MOST) {
			return error(HttpStatus.BAD_REQUEST, "Name medicines or prescriptions, and no more than " + MOST);
		}
		Map<String, Object> found = drugs != null ? check.compare(patient, drugs) : check.ofPrescriptions(patient, orders, hidden(request, patient));
		return found == null ? error(HttpStatus.NOT_FOUND, "No such client") : new ResponseEntity<Map<String, Object>>(found, HttpStatus.OK);
	}

	/** {@code drug} and {@code reason}. It is kept until the same user saves the prescription. */
	@RequestMapping(value = "/reason", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> reason(@PathVariable("patient") String patient, @RequestBody Map<String, String> body) {
		if (!Context.isAuthenticated() || !Context.hasPrivilege(PrivilegeConstants.GET_ALLERGIES)) {
			return error(HttpStatus.FORBIDDEN, PrivilegeConstants.GET_ALLERGIES + " is required");
		}
		String wrong = check.keep(patient, body.get("drug"), body.get("reason"));
		return wrong != null ? error(HttpStatus.BAD_REQUEST, wrong)
		        : new ResponseEntity<Map<String, Object>>(check.compare(patient, Collections.singletonList(body.get("drug"))), HttpStatus.OK);
	}

	/** The medicines whose names this user does not see now (ADR 0016). */
	static Predicate<String> hidden(HttpServletRequest request, String patient) {
		SensitiveSettings settings = SensitiveSettings.read();
		if (!settings.enabled() || SensitiveReveals.left(request, patient) > 0) {
			return concept -> false;
		}
		SensitiveRules rules = settings.rules();
		return concept -> rules.hidesEverything() || rules.lists(SensitiveRules.ANSWERS, concept);
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
