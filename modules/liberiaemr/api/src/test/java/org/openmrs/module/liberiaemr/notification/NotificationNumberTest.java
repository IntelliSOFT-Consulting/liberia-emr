/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.notification;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.Test;
import org.openmrs.module.liberiaemr.identity.CpiCode;

public class NotificationNumberTest {
	
	private static final String RECORD = "8b1f4c0e-3d1a-4a55-9c67-0f2f6f1e7a10";
	
	/** The printed numbers depend on this. A change gives every record a second number. */
	@Test
	public void theNumberOfARecordNeverChanges() {
		assertEquals("BN-DVVA8-PPDJ0-R5FF5-C", NotificationNumber.of(NotificationKind.BIRTH, RECORD));
		assertEquals(NotificationNumber.of(NotificationKind.BIRTH, RECORD), NotificationNumber.of(NotificationKind.BIRTH, RECORD));
	}
	
	@Test
	public void itCanBeReadAloudAndChecked() {
		String number = NotificationNumber.of(NotificationKind.DEATH, RECORD);
		assertTrue(number, number.matches("DN-[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z]{5}-[0-9A-HJKMNP-TV-Z*~$=U]"));
		int value = 0;
		for (char c : number.substring(3, 20).replace("-", "").toCharArray()) {
			value = (value * 32 + CpiCode.ALPHABET.indexOf(c)) % 37;
		}
		assertEquals(CpiCode.CHECK_ALPHABET.charAt(value), number.charAt(number.length() - 1));
	}
	
	@Test
	public void twoRecordsAndTwoKindsHaveDifferentNumbers() {
		assertNotEquals(NotificationNumber.of(NotificationKind.BIRTH, RECORD).substring(2),
		    NotificationNumber.of(NotificationKind.DEATH, RECORD).substring(2));
		Set<String> numbers = new HashSet<String>();
		for (int i = 0; i < 100000; i++) {
			numbers.add(NotificationNumber.of(NotificationKind.BIRTH, new UUID(i, i * 31L).toString()));
		}
		assertEquals(100000, numbers.size());
	}
}
