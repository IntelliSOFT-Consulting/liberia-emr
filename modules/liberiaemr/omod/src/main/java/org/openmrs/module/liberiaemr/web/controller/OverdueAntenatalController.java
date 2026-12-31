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

import org.openmrs.api.APIAuthenticationException;
import org.openmrs.module.liberiaemr.antenatal.OverdueAntenatalStore;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

/**
 * The facility's overdue antenatal contacts (LE-671). {@link OverdueAntenatalStore} decides who may read them. Central
 * keeps no working list across facilities, as with the patient queues, so there it answers
 * {@code available: false}.
 */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/overdueantenatal")
public class OverdueAntenatalController {

	@Autowired
	private OverdueAntenatalStore store;

	void setStore(OverdueAntenatalStore store) {
		this.store = store;
	}

	/**
	 * @param direction {@code desc} (the default: longest overdue first) or {@code asc}
	 */
	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> list(
	        @RequestParam(value = "direction", required = false) String direction,
	        @RequestParam(value = "startIndex", required = false) Integer startIndex,
	        @RequestParam(value = "limit", required = false) Integer limit) {
		if (instanceRole() == InstanceRole.CENTRAL) {
			return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("available", false),
			        HttpStatus.OK);
		}
		if (direction != null && !"asc".equals(direction) && !"desc".equals(direction)) {
			return error(HttpStatus.BAD_REQUEST, "direction must be asc or desc");
		}
		int from = startIndex == null ? 0 : Math.max(0, startIndex);
		int size = limit == null ? OverdueAntenatalStore.DEFAULT_LIMIT : Math.min(Math.max(1, limit), OverdueAntenatalStore.MAX_LIMIT);
		try {
			Map<String, Object> body = new LinkedHashMap<String, Object>();
			body.put("available", true);
			body.putAll(store.list(!"asc".equals(direction), from, size));
			return new ResponseEntity<Map<String, Object>>(body, HttpStatus.OK);
		}
		catch (APIAuthenticationException e) {
			return error(HttpStatus.FORBIDDEN, e.getMessage());
		}
		catch (FacilityList.UnknownFacilityException e) {
			return error(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
		}
	}

	/** Overridden in tests, which cannot set the process environment. */
	protected InstanceRole instanceRole() {
		return InstanceRole.current();
	}

	private static ResponseEntity<Map<String, Object>> error(HttpStatus status, String message) {
		return new ResponseEntity<Map<String, Object>>(Collections.<String, Object> singletonMap("error", message), status);
	}
}
