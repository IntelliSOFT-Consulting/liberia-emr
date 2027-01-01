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

import static org.junit.Assert.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.module.liberiaemr.notification.VitalNotifications;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

public class VitalNotificationsControllerTest {

	private InstanceRole role = InstanceRole.FACILITY;

	private VitalNotifications notifications;

	private VitalNotificationsController controller;

	@Before
	public void setUp() {
		notifications = mock(VitalNotifications.class);
		controller = new VitalNotificationsController() {

			@Override
			protected InstanceRole instanceRole() {
				return role;
			}
		};
		controller.setNotifications(notifications);
	}

	@Test
	public void listsForOnePatient() {
		when(notifications.list("p")).thenReturn(Collections.<String, Object> singletonMap("hidden", false));
		ResponseEntity<Map<String, Object>> response = controller.list("p");
		assertEquals(HttpStatus.OK, response.getStatusCode());
		assertEquals(true, response.getBody().get("available"));
		assertEquals(false, response.getBody().get("hidden"));
		assertEquals(HttpStatus.BAD_REQUEST, controller.list(" ").getStatusCode());
	}

	@Test
	public void recordsAPrintWithItsReason() {
		when(notifications.print("e", "r", "lost")).thenReturn(Collections.<String, Object> singletonMap("number", "BN-1"));
		ResponseEntity<Map<String, Object>> response = controller.print(body("e", "r", " lost "));
		assertEquals(HttpStatus.CREATED, response.getStatusCode());
		assertEquals("BN-1", response.getBody().get("number"));
		controller.print(body("e", "r", "  "));
		verify(notifications).print("e", "r", null);
		assertEquals(HttpStatus.BAD_REQUEST, controller.print(body(null, "r", null)).getStatusCode());
		assertEquals(HttpStatus.BAD_REQUEST, controller.print(null).getStatusCode());
	}

	@Test
	public void saysWhyItRefuses() {
		when(notifications.print(any(), any(), any())).thenThrow(new VitalNotifications.ReasonRequiredException())
		        .thenThrow(new VitalNotifications.UnknownRecordException()).thenThrow(new APIAuthenticationException("no"));
		assertEquals(HttpStatus.CONFLICT, controller.print(body("e", "r", null)).getStatusCode());
		assertEquals(HttpStatus.NOT_FOUND, controller.print(body("e", "r", null)).getStatusCode());
		assertEquals(HttpStatus.FORBIDDEN, controller.print(body("e", "r", null)).getStatusCode());
	}

	@Test
	public void centralPrintsNothing() {
		role = InstanceRole.CENTRAL;
		assertEquals(false, controller.list("p").getBody().get("available"));
		assertEquals(HttpStatus.CONFLICT, controller.print(body("e", "r", null)).getStatusCode());
		verifyNoInteractions(notifications);
	}

	private static Map<String, Object> body(String encounter, String record, String reason) {
		Map<String, Object> body = new HashMap<>();
		body.put("encounter", encounter);
		body.put("record", record);
		body.put("reason", reason);
		return body;
	}
}
