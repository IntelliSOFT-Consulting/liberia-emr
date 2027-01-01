/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.resource;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.TreeSet;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.webservices.rest.SimpleObject;
import org.openmrs.module.webservices.rest.web.api.RestService;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainSubResourceController;
import org.openmrs.notification.Alert;
import org.openmrs.notification.AlertRecipient;
import org.openmrs.notification.AlertService;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/** Alerts through the service and through the controllers of webservices.rest, for a reader and for a manager. */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class OwnAlertsTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Own-alerts-password1";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private User reader;
	private User other;
	private Alert mine;
	private Alert shared;
	private Alert expired;
	private Alert theirs;

	@Before public void alerts() throws Exception {
		ModuleAccessInstaller.install();
		reader = user("reader");
		other = user("other");
		mine = alert("for the reader", null, reader);
		shared = alert("for both", null, reader, other);
		expired = alert("expired, for the reader", new Date(System.currentTimeMillis() - 86400000L), reader);
		theirs = alert("for the other", null, other);
		Context.flushSession();
		Context.clearSession();
	}

	@Test public void theServiceGivesAUserTheirOwnAlerts() throws Exception {
		signIn(reader);
		AlertService service = Context.getAlertService();
		assertEquals(names(mine, shared), names(service.getAllAlerts()));
		assertEquals(names(mine, shared), names(service.getAllAlerts(false)));
		assertEquals(names(mine, shared, expired), names(service.getAllAlerts(true)));
		assertEquals(names(mine, shared), unread());
		assertEquals(names(mine, shared), names(service.getAllActiveAlerts(reader)));
		assertEquals("only what is also the reader's", names(shared), names(service.getAlerts(other, true, true)));
		assertNull(service.getAlert(theirs.getAlertId()));
		assertNull(service.getAlert(-1));
		assertNotNull(service.getAlert(mine.getAlertId()));
		// Not trimmed: code that saves this alert must not lose the other recipient.
		assertEquals(2, service.getAlert(shared.getAlertId()).getRecipients().size());
	}

	@Test public void aManagerAndCodeThatActsAsOneReadAllAlerts() throws Exception {
		signIn(user("manager", PrivilegeConstants.MANAGE_ALERTS));
		assertTrue(names(Context.getAlertService().getAllAlerts(true)).containsAll(names(mine, shared, expired, theirs)));
		assertEquals(theirs, Context.getAlertService().getAlert(theirs.getAlertId()));
		signIn(reader);
		Context.addProxyPrivilege(PrivilegeConstants.MANAGE_ALERTS);
		try { assertTrue(names(Context.getAlertService().getAllAlerts()).containsAll(names(mine, shared, theirs))); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.MANAGE_ALERTS); }
	}

	@Test public void theseResourcesReplaceThoseOfTheRestModule() throws Exception {
		RestService rest = Context.getService(RestService.class);
		assertEquals(OwnAlertResource.class, rest.getResourceByName("v1/alert").getClass());
		assertEquals(OwnAlertResource.class, rest.getResourceBySupportedClass(Alert.class).getClass());
		assertEquals(OwnAlertRecipientResource.class, rest.getResourceByName("v1/alert/recipient").getClass());
		assertEquals(OwnAlertRecipientResource.class, rest.getResourceBySupportedClass(AlertRecipient.class).getClass());
	}

	@Test public void aVisitorIsStillRefused() {
		Context.logout();
		try {
			Context.getAlertService().getAllAlerts();
			fail("refused by OpenMRS");
		}
		catch (APIAuthenticationException expected) { }
	}

	/** As the older screens do it: the alert is read as the user, and saved with Manage Alerts for that call. */
	@Test public void aUserMarksOnlyTheirOwnAlertAsRead() throws Exception {
		signIn(reader);
		Alert alert = Context.getAlertService().getAlert(shared.getAlertId());
		Context.addProxyPrivilege(PrivilegeConstants.MANAGE_ALERTS);
		try { Context.getAlertService().saveAlert(alert.markAlertRead()); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.MANAGE_ALERTS); }
		Context.flushSession();
		Context.clearSession();
		assertTrue(Context.getAlertService().getAlert(shared.getAlertId()).getRecipient(reader).isAlertRead());
		assertNull("another user's alert cannot be loaded to be marked", Context.getAlertService().getAlert(theirs.getAlertId()));
		signIn(other);
		assertFalse(Context.getAlertService().getAlert(shared.getAlertId()).getRecipient(other).isAlertRead());
	}

	@Test public void restListsCountsAndPagesTheUsersOwnAlerts() throws Exception {
		signIn(reader);
		assertEquals(names(mine, shared), uuids(list()));
		assertEquals(names(mine, shared), uuids(list("includeExpired", "false")));
		assertEquals(names(mine, shared, expired), uuids(list("includeExpired", "true")));
		assertEquals("no other parameter widens it", names(mine, shared), uuids(list("user", other.getUuid(), "includeRead", "true", "includeAll", "true")));
		TreeSet<String> paged = new TreeSet<>();
		for (int start = 0; start < 3; start++) {
			JsonNode page = list("includeExpired", "true", "totalCount", "true", "limit", "1", "startIndex", "" + start);
			assertEquals(3, page.get("totalCount").asInt());
			assertEquals(1, page.get("results").size());
			assertEquals("a next link until the last page", start < 2, page.toString().contains("\"next\""));
			paged.addAll(uuids(page));
		}
		assertEquals(names(mine, shared, expired), paged);
	}

	/** In one order, so that no alert is on two pages. H2 gives the alerts that were never changed by their id. */
	@Test public void theLastChangedAlertIsFirstAndThenTheNewest() throws Exception {
		signIn(reader);
		assertEquals(Arrays.asList(expired, shared, mine), Context.getAlertService().getAllAlerts(true));
		signIn(user("manager", PrivilegeConstants.MANAGE_ALERTS));
		Alert changed = Context.getAlertService().getAlert(mine.getAlertId());
		changed.setText("changed");
		Context.getAlertService().saveAlert(changed);
		Context.flushSession();
		Context.clearSession();
		signIn(reader);
		assertEquals(Arrays.asList(mine, expired, shared), Context.getAlertService().getAllAlerts(true));
	}

	@Test public void restAnswersAnotherUsersAlertAsAMissingOne() throws Exception {
		signIn(reader);
		assertEquals(200, one(mine.getUuid(), "full").getStatus());
		assertEquals(200, one(expired.getUuid(), "default").getStatus());
		String missing = "00000000-0000-4000-8000-000000000000";
		for (String representation : new String[] { "ref", "default", "full", "custom:(uuid,text,recipients:(uuid,display))" }) {
			MockHttpServletResponse refused = one(theirs.getUuid(), representation);
			assertEquals(404, refused.getStatus());
			assertEquals(one(missing, representation).getContentAsString(),
			    refused.getContentAsString().replace(theirs.getUuid(), missing));
		}
		assertEquals(404, recipients(theirs.getUuid(), null).getStatus());
		assertEquals(404, recipients(missing, null).getStatus());
	}

	@Test public void aUserSeesThemselfAsTheRecipient() throws Exception {
		signIn(reader);
		for (String representation : new String[] { "default", "full", "ref", "custom:(uuid,recipients:(uuid,display,recipient:(uuid,username)))" }) {
			// A list is made of references by default, and "v" does not name the default.
			JsonNode list = "ref".equals(representation) ? list() : list("v", representation);
			for (String body : new String[] { one(shared.getUuid(), representation).getContentAsString(), list.toString() }) {
				// REST renders any other representation of an alert as a reference, without recipients.
				boolean named = "default".equals(representation) || "full".equals(representation);
				assertEquals(representation + body, named, body.contains(recipient(shared, reader)));
				assertFalse(body, body.contains(recipient(shared, other)));
				assertFalse(body, body.contains(other.getUsername()));
			}
		}
		String listed = recipients(shared.getUuid(), null).getContentAsString();
		assertEquals(listed, 1, MAPPER.readTree(listed).get("results").size());
		assertTrue(listed, listed.contains(recipient(shared, reader)));
		assertEquals(200, recipients(shared.getUuid(), recipient(shared, reader)).getStatus());
		assertEquals(404, recipients(shared.getUuid(), recipient(shared, other)).getStatus());
	}

	@Test public void aManagerReadsAllAlertsAndRecipientsOverRest() throws Exception {
		signIn(user("manager", PrivilegeConstants.MANAGE_ALERTS));
		assertTrue(uuids(list("includeExpired", "true", "limit", "100")).containsAll(names(mine, shared, expired, theirs)));
		assertEquals(200, one(theirs.getUuid(), "full").getStatus());
		String body = one(shared.getUuid(), "default").getContentAsString();
		assertTrue(body, body.contains(recipient(shared, reader)) && body.contains(recipient(shared, other)));
		assertEquals(2, MAPPER.readTree(recipients(shared.getUuid(), null).getContentAsString()).get("results").size());
	}

	@Test public void onlyAManagerCreatesChangesAndDeletes() throws Exception {
		String path = "alert/" + mine.getUuid();
		SimpleObject text = new SimpleObject().add("text", "changed");
		signIn(reader);
		assertEquals(403, send(path, (req, res) -> controller().update("alert", mine.getUuid(), text, req, res)).getStatus());
		assertEquals(403, send(path, (req, res) -> { controller().purge("alert", mine.getUuid(), req, res); return null; }).getStatus());
		assertEquals(404, send(path, (req, res) -> controller().update("alert", theirs.getUuid(), text, req, res)).getStatus());
		Context.clearSession();
		Context.authenticate("admin", "test");
		SimpleObject created = new SimpleObject().add("text", "new")
		        .add("recipients", Arrays.asList(new SimpleObject().add("recipient", reader.getUuid()), new SimpleObject().add("recipient", other.getUuid())));
		JsonNode alert = MAPPER.readTree(send("alert", (req, res) -> controller().create("alert", created, req, res)).getContentAsString());
		assertEquals(alert.toString(), 2, alert.get("recipients").size());
		String uuid = alert.get("uuid").asText();
		send(path, (req, res) -> controller().update("alert", uuid, text, req, res));
		Context.flushSession();
		Context.clearSession();
		String changed = one(uuid, "default").getContentAsString();
		assertEquals("changed", MAPPER.readTree(changed).get("text").asText());
		assertEquals("both recipients are kept", 2, MAPPER.readTree(changed).get("recipients").size());
		send(path, (req, res) -> { controller().purge("alert", uuid, req, res); return null; });
		Context.flushSession();
		assertEquals(404, one(uuid, "default").getStatus());
	}

	private static User user(String name, String... privileges) throws Exception {
		Context.authenticate("admin", "test");
		Role role = new Role("Alerts " + name, name);
		for (String privilege : privileges) {
			Privilege stored = Context.getUserService().getPrivilege(privilege);
			role.addPrivilege(stored != null ? stored : Context.getUserService().savePrivilege(new Privilege(privilege, privilege)));
		}
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Alerts", null, name));
		user.getPerson().setGender("F");
		user.setUsername("alerts-" + name + "-" + System.nanoTime());
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		return user;
	}

	private static Alert alert(String text, Date expires, User... users) {
		Alert alert = new Alert(text, Arrays.asList(users));
		alert.setDateToExpire(expires);
		return Context.getAlertService().saveAlert(alert);
	}

	private static void signIn(User user) throws Exception { Context.authenticate(user.getUsername(), PASSWORD); }

	private static String recipient(Alert alert, User user) { return alert.getRecipient(user).getUuid(); }

	private static TreeSet<String> names(Alert... alerts) { return names(Arrays.asList(alerts)); }

	private static TreeSet<String> names(List<Alert> alerts) {
		List<String> uuids = new ArrayList<>();
		for (Alert alert : alerts) { uuids.add(alert.getUuid()); }
		assertEquals("each once", uuids.size(), new TreeSet<>(uuids).size());
		return new TreeSet<>(uuids);
	}

	/** As a set: core 2.8 lists an unread alert once for each of its recipients. */
	private static TreeSet<String> unread() {
		TreeSet<String> uuids = new TreeSet<>();
		for (Alert alert : Context.getAlertService().getAlertsByUser(null)) { uuids.add(alert.getUuid()); }
		return uuids;
	}

	private static TreeSet<String> uuids(JsonNode list) {
		TreeSet<String> uuids = new TreeSet<>();
		for (JsonNode result : list.get("results")) { uuids.add(result.get("uuid").asText()); }
		return uuids;
	}

	private interface Call { Object answer(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception; }

	private static MockHttpServletResponse send(String path, Call call, String... parameters) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws/rest/v1/" + path);
		for (int i = 0; i < parameters.length; i += 2) { request.addParameter(parameters[i], parameters[i + 1]); }
		MockHttpServletResponse response = new MockHttpServletResponse();
		Object body;
		try { body = call.answer(request, response); }
		catch (Exception e) { body = controller().handleException(e, request, response); }
		// The stack trace names the test's own lines.
		if (body instanceof java.util.Map && ((java.util.Map<?, ?>) body).get("error") instanceof java.util.Map) {
			body = Collections.singletonMap("message", ((java.util.Map<?, ?>) ((java.util.Map<?, ?>) body).get("error")).get("message"));
		}
		response.getWriter().write(MAPPER.writeValueAsString(body));
		return response;
	}

	private static MainResourceController controller() { return Context.getRegisteredComponents(MainResourceController.class).get(0); }

	private static JsonNode list(String... parameters) throws Exception {
		MockHttpServletResponse response = send("alert", (req, res) -> controller().get("alert", req, res), parameters);
		assertEquals(response.getContentAsString(), 200, response.getStatus());
		return MAPPER.readTree(response.getContentAsString());
	}

	/** The oldest webservices.rest that this module supports refuses a "v" that names the default. */
	private static MockHttpServletResponse one(String uuid, String representation) throws Exception {
		String[] parameters = "default".equals(representation) ? new String[0] : new String[] { "v", representation };
		return send("alert/" + uuid, (req, res) -> controller().retrieve("alert", uuid, req, res), parameters);
	}

	private static MockHttpServletResponse recipients(String alert, String uuid) throws Exception {
		MainSubResourceController sub = Context.getRegisteredComponents(MainSubResourceController.class).get(0);
		return send("alert/" + alert + "/recipient", (req, res) -> uuid == null ? sub.get("alert", alert, "recipient", req, res)
		        : sub.retrieve("alert", alert, "recipient", uuid, req, res));
	}
}
