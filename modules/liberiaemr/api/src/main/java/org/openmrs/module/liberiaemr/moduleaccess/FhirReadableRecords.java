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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.ProxyMethodInvocation;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.StaticMethodMatcherPointcutAdvisor;

/**
 * FHIR Encounter and Observation reads for a matrix role that has no Get Encounters of its own. The FHIR DAOs
 * query the database, so the services do not decide their records. Here each one is decided as a service read
 * decides it, before FHIR counts the records and cuts them into pages: a total and a page hold only what the
 * role may read.
 *
 * <p>A role that opens forms receives Get Encounters for the Encounter read. Get Observations is not given: a role
 * without it is refused, as before. Every other user is untouched.
 */
final class FhirReadableRecords implements MethodInterceptor {
	/** One patient has far fewer. A search over everybody is refused before it is loaded. */
	static final int MOST = 10000;
	private static final ThreadLocal<Boolean> inside = new ThreadLocal<>();
	/** FHIR counts a search and then asks for a page of it. The records are kept between the two, in one request. */
	private static final ThreadLocal<Found> last = new ThreadLocal<>();
	private static final Set<String> undecided = ConcurrentHashMap.newKeySet();
	/** {@code $lastn} picks the latest records itself, before they could be decided here. */
	private static final String[] LATEST = { "lastn.observation.search.handler", "lastn.encounters.search.handler" };
	private final ModuleAccessGuard guard = new ModuleAccessGuard();
	/** The privilege of the DAO, or null when the DAO's records are not read by these roles at all. */
	private final String privilege;

	FhirReadableRecords(String privilege) { this.privilege = privilege; }

	static boolean reads(String method) {
		return "get".equals(method) || "getSearchResults".equals(method) || "getSearchResultsCount".equals(method);
	}

	/** False unless every bean is advised. */
	static boolean advise(List<?> beans, String privilege) {
		if (beans == null || beans.isEmpty()) { return false; }
		FhirReadableRecords advice = new FhirReadableRecords(privilege);
		boolean all = true;
		for (Object bean : beans) {
			if (!(bean instanceof Advised)) {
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

	/** At the end of the response. */
	static void forget() { last.remove(); }

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		if (inside.get() != null || !ModulePrivileges.matrixRole()
		        || ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS)) {
			return invocation.proceed();
		}
		if (privilege == null) { throw new ContextAuthenticationException("Module access denied"); }
		boolean proxy = false;
		if (!ModulePrivileges.own(privilege)) {
			if (!PrivilegeConstants.GET_ENCOUNTERS.equals(privilege) || !ModulePrivileges.opensForms()) {
				return invocation.proceed();
			}
			proxy = true;
		}
		inside.set(Boolean.TRUE);
		if (proxy) { Context.addProxyPrivilege(privilege); }
		try {
			String name = invocation.getMethod().getName();
			if ("getSearchResultsCount".equals(name)) { return found(invocation).size(); }
			if ("getSearchResults".equals(name)) { return page(invocation); }
			Object result = invocation.proceed();
			if (result instanceof Collection) { return guard.readable((Collection<?>) result); }
			// FHIR answers "not found" for a record that is null.
			return result == null || guard.readable(Collections.singletonList(result)).isEmpty() ? null : result;
		}
		finally {
			if (proxy) { Context.removeProxyPrivilege(privilege); }
			inside.remove();
		}
	}

	private List<Object> page(MethodInvocation invocation) throws Throwable {
		Object search = invocation.getArguments()[0];
		int from = index(search, "getFromIndex");
		int to = index(search, "getToIndex");
		List<Object> found = found(invocation);
		int start = Math.min(Math.max(from, 0), found.size());
		int end = to < 0 ? found.size() : Math.max(start, Math.min(to, found.size()));
		return new ArrayList<>(found.subList(start, end));
	}

	/** Every record of the search that the caller may read, in the order of the search. */
	private List<Object> found(MethodInvocation invocation) throws Throwable {
		Object search = invocation.getArguments()[0];
		Found before = last.get();
		if (before != null && before.advice == this && before.search == search) { return before.records; }
		for (String latest : LATEST) {
			if (!((Collection<?>) search.getClass().getMethod("getParameters", String.class).invoke(search, latest)).isEmpty()) {
				throw refusal(search, "This search is not available to your role.");
			}
		}
		Integer count = (Integer) call(invocation, "getSearchResultsCount");
		if (count != null && count > MOST) { throw refusal(search, "The search finds too many records. Name a patient or a date."); }
		int from = index(search, "getFromIndex");
		int to = index(search, "getToIndex");
		setPage(search, 0, Integer.MAX_VALUE);
		try {
			Found found = new Found(this, search, count == null || count == 0 ? new ArrayList<>()
			        : guard.readable((Collection<?>) call(invocation, "getSearchResults")));
			if (ModuleAccessGuard.holding()) { last.set(found); }
			return found.records;
		}
		finally { setPage(search, from, to); }
	}

	/** The exception that FHIR answers with 400. This module does not compile against FHIR. */
	private static RuntimeException refusal(Object search, String message) {
		try {
			return (RuntimeException) Class.forName("ca.uhn.fhir.rest.server.exceptions.InvalidRequestException", true,
			    search.getClass().getClassLoader()).getConstructor(String.class).newInstance(message);
		}
		catch (ReflectiveOperationException | LinkageError e) { return new APIException(message); }
	}

	private static final class Found {
		private final FhirReadableRecords advice;
		private final Object search;
		private final List<Object> records;

		Found(FhirReadableRecords advice, Object search, List<Object> records) {
			this.advice = advice;
			this.search = search;
			this.records = records;
		}
	}

	/** Through the proxy, so that the DAO's own privilege check and transaction still apply. */
	private static Object call(MethodInvocation invocation, String name) throws Throwable {
		Method method = invocation.getMethod().getDeclaringClass().getMethod(name, invocation.getMethod().getParameterTypes());
		try { return method.invoke(((ProxyMethodInvocation) invocation).getProxy(), invocation.getArguments()); }
		catch (InvocationTargetException e) { throw e.getCause(); }
	}

	private static int index(Object search, String getter) throws ReflectiveOperationException {
		return (Integer) search.getClass().getMethod(getter).invoke(search);
	}

	private static void setPage(Object search, int from, int to) throws ReflectiveOperationException {
		search.getClass().getMethod("setFromIndex", int.class).invoke(search, from);
		search.getClass().getMethod("setToIndex", int.class).invoke(search, to);
	}
}
