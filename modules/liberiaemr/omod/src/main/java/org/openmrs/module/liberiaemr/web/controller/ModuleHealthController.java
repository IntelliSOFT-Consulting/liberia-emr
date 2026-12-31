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

import javax.servlet.http.HttpServletRequest;

import org.openmrs.module.ModuleFactory;
import org.openmrs.module.liberiaemr.web.moduleaccess.FilterMarks;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;

/**
 * Tells the module check (distribution/monitoring/module-check.sh) whether this module is started and every
 * one of its filters ran on this very request. It reads nothing from the database and says only UP or DOWN.
 *
 * <p>Mapped outside /ws/rest, because the check has no account. It is for callers on the server's own network:
 * the gateway names the client in X-Forwarded-For on every request it passes on, and those get a 404.
 */
@Controller
@RequestMapping("/liberiaemr/health")
public class ModuleHealthController {

	static final String UP = "{\"status\":\"UP\"}";

	static final String DOWN = "{\"status\":\"DOWN\"}";

	@RequestMapping(method = RequestMethod.GET)
	public ResponseEntity<String> health(HttpServletRequest request) {
		if (request.getHeader("X-Forwarded-For") != null) {
			return new ResponseEntity<>(HttpStatus.NOT_FOUND);
		}
		boolean up = FilterMarks.complete(request) && ModuleFactory.getStartedModuleById("liberiaemr") != null;
		return ResponseEntity.status(up ? HttpStatus.OK : HttpStatus.SERVICE_UNAVAILABLE)
		        .cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_JSON).body(up ? UP : DOWN);
	}
}
