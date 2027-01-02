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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.HttpServletRequest;

import org.openmrs.Allergies;
import org.openmrs.Allergy;
import org.openmrs.AllergyReaction;
import org.openmrs.Patient;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.allergycheck.AllergyCheck;
import org.openmrs.module.liberiaemr.medicationchart.DoseEntry;
import org.openmrs.module.liberiaemr.medicationchart.DoseRefused;
import org.openmrs.module.liberiaemr.medicationchart.MedicationChart;
import org.openmrs.module.liberiaemr.web.moduleaccess.SensitiveReveals;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
 * The medication chart of one client (LE-710). {@link MedicationChart} decides who reads and records, and what may be
 * saved. Doses are recorded at the facility where the client is, so central only shows them.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/medicationchart/{patient}")
public class MedicationChartController {

	private static final Logger log = LoggerFactory.getLogger(MedicationChartController.class);

	@Autowired
	private MedicationChart chart;

	@Autowired
	private AllergyCheck check;

	void setChart(MedicationChart chart) {
		this.chart = chart;
	}

	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public Map<String, Object> chart(@PathVariable("patient") String patient, HttpServletRequest request) {
		Map<String, Object> body = chart.chart(patient, shown(request, patient), instanceRole() != InstanceRole.CENTRAL);
		body.put("allergies", allergies(patient));
		body.put("allergyCheck", allergyCheck(patient, body.get("medicines"), request));
		return body;
	}

	@RequestMapping(value = "/dose", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> record(@PathVariable("patient") String patient,
	        @RequestBody Map<String, Object> body, HttpServletRequest request) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return atCentral();
		}
		return new ResponseEntity<Map<String, Object>>(chart.record(patient, DoseEntry.of(body), shown(request, patient)),
		        HttpStatus.CREATED);
	}

	/** {@code why} is required. {@code remove} voids the record and puts nothing in its place. */
	@RequestMapping(value = "/dose/{dose}/correction", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> correct(@PathVariable("patient") String patient,
	        @PathVariable("dose") String dose, @RequestBody Map<String, Object> body, HttpServletRequest request) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return atCentral();
		}
		return new ResponseEntity<Map<String, Object>>(
		        chart.correct(patient, dose, DoseEntry.of(body), shown(request, patient)), HttpStatus.CREATED);
	}

	@ExceptionHandler(DoseRefused.class)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> refused(DoseRefused e) {
		HttpStatus status = HttpStatus.CONFLICT;
		switch (e.getKind()) {
			case FORBIDDEN:
				status = HttpStatus.FORBIDDEN;
				break;
			case UNKNOWN:
				status = HttpStatus.NOT_FOUND;
				break;
			case INVALID:
				status = HttpStatus.BAD_REQUEST;
				break;
			default:
		}
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("error", e.getMessage());
		body.put("code", e.getKind().name());
		body.putAll(e.getDetails());
		return new ResponseEntity<Map<String, Object>>(body, status);
	}

	/**
	 * {@code status} is LISTED, NONE (no known allergies was recorded), NOT_RECORDED, or NOT_READ. Read outside the
	 * transaction of the chart, so that a failure here does not take the chart away, and is never shown as none.
	 */
	private static Map<String, Object> allergies(String uuid) {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		try {
			Patient patient = Context.getPatientService().getPatientByUuid(uuid);
			Allergies allergies = Context.getPatientService().getAllergies(patient);
			List<String> names = new ArrayList<String>();
			for (Allergy allergy : allergies) {
				names.add(name(allergy));
			}
			body.put("status", !names.isEmpty() ? "LISTED"
			        : Allergies.NO_KNOWN_ALLERGIES.equals(allergies.getAllergyStatus()) ? "NONE" : "NOT_RECORDED");
			body.put("names", names);
		}
		catch (RuntimeException e) {
			log.warn("The allergies could not be read for the medication chart", e);
			body.clear();
			body.put("status", "NOT_READ");
		}
		return body;
	}

	/**
	 * Which prescriptions match a recorded allergy now, and the reason that was given (LE-721). Null when that could not be read: the
	 * page then says so.
	 */
	private Map<String, Object> allergyCheck(String patient, Object medicines, HttpServletRequest request) {
		if (check == null) {
			return null;
		}
		try {
			Context.requirePrivilege(PrivilegeConstants.GET_ALLERGIES);
			List<String> orders = new ArrayList<String>();
			for (Object medicine : (List<?>) medicines) {
				orders.add((String) ((Map<?, ?>) medicine).get("uuid"));
			}
			return check.ofPrescriptions(patient, orders, AllergyCheckController.hidden(request, patient));
		}
		catch (RuntimeException e) {
			log.warn("The medicines could not be compared with the allergies for the medication chart", e);
			return null;
		}
	}

	private static String name(Allergy allergy) {
		StringBuilder name = new StringBuilder(allergy.getAllergen().isCoded()
		        ? allergy.getAllergen().getCodedAllergen().getName().getName() : allergy.getAllergen().getNonCodedAllergen());
		String before = " (";
		for (AllergyReaction reaction : allergy.getReactions()) {
			name.append(before).append(reaction.getReactionNonCoded() != null ? reaction.getReactionNonCoded()
			        : reaction.getReaction().getName().getName());
			before = ", ";
		}
		return before.equals(", ") ? name.append(')').toString() : name.toString();
	}

	private static ResponseEntity<Map<String, Object>> atCentral() {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("error", "Doses are recorded at the facility where the client is");
		body.put("code", "FORBIDDEN");
		return new ResponseEntity<Map<String, Object>>(body, HttpStatus.FORBIDDEN);
	}

	private static boolean shown(HttpServletRequest request, String patient) {
		return SensitiveReveals.left(request, patient) > 0;
	}

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() {
		return InstanceRole.current();
	}
}
