/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.api.dao;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.springframework.test.context.ContextConfiguration;

@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class PasswordResetTokenDaoTest extends BaseModuleContextSensitiveTest {
	
	/** The accounts and passwords are those of the OpenMRS test data. */
	@Test
	public void isCurrentPassword_shouldCompareWithThePasswordThatIsStored() {
		PasswordResetTokenDao dao = new PasswordResetTokenDao();
		dao.sessionFactory = Context.getRegisteredComponents(DbSessionFactory.class).get(0);
		assertTrue(dao.isCurrentPassword(1, "test"));
		assertFalse(dao.isCurrentPassword(1, "Test"));
		assertFalse(dao.isCurrentPassword(1, ""));
		assertFalse("no such user", dao.isCurrentPassword(987654, "test"));
	}
}
