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

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.openmrs.Concept;
import org.openmrs.Patient;
import org.openmrs.PersonAttribute;
import org.openmrs.PersonAttributeType;
import org.openmrs.api.PatientService;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * Two records of one client can hold different answers. When they are merged, core lets the answer of the
 * record that is merged away replace the other, so a Yes could replace a No (LE-16). Here the cautious answer
 * is kept: No for reminders, Yes for a shared phone. Without one, answers that differ, or that only some of
 * the records have, become Not asked.
 * <p>
 * It runs inside the transaction of the merge: if it fails, nothing is merged.
 */
public final class ReminderAnswerMerge implements MethodInterceptor {

	private static final Logger log = LoggerFactory.getLogger(ReminderAnswerMerge.class);

	/** The question, and the answer that wins. */
	private static final Map<String, String> CAUTIOUS = new HashMap<String, String>();
	static {
		CAUTIOUS.put(ReminderDecisions.AGREED, ReminderDecisions.NO);
		CAUTIOUS.put(ReminderAnswerHistory.SHARED, ReminderDecisions.YES);
	}

	private ReminderAnswerMerge() {
	}

	public static void install() {
		Object service = Context.getService(PatientService.class);
		if (!(service instanceof Advised)) {
			log.error("The answers about SMS reminders could not be protected when records are merged");
			return;
		}
		// Added last, so it is inside the transaction and after the check of the caller's privileges.
		((Advised) service).addAdvisor(new StaticMethodMatcherPointcutAdvisor(new ReminderAnswerMerge()) {

			@Override
			public boolean matches(Method method, Class<?> targetClass) {
				return "mergePatients".equals(method.getName());
			}
		});
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Patient kept = (Patient) invocation.getArguments()[0];
		Object other = invocation.getArguments()[1];
		List<Patient> records = new ArrayList<Patient>();
		records.add(kept);
		if (other instanceof Patient) {
			records.add((Patient) other);
		} else if (other != null) {
			for (Object patient : (Iterable<?>) other) {
				records.add((Patient) patient);
			}
		}
		// Read before core changes them.
		Map<String, List<Set<String>>> before = new HashMap<String, List<Set<String>>>();
		for (String question : CAUTIOUS.keySet()) {
			List<Set<String>> answers = new ArrayList<Set<String>>();
			for (Patient record : records) {
				answers.add(ReminderDecisions.values(record, question));
			}
			before.put(question, answers);
		}
		Object result = invocation.proceed();
		for (Map.Entry<String, List<Set<String>>> question : before.entrySet()) {
			settle(kept, question.getKey(), question.getValue());
		}
		return result;
	}

	private static void settle(Patient kept, String question, List<Set<String>> records) {
		Set<String> all = new HashSet<String>();
		for (Set<String> answers : records) {
			all.addAll(answers);
		}
		// Every record has the same single answer, or none has any.
		if (all.isEmpty() || (all.size() == 1 && !records.contains(Collections.<String> emptySet()))) {
			return;
		}
		String cautious = id(CAUTIOUS.get(question));
		String answer = cautious != null && all.contains(cautious) ? cautious : id(ReminderDecisions.NOT_ASKED);
		PersonAttributeType type = null;
		boolean present = false;
		for (PersonAttribute attribute : kept.getActiveAttributes()) {
			if (!ContentUuids.get(question).equals(attribute.getAttributeType().getUuid())) {
				continue;
			}
			type = attribute.getAttributeType();
			if (!present && attribute.getValue() != null && attribute.getValue().trim().equals(answer)) {
				present = true;
			} else {
				attribute.voidAttribute("The merged records had different answers");
			}
		}
		// Without the concept there is no answer left, which counts as Not asked too.
		if (!present && type != null && answer != null) {
			PersonAttribute settled = new PersonAttribute(type, answer);
			settled.setCreator(Context.getAuthenticatedUser());
			settled.setDateCreated(new Date());
			kept.addAttribute(settled);
		}
	}

	/** Whoever may merge records need not be able to read concepts. */
	private static String id(String variable) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_CONCEPTS);
		try {
			Concept concept = Context.getConceptService().getConceptByUuid(ContentUuids.get(variable));
			return concept == null ? null : String.valueOf(concept.getConceptId());
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_CONCEPTS);
		}
	}
}
