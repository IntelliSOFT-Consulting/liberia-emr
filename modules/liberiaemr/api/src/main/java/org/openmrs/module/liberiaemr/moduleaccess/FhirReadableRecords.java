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

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import javax.persistence.criteria.CriteriaBuilder;
import javax.persistence.criteria.CriteriaQuery;
import javax.persistence.criteria.Predicate;
import javax.persistence.criteria.Root;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.hibernate.SessionFactory;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;
import org.springframework.util.ClassUtils;

/**
 * FHIR searches. The FHIR DAOs query the database, so the services do not decide their records. While one of
 * these DAOs reads, each query it makes is given the condition of {@link ReadableRecords}: a total, a page, and a
 * link to the next page hold only what the caller may read, for every role, and no record is loaded to be left out.
 *
 * <p>A role that opens forms receives Get Encounters for the Encounter read. Get Observations is not given: a role
 * without it is refused, as before. A caller who may read every record is untouched.
 */
final class FhirReadableRecords implements MethodInterceptor {
	private static final Log log = LogFactory.getLog(FhirReadableRecords.class);
	private static final ThreadLocal<Reading> reading = new ThreadLocal<>();
	/** The rules of the caller, kept until the response is written. */
	private static final ThreadLocal<Rules> rules = new ThreadLocal<>();
	private static final Set<String> undecided = ConcurrentHashMap.newKeySet();
	private final String resource;

	FhirReadableRecords(String resource) { this.resource = resource; }

	static boolean reads(String method) { return "get".equals(method) || method.startsWith("getSearchResult"); }

	/** False unless every bean is advised. */
	static boolean advise(List<?> beans, String resource) {
		if (beans == null || beans.isEmpty()) { return false; }
		FhirReadableRecords advice = new FhirReadableRecords(resource);
		boolean all = true;
		for (Object bean : beans) {
			if (!(bean instanceof Advised) || !conditionQueries(bean)) {
				all = false;
				continue;
			}
			((Advised) bean).addAdvisor(0, new StaticMethodMatcherPointcutAdvisor(advice) {
				@Override
				public boolean matches(Method method, Class<?> targetClass) { return reads(method.getName()); }
			});
		}
		return all;
	}

	static void decided(String resource, boolean advised) {
		if (advised) { undecided.remove(resource); }
		else { undecided.add(resource); }
	}

	static boolean undecided(String resource) { return undecided.contains(resource); }

	static boolean anyUndecided() { return !undecided.isEmpty(); }

