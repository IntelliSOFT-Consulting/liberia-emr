/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletResponse;
import org.openmrs.Location;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIException;
import org.openmrs.api.context.Authenticated;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.api.context.Credentials;
import org.openmrs.api.context.UserContext;

/**
 * The signed-in user of one request, whatever its address, with the temporary privileges of that request alone.
 *
 * <p>OpenMRS keeps one {@link UserContext} for each browser session, and a browser sends many requests at once. A
 * temporary privilege added to it would hold for all of them, and end for all of them. Here it stays with the
 * request that added it. Everything else, signing in and out included, is passed to the context of the session,
 * which is the one that OpenMRS keeps. This object is never stored.
 *
 * <p>It also remembers whom the response is rendered for. Another request can sign that user out, or sign in
 * somebody else, before the response is decided: see {@link #readerLeft}.
 */
final class RequestUserContext extends UserContext {
	private static final long serialVersionUID = 1L;
	private static final Pattern SESSION = Pattern.compile("/ws/rest/v1/session/?$");
	private final transient UserContext session;
	private final transient List<String> temporary = new CopyOnWriteArrayList<>();
	/** The user of this request, from the start or from the moment it signed in. Null for a visitor. */
	private transient User reader;
	/** The last reader, also after the request signed out. */
	private transient User lastReader;
	private transient boolean endWhenWaiting;
	private transient boolean endWithoutSecondStep;

	RequestUserContext(UserContext session) {
		super(null);
		this.session = session;
		this.reader = session.getAuthenticatedUser();
	}

	/**
	 * Whether the user this response was rendered for is no longer the user of the session, so that the response
	 * can neither be decided nor sent. Signing in or out by the request itself, and a visitor, do not count.
	 */
	static boolean readerLeft() {
		UserContext current;
		try { current = Context.getUserContext(); }
		catch (APIException none) { return false; }
		if (!(current instanceof RequestUserContext)) { return false; }
		User reader = ((RequestUserContext) current).reader;
		User now = ((RequestUserContext) current).session.getAuthenticatedUser();
		return reader != null && (now == null || !reader.getUuid().equals(now.getUuid()));
	}

	/** The context of this request, or null without one. Ask for it at the start: signing out replaces it. */
	static RequestUserContext current() {
		UserContext current;
		try { current = Context.getUserContext(); }
		catch (APIException none) { return null; }
		return current instanceof RequestUserContext ? (RequestUserContext) current : null;
	}

	/** Whom the answer was rendered for, also after the request signed out, or null for a visitor. */
	User answeredUser() { return reader != null ? reader : lastReader; }

	/** 401 without a body. A response that already says it is compressed stays readable. */
	static void refuse(HttpServletResponse response, boolean compressed) throws IOException {
		response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
		ClinicalResponseFilter.write(response, compressed ? ClinicalResponseFilter.gzip(new byte[0]) : new byte[0]);
	}

	/**
	 * {@link NoStoreFilter} begins it, being the first. The others begin it when they run without that one.
	 *
	 * @return null when nothing was changed: no user context, or a request that is already inside one
	 */
	static RequestUserContext begin() {
		UserContext current;
		try { current = Context.getUserContext(); }
		catch (APIException none) { return null; }
		if (current == null || current instanceof RequestUserContext) { return null; }
		RequestUserContext own = new RequestUserContext(current);
		Context.setUserContext(own);
		return own;
	}

	static void end(RequestUserContext own) {
		if (own != null) { Context.setUserContext(own.session); }
	}

	/** See {@link PasswordChangeFilter}. A user who signs in with this request, and waits for a new password, ends it. */
	static void endWhenWaiting(String path) {
		// The session resource itself tells the user what to do.
		if (path != null && SESSION.matcher(path).find()) { return; }
		UserContext current;
		try { current = Context.getUserContext(); }
		catch (APIException none) { return; }
		if (current instanceof RequestUserContext) { ((RequestUserContext) current).endWhenWaiting = true; }
	}

	/** See {@link SecondStepFilter}. The same for a user who has to set up a second step of signing in. */
	static void endWithoutSecondStep() {
		UserContext current;
		try { current = Context.getUserContext(); }
		catch (APIException none) { return; }
		if (current instanceof RequestUserContext) { ((RequestUserContext) current).endWithoutSecondStep = true; }
	}

