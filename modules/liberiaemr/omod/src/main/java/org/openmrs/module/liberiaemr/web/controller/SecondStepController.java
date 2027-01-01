/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.controller;

import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.servlet.http.HttpSession;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.audit.AuditLogWriter;
import org.openmrs.module.liberiaemr.moduleaccess.SecondStep;
import org.openmrs.module.liberiaemr.web.session.SecondStepSessionAdvice;
import org.openmrs.module.webservices.rest.web.RestConstants;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.ResponseBody;

/** Sets up one's own second step of signing in, and takes away that of somebody else who lost the phone (LE-712). */
@Controller
@RequestMapping("/rest/" + RestConstants.VERSION_1 + "/liberiaemr/secondstep")
public class SecondStepController {
	static final String RESET = "org.openmrs.module.liberiaemr.SecondStepReset";
	private static final String OFFERED = SecondStepController.class.getName() + ".offered";
	private static final String WRONG_PASSWORDS = SecondStepController.class.getName() + ".wrongPasswords";
	private static final int MOST_WRONG_PASSWORDS = 5;
	private static final long OFFER_ENDS = 15 * 60_000L;

	@Autowired
	private AuditLogWriter audit;

	void setAudit(AuditLogWriter audit) { this.audit = audit; }

	/** Waits in the session for the first code. Not serializable, so that the server does not write it to a file. */
	private static final class Offered {
		final String secret;
		final Integer user;
		final long until;
		/** Whose place it takes. Null when nothing was set up. */
		final String replaced;

		Offered(String secret, Integer user, long until, String replaced) {
			this.secret = secret;
			this.user = user;
			this.replaced = replaced;
			this.until = until;
		}
	}

	@RequestMapping(method = RequestMethod.GET)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> status() {
		User user = Context.getAuthenticatedUser();
		if (user == null) { return refused(HttpStatus.UNAUTHORIZED, "signedOut"); }
		Map<String, Object> answer = new LinkedHashMap<>();
		answer.put("available", SecondStep.available());
		answer.put("enrolled", SecondStep.enrolled(user));
		answer.put("recoveryCodesLeft", SecondStep.recoveryCodesLeft(user));
		return new ResponseEntity<>(answer, HttpStatus.OK);
	}

	/** A new secret, for the present password. Who has one already, and wants to use another phone, gives a code of it, or a recovery code. */
	@RequestMapping(value = "/start", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> start(@RequestBody Map<String, String> sent, HttpSession session) {
		User user = Context.getAuthenticatedUser();
		if (user == null) { return refused(HttpStatus.UNAUTHORIZED, "signedOut"); }
		if (!SecondStep.available()) { return refused(HttpStatus.SERVICE_UNAVAILABLE, "unavailable"); }
		String replaced = null;
		if (SecondStep.enrolled(user)) {
			SecondStep.Attempt attempt = SecondStep.confirm(user, sent.get("code"));
			if (attempt.outcome() != SecondStep.Outcome.DONE) { return refused(attempt); }
			replaced = attempt.phone();
		}
		else if (sent.get("password") == null) { return refused(HttpStatus.BAD_REQUEST, "passwordRequired"); }
		else if (!SecondStep.isPassword(user, sent.get("password"))) { return wrongPassword(session); }
		session.removeAttribute(WRONG_PASSWORDS);
		SecondStep.Offer offer = SecondStep.offer(user);
		session.setAttribute(OFFERED, new Offered(offer.secret, user.getUserId(), System.currentTimeMillis() + OFFER_ENDS, replaced));
		Map<String, Object> answer = new LinkedHashMap<>();
		answer.put("secret", offer.secret);
		answer.put("qrCodeUri", offer.qrCode);
		return new ResponseEntity<>(answer, HttpStatus.OK);
	}

	/** The fifth one ends the session, so that an open page is no place to try passwords. */
	private static ResponseEntity<Map<String, Object>> wrongPassword(HttpSession session) {
		Object before = session.getAttribute(WRONG_PASSWORDS);
		int wrong = before instanceof Integer ? (Integer) before + 1 : 1;
		if (wrong < MOST_WRONG_PASSWORDS) {
			session.setAttribute(WRONG_PASSWORDS, wrong);
			return refused(HttpStatus.BAD_REQUEST, "passwordWrong");
		}
		Context.logout();
		session.invalidate();
		return refused(HttpStatus.UNAUTHORIZED, "signedOut");
	}

	@RequestMapping(value = "/confirm", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> confirm(@RequestBody Map<String, String> sent, HttpSession session) {
		User user = Context.getAuthenticatedUser();
		if (user == null) { return refused(HttpStatus.UNAUTHORIZED, "signedOut"); }
		Object waiting = session.getAttribute(OFFERED);
		Offered offered = waiting instanceof Offered ? (Offered) waiting : null;
		if (offered == null || !offered.user.equals(user.getUserId()) || offered.until < System.currentTimeMillis()) {
			session.removeAttribute(OFFERED);
			return refused(HttpStatus.BAD_REQUEST, "expired");
		}
		List<String> recovery = SecondStep.enrol(user, offered.secret, sent.get("code"), offered.replaced);
		if (recovery == null) { return refused(HttpStatus.BAD_REQUEST, "wrong"); }
		session.removeAttribute(OFFERED);
		// Meanwhile another phone was set up, or taken away.
		if (recovery.isEmpty()) { return refused(HttpStatus.BAD_REQUEST, "expired"); }
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("recoveryCodes", recovery), HttpStatus.OK);
	}

	@RequestMapping(value = "/recoverycodes", method = RequestMethod.POST)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> recoveryCodes(@RequestBody Map<String, String> sent) {
		User user = Context.getAuthenticatedUser();
		if (user == null) { return refused(HttpStatus.UNAUTHORIZED, "signedOut"); }
		SecondStep.Attempt attempt = SecondStep.confirm(user, sent.get("code"));
		if (attempt.outcome() != SecondStep.Outcome.DONE) { return refused(attempt); }
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("recoveryCodes", SecondStep.newRecoveryCodes(user)), HttpStatus.OK);
	}

	@RequestMapping(value = "/{userUuid}", method = RequestMethod.DELETE)
	@ResponseBody
	public ResponseEntity<Map<String, Object>> reset(@PathVariable("userUuid") String uuid) {
		Context.addProxyPrivilege(PrivilegeConstants.GET_USERS);
		User user;
		try { user = Context.getUserService().getUserByUuid(uuid); }
		finally { Context.removeProxyPrivilege(PrivilegeConstants.GET_USERS); }
		// The same answer for an account that is not there.
		if (user == null || !SecondStep.mayReset(user)) { return refused(HttpStatus.FORBIDDEN, "notAllowed"); }
		Map<String, Object> details = new LinkedHashMap<>();
		details.put("username", user.getUsername());
		details.put("systemId", user.getSystemId());
		boolean done = SecondStep.reset(user, () -> audit.record(RESET, user.getUuid(), Context.getAuthenticatedUser(), details, new Date()));
		return done ? new ResponseEntity<>(HttpStatus.NO_CONTENT) : refused(HttpStatus.NOT_FOUND, "notEnrolled");
	}

	private static ResponseEntity<Map<String, Object>> refused(SecondStep.Attempt attempt) {
		return new ResponseEntity<>(SecondStepSessionAdvice.stopped(attempt), HttpStatus.BAD_REQUEST);
	}

	private static ResponseEntity<Map<String, Object>> refused(HttpStatus status, String outcome) {
		return new ResponseEntity<>(Collections.<String, Object> singletonMap("outcome", outcome), status);
	}
}
