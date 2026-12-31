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
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.aop.ProxyMethodInvocation;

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
	private final ModuleAccessGuard guard = new ModuleAccessGuard();
	/** The privilege of the DAO, or null when the DAO's records are not read by these roles at all. */
	private final String privilege;

	FhirReadableRecords(String privilege) { this.privilege = privilege; }

	static boolean reads(String method) {
		return "get".equals(method) || "getSearchResults".equals(method) || "getSearchResultsCount".equals(method);
	}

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
		Integer count = (Integer) call(invocation, "getSearchResultsCount");
		if (count == null || count == 0) { return new ArrayList<>(); }
		if (count > MOST) { throw new APIException("The search finds too many records. Name a patient or a date."); }
		int from = index(search, "getFromIndex");
		int to = index(search, "getToIndex");
		setPage(search, 0, Integer.MAX_VALUE);
		try { return guard.readable((Collection<?>) call(invocation, "getSearchResults")); }
		finally { setPage(search, from, to); }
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
