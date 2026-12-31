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
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.Map;

import org.junit.Before;
import org.junit.Test;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.module.liberiaemr.antenatal.OverdueAntenatalStore;
import org.openmrs.module.liberiaemr.facilitylist.FacilityList;
import org.openmrs.module.liberiaemr.web.remotehistory.InstanceRole;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

public class OverdueAntenatalControllerTest {

	private InstanceRole role = InstanceRole.FACILITY;

	private OverdueAntenatalStore store;

	private OverdueAntenatalController controller;

	@Before
	public void setUp() {
		store = mock(OverdueAntenatalStore.class);
		when(store.list(anyBoolean(), anyInt(), anyInt()))
		        .thenReturn(Collections.<String, Object> singletonMap("totalCount", 0L));
		controller = new OverdueAntenatalController() {

			@Override
			protected InstanceRole instanceRole() {
				return role;
			}
		};
		controller.setStore(store);
	}

	@Test
	public void defaultsToLongestOverdueFirst() {
		ResponseEntity<Map<String, Object>> response = controller.list(null, null, null);
		assertEquals(HttpStatus.OK, response.getStatusCode());
		assertEquals(true, response.getBody().get("available"));
		assertEquals(0L, response.getBody().get("totalCount"));
		verify(store).list(true, 0, OverdueAntenatalStore.DEFAULT_LIMIT);
	}

	@Test
	public void passesTheOrderAndKeepsThePageWithinBounds() {
		controller.list("asc", 40, 5000);
		verify(store).list(false, 40, OverdueAntenatalStore.MAX_LIMIT);
		controller.list("desc", -5, 0);
		verify(store).list(true, 0, 1);
	}

	@Test
	public void refusesAnUnknownOrder() {
		assertEquals(HttpStatus.BAD_REQUEST, controller.list("up", null, null).getStatusCode());
		verifyNoInteractions(store);
	}

	@Test
	public void answersForbiddenWhenTheStoreRefuses() {
		when(store.list(anyBoolean(), anyInt(), anyInt())).thenThrow(new APIAuthenticationException("no"));
		assertEquals(HttpStatus.FORBIDDEN, controller.list(null, null, null).getStatusCode());
	}

	@Test
	public void saysWhenTheFacilityIsNotConfigured() {
		when(store.list(anyBoolean(), anyInt(), anyInt())).thenThrow(new FacilityList.UnknownFacilityException());
		assertEquals(HttpStatus.SERVICE_UNAVAILABLE, controller.list(null, null, null).getStatusCode());
	}

	@Test
	public void centralKeepsNoList() {
		role = InstanceRole.CENTRAL;
		ResponseEntity<Map<String, Object>> response = controller.list(null, null, null);
		assertEquals(Collections.<String, Object> singletonMap("available", false), response.getBody());
		verifyNoInteractions(store);
	}
}
