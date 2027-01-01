/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.reminders;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

import org.hibernate.FlushMode;
import org.hibernate.Session;
import org.hibernate.SessionFactory;
import org.openmrs.Person;
import org.openmrs.PersonAttribute;
import org.openmrs.User;
import org.openmrs.annotation.Handler;
import org.openmrs.api.context.Context;
import org.openmrs.api.handler.SaveHandler;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.springframework.stereotype.Component;

/**
 * Keeps the earlier answer when the answer about SMS reminders, or about a shared phone, is changed (LE-16).
 * REST writes a new value over the old one, so the row would say who changed it and when, but no longer from
 * what. Before the person is saved, the old row gets its value back and is voided, and the new answer becomes
 * a row of its own: what core does when an attribute is added. Each row then says who gave it and when.
 */
@Component("liberiaemr.ReminderAnswerHistory")
@Handler(supports = Person.class)
public class ReminderAnswerHistory implements SaveHandler<Person> {

	/** The answer to "Is this phone shared?". */
	static final String SHARED = "var.personattributetypes.phone-shared.uuid";

	private static final List<String> TYPES = Arrays.asList(ReminderDecisions.AGREED, SHARED);

	@Override
	public void handle(Person person, User user, Date date, String other) {
		if (person.getPersonId() == null) {
			return;
		}
		for (PersonAttribute attribute : new ArrayList<PersonAttribute>(person.getActiveAttributes())) {
			if (attribute.getPersonAttributeId() == null || !isAnswer(attribute)) {
				continue;
			}
			String stored = stored(attribute.getPersonAttributeId());
			String given = attribute.getValue();
			if (stored == null || stored.equals(given)) {
				continue;
			}
			attribute.setValue(stored);
			if (given == null || given.trim().isEmpty()) {
				attribute.voidAttribute("Answer removed");
			} else {
				// Voids the stored one, with the user and the time.
				person.addAttribute(new PersonAttribute(attribute.getAttributeType(), given));
			}
		}
	}

	private static boolean isAnswer(PersonAttribute attribute) {
		for (String type : TYPES) {
			if (ContentUuids.get(type).equals(attribute.getAttributeType().getUuid())) {
				return true;
			}
		}
		return false;
	}

	/** The value in the database, read without writing the caller's edit there first. */
	private static String stored(Integer id) {
		Session session = Context.getRegisteredComponents(SessionFactory.class).get(0).getCurrentSession();
		FlushMode before = session.getHibernateFlushMode();
		session.setHibernateFlushMode(FlushMode.MANUAL);
		try {
			Object value = session.createNativeQuery("select value from person_attribute where person_attribute_id = :id")
			        .setParameter("id", id).uniqueResult();
			return value == null ? null : value.toString();
		}
		finally {
			session.setHibernateFlushMode(before);
		}
	}
}