	/** Not an exception, because the filter that signs a user in goes on after any exception. */
	static final class Waiting extends Error {
		private static final long serialVersionUID = 1L;
		final Integer user;
		/** For the second step, and not for a new password. */
		final boolean secondStep;

		Waiting(Integer user, boolean secondStep) {
			super("Something has to be done before this user is served", null, false, false);
			this.user = user;
			this.secondStep = secondStep;
		}
	}

	/** Nobody can sign in at the moment: see {@link SecondStepFilter#ready}. Not an exception, for the same reason. */
	static final class NotPossible extends Error {
		private static final long serialVersionUID = 1L;

		NotPossible() { super("Signing in is not possible at the moment", null, false, false); }
	}

	/** OpenMRS tells its privilege listeners of each check. They are not told of one that a temporary privilege answers. */
	@Override
	public boolean hasPrivilege(String privilege) { return temporary.contains(privilege) || session.hasPrivilege(privilege); }

	@Override
	public void addProxyPrivilege(String privilege) {
		if (privilege == null) { throw new IllegalArgumentException("A temporary privilege has a name"); }
		temporary.add(privilege);
	}

	@Override
	public void removeProxyPrivilege(String privilege) { temporary.remove(privilege); }

	/** Overrides a method that OpenMRS has since 2.7.8 and 2.8.2. This module compiles against an older one. */
	public void addProxyPrivilege(String... privileges) {
		for (String privilege : privileges) { addProxyPrivilege(privilege); }
	}

	/** See {@link #addProxyPrivilege(String...)}. */
	public void removeProxyPrivilege(String... privileges) {
		if (privileges == null) { return; }
		for (String privilege : privileges) { removeProxyPrivilege(privilege); }
	}

	@Override
	public Authenticated authenticate(Credentials credentials) throws ContextAuthenticationException {
		// Here, so that it holds for every way of signing in, and costs nothing at an address where nobody does.
		if (!SecondStepFilter.ready()) { throw new NotPossible(); }
		Authenticated authenticated = session.authenticate(credentials);
		reader = session.getAuthenticatedUser();
		boolean mustChange;
		boolean mustSetUp;
		try {
			mustChange = endWhenWaiting && PasswordChangeFilter.waiting(reader);
			mustSetUp = !mustChange && endWithoutSecondStep && SecondStepFilter.required(reader);
		}
		catch (RuntimeException e) {
			// The filter that signs a user in would go on after it.
			logout();
			throw new NotPossible();
		}
		if (mustChange || mustSetUp) {
			Integer user = reader.getUserId();
			logout();
			throw new Waiting(user, !mustChange);
		}
		return authenticated;
	}

	@Override
	public void refreshAuthenticatedUser() { session.refreshAuthenticatedUser(); }

	@Override
	public User becomeUser(String systemId) throws ContextAuthenticationException {
		User user = session.becomeUser(systemId);
		reader = session.getAuthenticatedUser();
		return user;
	}

	@Override
	public User getAuthenticatedUser() {
		User user = session.getAuthenticatedUser();
		// A visitor for whom another request signed in: from here on the response is rendered for that user.
		if (reader == null) { reader = user; }
		return user;
	}

	@Override
	public boolean isAuthenticated() { return session.isAuthenticated(); }

	@Override
	public void logout() {
		temporary.clear();
		if (reader != null) { lastReader = reader; }
		reader = null;
		session.logout();
	}

	@Override
	public void setLocale(Locale locale) { session.setLocale(locale); }

	@Override
	public Locale getLocale() { return session.getLocale(); }

	@Override
	public Set<Role> getAllRoles() throws Exception { return session.getAllRoles(); }

	@Override
	public Set<Role> getAllRoles(User user) throws Exception { return session.getAllRoles(user); }

	@Override
	public Integer getLocationId() { return session.getLocationId(); }

	@Override
	public void setLocationId(Integer locationId) { session.setLocationId(locationId); }

	@Override
	public Location getLocation() { return session.getLocation(); }

	@Override
	public void setLocation(Location location) { session.setLocation(location); }
}