	/** At the end of the response. */
	static void forget() { rules.remove(); }

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		// Not refused: a search for other records that would include reports is answered without them.
		if ("DiagnosticReport".equals(resource) && ModuleAccessGuard.closesReports()) { return nothing(invocation.getMethod()); }
		boolean openForms = "Encounter".equals(resource) && !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS)
		        && ModulePrivileges.opensForms();
		if (openForms) { Context.addProxyPrivilege(PrivilegeConstants.GET_ENCOUNTERS); }
		Reading before = reading.get();
		try {
			ReadableRecords readable = "get".equals(invocation.getMethod().getName()) && !decidesOne() ? null : ofCaller();
			if (readable == null) {
				reading.remove();
				return invocation.proceed();
			}
			Reading now = new Reading(readable);
			reading.set(now);
			Object result = invocation.proceed();
			if (!now.applied && !none(result)) { return unconditioned(result); }
			return result;
		}
		finally {
			if (before == null) { reading.remove(); }
			else { reading.set(before); }
			if (openForms) { Context.removeProxyPrivilege(PrivilegeConstants.GET_ENCOUNTERS); }
		}
	}

	/**
	 * One record that is asked for by its uuid. FHIR reads it this way before it changes it and when another record
	 * refers to it, so for a role with Get Encounters the response filter decides it. FHIR answers "not found" for the others.
	 */
	private boolean decidesOne() {
		return "DiagnosticReport".equals(resource) || (("Encounter".equals(resource) || "Observation".equals(resource))
		        && ModulePrivileges.matrixRole() && !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS));
	}

	private static ReadableRecords ofCaller() {
		if (!ModuleAccessGuard.holding()) { return ReadableRecords.ofCaller(); }
		User caller = Context.isAuthenticated() ? Context.getAuthenticatedUser() : null;
		Rules kept = rules.get();
		if (kept == null || kept.caller != caller) {
			kept = new Rules(caller, ReadableRecords.ofCaller());
			rules.set(kept);
		}
		return kept.readable;
	}

	private static Object nothing(Method method) {
		if (method.getReturnType() == int.class) { return 0; }
		return List.class.isAssignableFrom(method.getReturnType()) ? new ArrayList<>() : null;
	}

	private static boolean none(Object result) {
		return result == null || Integer.valueOf(0).equals(result) || (result instanceof Collection && ((Collection<?>) result).isEmpty());
	}

	/** The DAO did not ask as it did in the version this was written for. The response filter still decides each record. */
	private Object unconditioned(Object result) {
		log.error("FHIR " + resource + " was read without the conditions of the caller. Its totals may be too high");
		if (ModulePrivileges.matrixRole() && !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS)) {
			throw new ContextAuthenticationException("Module access denied");
		}
		return result;
	}

	private static final class Rules {
		private final User caller;
		private final ReadableRecords readable;

		Rules(User caller, ReadableRecords readable) {
			this.caller = caller;
			this.readable = readable;
		}
	}

	/** One call of a DAO. */
	private static final class Reading {
		private final ReadableRecords readable;
		/** A DAO can run one query several times. */
		private final Set<Object> conditioned = Collections.newSetFromMap(new IdentityHashMap<Object, Boolean>());
		private boolean applied;

		Reading(ReadableRecords readable) { this.readable = readable; }

		void condition(CriteriaQuery<?> query, CriteriaBuilder build) {
			for (Root<?> root : query.getRoots()) {
				if (!ReadableRecords.decides(root.getJavaType())) { continue; }
				applied = true;
				if (!conditioned.add(query)) { continue; }
				Predicate asked = query.getRestriction();
				Predicate condition = readable.condition(build, query, root);
				if (condition != null) { query.where(asked == null ? condition : build.and(asked, condition)); }
			}
		}
	}

	// --- the queries of a DAO ---------------------------------------------------------------------

	/** The DAO keeps the session factory it was given, except that it sees the queries made while it reads. */
	private static boolean conditionQueries(Object bean) {
		try {
			Object dao = bean;
			while (dao instanceof Advised) { dao = ((Advised) dao).getTargetSource().getTarget(); }
			Field field = null;
			for (Class<?> type = dao.getClass(); type != null && field == null; type = type.getSuperclass()) {
				for (Field each : type.getDeclaredFields()) { if (each.getType() == SessionFactory.class) { field = each; } }
			}
			if (field == null) { return false; }
			field.setAccessible(true);
			SessionFactory factory = (SessionFactory) field.get(dao);
			if (factory == null) { return false; }
			field.set(dao, Proxy.newProxyInstance(FhirReadableRecords.class.getClassLoader(), ClassUtils.getAllInterfaces(factory),
			    (proxy, method, args) -> {
				    Object result = call(factory, method, args);
				    Reading now = reading.get();
				    return now == null || !"getCurrentSession".equals(method.getName()) ? result : conditioning(result, now);
			    }));
			return true;
		}
		catch (Exception e) {
			log.error("Module access could not reach the queries of " + bean.getClass().getName(), e);
			return false;
		}
	}

	private static Object conditioning(Object session, Reading now) {
		return Proxy.newProxyInstance(FhirReadableRecords.class.getClassLoader(), ClassUtils.getAllInterfaces(session), (proxy, method, args) -> {
			if ("createQuery".equals(method.getName()) && args != null && args[0] instanceof CriteriaQuery) {
				now.condition((CriteriaQuery<?>) args[0], ((javax.persistence.EntityManager) session).getCriteriaBuilder());
			}
			return call(session, method, args);
		});
	}

	private static Object call(Object target, Method method, Object[] args) throws Throwable {
		try { return method.invoke(target, args); }
		catch (InvocationTargetException e) { throw e.getCause(); }
	}
}
