/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import java.util.Date;
import org.junit.Test;
import org.openmrs.Encounter;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.ProxyFactory;

/** Deleting a visit by its uuid, as the FHIR DAO is asked to (LE-351). The service is in PrivateConsultationRolesTest. */
public class VisitVoidsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Module-access-password1";

	public interface Dao { Object delete(String uuid); }

	@Test public void aVisitNamedByItsUuidIsRefusedWhileItHoldsAnEncounter() throws Exception {
		Visit visit = new Visit(Context.getPatientService().getPatient(7), Context.getVisitService().getVisitType(1), new Date(0));
		visit = Context.getVisitService().saveVisit(visit);
		Encounter encounter = Context.getEncounterService().getEncounter(3);
		encounter.setVisit(visit);
		Context.getEncounterService().saveEncounter(encounter);
		Context.flushSession();
		ProxyFactory factory = new ProxyFactory((Dao) uuid -> "deleted " + uuid);
		factory.addInterface(Dao.class);
		factory.addAdvice(new ModuleAccessInstaller.FhirAnswer(new VisitVoids()));
		Dao dao = (Dao) factory.getProxy();
		String uuid = visit.getUuid();
		assertEquals("a super user", "deleted " + uuid, dao.delete(uuid));

		as(PrivilegeConstants.DELETE_VISITS);
		try {
			dao.delete(uuid);
			fail("should have been refused");
		}
		catch (RuntimeException refused) { assertTrue(refused.toString(), refused.getMessage().contains(VisitVoids.REFUSED)); }
		assertEquals("deleted not-here", dao.delete("not-here"));

		Context.authenticate("admin", "test");
		Context.getEncounterService().voidEncounter(Context.getEncounterService().getEncounter(3), "QA");
		Context.flushSession();
		as(PrivilegeConstants.DELETE_VISITS);
		assertEquals("its encounter was voided", "deleted " + uuid, dao.delete(uuid));
	}

	private static void as(String privilege) {
		Role role = new Role("QA " + System.nanoTime(), "QA");
		Privilege held = Context.getUserService().getPrivilege(privilege);
		role.addPrivilege(held != null ? held : Context.getUserService().savePrivilege(new Privilege(privilege, privilege)));
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Visit", null, "Voids"));
		user.getPerson().setGender("F");
		user.setUsername("visit-voids-" + System.nanoTime());
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		Context.authenticate(user.getUsername(), PASSWORD);
	}
}
