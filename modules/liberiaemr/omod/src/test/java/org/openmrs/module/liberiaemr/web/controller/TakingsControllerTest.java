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
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.module.liberiaemr.takings.TakingsStore;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletResponse;

public class TakingsControllerTest {

	private InstanceRole role = InstanceRole.FACILITY;

	private TakingsStore store;

	private TakingsController controller;

	@Before
	public void setUp() {
		store = mock(TakingsStore.class);
		Map<String, Object> day = new LinkedHashMap<String, Object>();
		day.put("scope", "own");
		for (String part : new String[] { "payments", "voided", "refunds" }) {
			day.put(part, Collections.emptyList());
		}
		when(store.day(any(), any())).thenReturn(day);
		controller = new TakingsController() {

			@Override
			protected InstanceRole instanceRole() {
				return role;
			}

			@Override
			protected String currentUsername() {
				return "tester";
			}
		};
		controller.setStore(store);
	}

	@Test
	public void readsTodayUnlessAnEarlierDayIsAsked() {
		ResponseEntity<Map<String, Object>> response = controller.day(null, " ");
		assertEquals(HttpStatus.OK, response.getStatusCode());
		assertEquals(true, response.getBody().get("available"));
		verify(store).day(LocalDate.now(), null);
		controller.day("2026-12-30", "some-user");
		verify(store).day(LocalDate.of(2026, 12, 30), "some-user");
	}

	@Test
	public void refusesADayThatIsNotOneOrHasNotCome() throws Exception {
		for (String date : new String[] { "30/12/2026", "2026-02-30", LocalDate.now().plusDays(1).toString(), "0001-01-01" }) {
			assertEquals(date, HttpStatus.BAD_REQUEST, controller.day(date, null).getStatusCode());
			assertEquals(date, 400, export(date).getStatus());
		}
		verifyNoInteractions(store);
	}

	@Test
	public void aRefusalHoldsNoFigureInEitherForm() throws Exception {
		when(store.day(any(), any())).thenThrow(new APIAuthenticationException("no"));
		ResponseEntity<Map<String, Object>> response = controller.day(null, "other");
		assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
		assertEquals(Collections.singleton("error"), response.getBody().keySet());
		MockHttpServletResponse file = export(null);
		assertEquals(403, file.getStatus());
		assertEquals("no", file.getContentAsString());
		assertFalse(file.containsHeader("Content-Disposition"));
	}

	/** Not an empty answer, which would read as no money taken. */
	@Test(expected = IllegalStateException.class)
	public void aFailureIsNotAnswered() {
		when(store.day(any(), any())).thenThrow(new IllegalStateException("database"));
		controller.day(null, null);
	}

	@Test
	public void theFileIsNamedForTheDay() throws Exception {
		MockHttpServletResponse file = export("2026-12-30");
		assertEquals(200, file.getStatus());
		assertTrue(file.getContentType().startsWith("text/csv"));
		assertEquals("attachment; filename=\"takings-2026-12-30.csv\"", file.getHeader("Content-Disposition"));
		assertTrue(file.getContentAsString().startsWith("date,facility,type,counted,time,"));
	}

	@Test
	public void centralHoldsNoTakings() throws Exception {
		role = InstanceRole.CENTRAL;
		assertEquals(Collections.<String, Object> singletonMap("available", false), controller.day(null, null).getBody());
		assertEquals(404, export(null).getStatus());
		verifyNoInteractions(store);
	}

	private MockHttpServletResponse export(String date) throws Exception {
		MockHttpServletResponse response = new MockHttpServletResponse();
		controller.export(date, null, response);
		return response;
	}
}
