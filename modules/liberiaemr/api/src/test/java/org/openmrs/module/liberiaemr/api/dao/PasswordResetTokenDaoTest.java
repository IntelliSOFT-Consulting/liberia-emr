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
import static org.junit.Assert.fail;

import org.junit.Test;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.module.liberiaemr.api.impl.LiberiaEMRServiceImpl;
import org.openmrs.test.BaseModuleContextSensitiveTest;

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
	
	/** The way back in docs/runbooks/deploy.md: a reset link made in the database, for a marked account without mail. */
	@Test
	public void aLinkMadeInTheDatabase_shouldLetTheUserChooseANewPassword() {
		PasswordResetTokenDao dao = new PasswordResetTokenDao();
		dao.sessionFactory = Context.getRegisteredComponents(DbSessionFactory.class).get(0);
		LiberiaEMRServiceImpl service = new LiberiaEMRServiceImpl();
		service.setTokenDao(dao);
		service.setUserService(Context.getUserService());
		User admin = Context.getUserService().getUser(1);
		String signInName = admin.getSystemId();
		admin.setUserProperty("forcePassword", "true");
		Context.flushSession();
		dao.sessionFactory.getCurrentSession()
		        .createSQLQuery("INSERT INTO liberiaemr_password_reset_token (user_id, token, date_created, date_expires, voided) "
		                + "SELECT user_id, 'made-up-token', NOW(), NOW() + INTERVAL '15' MINUTE, 0 FROM users WHERE system_id = :name")
		        .setParameter("name", signInName).executeUpdate();
		Context.logout();
		
		service.confirmPasswordReset("made-up-token", "Made-up-password1");
		Context.flushSession();
		
		Context.authenticate(signInName, "Made-up-password1");
		assertFalse(Context.getAuthenticatedUser().getUserProperties().containsKey("forcePassword"));
		try {
			service.confirmPasswordReset("made-up-token", "Made-up-password2");
			fail("the link works once");
		}
		catch (APIException expected) {}
	}
}
