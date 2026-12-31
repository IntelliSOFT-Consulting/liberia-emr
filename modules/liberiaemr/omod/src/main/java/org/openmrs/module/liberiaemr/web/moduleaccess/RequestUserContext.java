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

import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Pattern;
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
 * The signed-in user of one REST or FHIR request, with the temporary privileges of that request alone.
 *
 * <p>OpenMRS keeps one {@link UserContext} for each browser session, and a chart sends many requests at once. A
 * temporary privilege added to it would hold for all of them, and end for all of them. Here it stays with the
 * request that added it. Everything else, signing in and out included, is passed to the context of the session,
 * which is the one that OpenMRS keeps. This object is never stored.
 */
final class RequestUserContext extends UserContext {
	private static final long serialVersionUID = 1L;
	/** Signing in and out stays exactly as OpenMRS does it. */
	private static final Pattern SESSION = Pattern.compile("/ws/rest/v1/session(/|$)");
	private final transient UserContext session;
	private final transient List<String> temporary = new CopyOnWriteArrayList<>();

	RequestUserContext(UserContext session) {
		super(null);
		this.session = session;
	}

	/** Null when nothing was changed: another path, no user context, or a request that is already inside one. */
	static RequestUserContext begin(String path) {
		if (!NoStoreFilter.covered(path) || SESSION.matcher(path).find()) { return null; }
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
		return session.authenticate(credentials);
	}

	@Override
	public void refreshAuthenticatedUser() { session.refreshAuthenticatedUser(); }

	@Override
	public User becomeUser(String systemId) throws ContextAuthenticationException { return session.becomeUser(systemId); }

	@Override
	public User getAuthenticatedUser() { return session.getAuthenticatedUser(); }

	@Override
	public boolean isAuthenticated() { return session.isAuthenticated(); }

	@Override
	public void logout() {
		temporary.clear();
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
