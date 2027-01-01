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
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.User;
import org.openmrs.module.liberiaemr.reminders.ReminderSender;
import org.openmrs.module.liberiaemr.sms.SmsGatewayService;
import org.openmrs.module.liberiaemr.sms.SmsResult;
import org.openmrs.module.liberiaemr.sms.SmsStatus;
import org.springframework.http.ResponseEntity;

public class SmsGatewayControllerTest {

	private static final String NUMBER = "+231990000001";

	private final User user = new User(1);

	private boolean permitted = true;

	private SmsGatewayService service;

	private ReminderSender reminders;

	private SmsGatewayController controller;

	@Before
	public void setUp() {
		service = mock(SmsGatewayService.class);
		controller = new SmsGatewayController() {

			@Override
			protected boolean permitted() {
				return permitted;
			}

			@Override
			protected User currentUser() {
				return user;
			}
		};
		controller.setService(service);
		reminders = mock(ReminderSender.class);
		controller.setReminders(reminders);
	}

	private static SmsResult result(SmsStatus status, String reason) {
		SmsResult result = mock(SmsResult.class);
		when(result.getStatus()).thenReturn(status);
		when(result.getReason()).thenReturn(reason);
		return result;
	}

	private int test(SmsResult result) {
		when(service.sendTest(any(), any())).thenReturn(result);
		return controller.test(Collections.<String, Object> singletonMap("to", NUMBER)).getStatusCodeValue();
	}

	@Test
	public void everyCallNeedsThePrivilege() {
		permitted = false;
		assertEquals(403, controller.status().getStatusCodeValue());
		assertEquals(403, controller.balance().getStatusCodeValue());
		assertEquals(403, controller.messages(10).getStatusCodeValue());
		assertEquals(403, controller.test(Collections.<String, Object> singletonMap("to", NUMBER)).getStatusCodeValue());
		assertEquals(403, controller.reminders().getStatusCodeValue());
		verifyNoInteractions(service, reminders);
		assertEquals("Manage SMS Gateway", SmsGatewayController.PRIVILEGE);
	}

	@Test
	public void theReminderJobsState() {
		when(reminders.getStatus()).thenReturn(Collections.<String, Object> singletonMap("enabled", false));
		assertEquals(200, controller.reminders().getStatusCodeValue());
		assertEquals(false, controller.reminders().getBody().get("enabled"));
	}

	@Test
	public void aTestTakesANumberAndNothingElse() {
		Map<String, Object> withText = new HashMap<String, Object>();
		withText.put("to", NUMBER);
		withText.put("text", "my own words");
		assertEquals(400, controller.test(withText).getStatusCodeValue());
		assertEquals(400, controller.test(null).getStatusCodeValue());
		assertEquals(400, controller.test(Collections.<String, Object> singletonMap("to", 7)).getStatusCodeValue());
		verify(service, never()).sendTest(any(), any());
	}

	@Test
	public void theOutcomeOfATest() {
		assertEquals(200, test(result(SmsStatus.ACCEPTED, null)));
		assertEquals(200, test(result(SmsStatus.REFUSED, "http-400")));
		assertEquals(429, test(result(SmsStatus.NOT_SENT, SmsResult.REASON_LIMIT)));
		assertEquals(503, test(result(SmsStatus.NOT_SENT, SmsResult.REASON_OFF)));
		assertEquals(503, test(result(SmsStatus.NOT_SENT, SmsResult.REASON_NOT_CONFIGURED)));
		assertEquals(400, test(result(SmsStatus.NOT_SENT, SmsResult.REASON_INVALID_NUMBER)));
		SmsResult accepted = result(SmsStatus.ACCEPTED, null);
		when(service.sendTest(NUMBER, user)).thenReturn(accepted);
		ResponseEntity<Map<String, Object>> answer = controller.test(Collections.<String, Object> singletonMap("to",
		    NUMBER));
		assertTrue(answer.getBody().containsKey("providerMessageId"));
		assertFalse(answer.toString().contains("990000001"));
	}

	@Test
	public void theListIsBounded() {
		controller.messages(100000);
		verify(service).getMessages(200);
		controller.messages(-5);
		verify(service).getMessages(1);
		verify(service, never()).getMessages(100000);
	}

	/** An address that sends a text of the caller's choice would go around the consent rules. */
	@Test
	public void onlyTheTestCanSend() {
		int posts = 0;
		for (Method method : SmsGatewayController.class.getDeclaredMethods()) {
			org.springframework.web.bind.annotation.RequestMapping mapping = method
			        .getAnnotation(org.springframework.web.bind.annotation.RequestMapping.class);
			if (mapping != null && !"GET".equals(mapping.method()[0].name())) {
				posts++;
				assertEquals("/test", mapping.value()[0]);
			}
		}
		assertEquals(1, posts);
	}
}
