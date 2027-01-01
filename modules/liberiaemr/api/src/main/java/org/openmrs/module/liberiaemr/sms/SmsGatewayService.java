/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sms;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * The one way to send an SMS (ADR 0017). It is off until an administrator turns it on.
 * <p>
 * A job calls {@link #send} with a purpose, a key, the number, the finished text and its consent
 * decision. The gateway then makes at most one attempt per call. It keeps no text, so it cannot repeat
 * a message on its own: after TRY_LATER the job offers the same key again, and so checks consent
 * again too. It logs no number, no text and no credentials.
 */
@Component("liberiaemr.SmsGatewayService")
public class SmsGatewayService {

	/** Fixed, so that this cannot be used to write to somebody. */
	public static final String TEST_TEXT = "LiberiaEMR test message. You do not need to do anything.";

	/** Three parts of an SMS in the basic alphabet: a longer text is a mistake, and costs more. */
	static final int MAX_TEXT_LENGTH = 459;

	static final long FIRST_WAIT_MS = 5 * 60 * 1000L;

	private static final long MAX_WAIT_MS = 24 * 60 * 60 * 1000L;

	private static final long MINUTE_MS = 60 * 1000L;

	private static final long DAY_MS = 24 * 60 * MINUTE_MS;

	private static final int TESTS_PER_DAY = 10;

	private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n]]");

	private static final Logger log = LoggerFactory.getLogger(SmsGatewayService.class);

	@Autowired
	private SmsMessageStore store;

	/** Limits and keys are checked and the row is written by one thread at a time; sending is not. */
	private final Object recording = new Object();

	private Map<String, String> environment = System.getenv();

	private String tokensFor;

	private SmsTokens tokens;

	/** A message that may be sent now. */
	private static final class Attempt {

		String uuid;

		int number;
	}

	/**
	 * Sends one message, or says why not. Call it outside a long transaction: it waits for the provider.
	 *
	 * @return never null; {@link SmsStatus#NOT_SENT} leaves no record
	 */
	public SmsResult send(SmsRequest request) {
		if (request.getPurpose() == SmsPurpose.TEST) {
			throw new IllegalArgumentException("A test message is sent with sendTest");
		}
		return send(request, null, false);
	}

	/**
	 * Sends the fixed test text to a number typed in by an administrator, once a minute and ten times a
	 * day at most. Being switched off stops it too. The caller checks the privilege.
	 */
	public SmsResult sendTest(String phoneNumber, User requestedBy) {
		SmsRequest request = new SmsRequest(SmsPurpose.TEST, "test:" + UUID.randomUUID(), phoneNumber, TEST_TEXT,
		        SmsConsent.given());
		SmsResult result = send(request, requestedBy == null ? null : requestedBy.getUserId(), true);
		log.info("AUDIT: SMS test message requested by user id {}: {}", requestedBy == null ? null
		        : requestedBy.getUserId(), result);
		return result;
	}

	private SmsResult send(SmsRequest request, Integer requestedBy, boolean test) {
		SmsSettings settings = settings();
		if (!settings.isEnabled()) {
			return notSent(request, SmsResult.REASON_OFF, null);
		}
		if (!SmsConsent.isGiven(request.getConsent())) {
			return notSent(request, SmsResult.REASON_NO_CONSENT, null);
		}
		String text = request.getText();
		if (text == null || text.trim().isEmpty() || text.length() > MAX_TEXT_LENGTH || CONTROL.matcher(text).find()) {
			return notSent(request, SmsResult.REASON_INVALID_TEXT, null);
		}
		String number = settings.getPhoneNumbers().normalise(request.getPhoneNumber());
		if (number == null) {
			return notSent(request, SmsResult.REASON_INVALID_NUMBER, null);
		}
		if (!settings.isCountryAllowed(number)) {
			return notSent(request, SmsResult.REASON_COUNTRY, null);
		}
		SmsProvider provider = provider(settings);
		if (!problems(settings, provider).isEmpty()) {
			return notSent(request, SmsResult.REASON_NOT_CONFIGURED, null);
		}

		String masked = SmsPhoneNumbers.mask(number);
		String keyHash = hash(request.getPurpose() + ":" + request.getKey());
		Attempt attempt = new Attempt();
		SmsResult earlier = record(request, settings, keyHash, masked, requestedBy, test, attempt);
		if (earlier != null) {
			return earlier;
		}

		SmsAnswer answer;
		try {
			answer = provider.send(new SmsMessage(number, text, settings.getSenderName(), attempt.uuid));
		}
		catch (RuntimeException e) {
			// The class only: a message could repeat the request.
			answer = SmsAnswer.unknown(e.getClass().getSimpleName());
		}
		SmsStatus status = answer.getStatus();
		Date next = null;
		if (status == SmsStatus.TRY_LATER) {
			if (test || attempt.number >= settings.getAttempts()) {
				status = SmsStatus.GAVE_UP;
			} else {
				next = new Date(System.currentTimeMillis() + waitMs(attempt.number, answer.getRetryAfterSeconds()));
			}
		}
		try {
			store.finish(attempt.uuid, status, answer.getCode(), answer.getMessageId(), next);
		}
		catch (RuntimeException e) {
			// The row stays SENDING, which also stops a second message, and is UNKNOWN after a restart.
			log.error("The outcome of SMS {} could not be saved: {}", attempt.uuid, e.getClass().getSimpleName());
		}
		log.info("SMS {} ({}) through {}: {} {}", attempt.uuid, request.getPurpose(), settings.getProvider(), status,
		    answer.getCode() == null ? "" : answer.getCode());
		return new SmsResult(status, answer.getCode(), settings.getProvider(), answer.getMessageId(), attempt.uuid,
		        masked, next, false);
	}

	/** @return null when the attempt is recorded and may be made; otherwise the answer for the caller */
	private SmsResult record(SmsRequest request, SmsSettings settings, String keyHash, String masked,
	        Integer requestedBy, boolean test, Attempt attempt) {
		synchronized (recording) {
			Date now = new Date();
			SmsMessageStore.Row row = store.find(keyHash);
			if (row != null && row.status != SmsStatus.TRY_LATER) {
				return new SmsResult(row.status, row.reason, row.provider, row.providerMessageId, row.uuid,
				        row.maskedNumber, null, true);
			}
			if (row != null && row.nextAttempt != null && row.nextAttempt.after(now)) {
				return notSent(request, SmsResult.REASON_WAITING, row.nextAttempt);
			}
			if (test && store.countSince(ago(now, MINUTE_MS), SmsPurpose.TEST) >= 1) {
				return notSent(request, SmsResult.REASON_LIMIT, new Date(now.getTime() + MINUTE_MS));
			}
			if (test && store.countSince(ago(now, DAY_MS), SmsPurpose.TEST) >= TESTS_PER_DAY) {
				return notSent(request, SmsResult.REASON_LIMIT, null);
			}
			if (store.countSince(ago(now, MINUTE_MS), null) >= settings.getPerMinute()) {
				return notSent(request, SmsResult.REASON_LIMIT, new Date(now.getTime() + MINUTE_MS));
			}
			if (store.countSince(ago(now, DAY_MS), null) >= settings.getPerDay()) {
				return notSent(request, SmsResult.REASON_LIMIT, null);
			}
			if (row == null) {
				attempt.uuid = UUID.randomUUID().toString();
				attempt.number = 1;
				store.insert(keyHash, attempt.uuid, request.getPurpose(), settings.getProvider(), masked, requestedBy,
				    now);
				return null;
			}
			attempt.uuid = row.uuid;
			attempt.number = row.attempts + 1;
			if (!store.startNextAttempt(row.id, settings.getProvider(), masked, now)) {
				return notSent(request, SmsResult.REASON_WAITING, null);
			}
			return null;
		}
	}

	private static Date ago(Date now, long millis) {
		return new Date(now.getTime() - millis);
	}

	/** 5 minutes, then 10, 20 and so on; longer when the provider asks for it, and a day at most. */
	static long waitMs(int attempt, long retryAfterSeconds) {
		return Math.min(MAX_WAIT_MS, Math.max(FIRST_WAIT_MS << (attempt - 1), retryAfterSeconds * 1000));
	}

	private static SmsResult notSent(SmsRequest request, String reason, Date nextAttempt) {
		log.info("An SMS ({}) was not sent: {}", request.getPurpose(), reason);
		return SmsResult.notSent(reason, nextAttempt);
	}

	/** @return whether the gateway can send, and if not why; no secret and no account name */
	public Map<String, Object> getStatus() {
		SmsSettings settings = settings();
		List<String> problems = problems(settings, provider(settings));
		Date now = new Date();
		Map<String, Object> status = new LinkedHashMap<String, Object>();
		status.put("enabled", settings.isEnabled());
		status.put("provider", settings.getProvider().isEmpty() ? null : settings.getProvider());
		status.put("providers", new ArrayList<String>(SmsProviders.ids()));
		status.put("sendsNothing", !settings.isEnabled() || !problems.isEmpty()
		        || SmsProviders.LOG.equals(settings.getProvider()));
		status.put("problems", problems);
		status.put("senderName", settings.getSenderName());
		status.put("attemptsLastMinute", store.countSince(ago(now, MINUTE_MS), null));
		status.put("maxPerMinute", settings.getPerMinute());
		status.put("attemptsLastDay", store.countSince(ago(now, DAY_MS), null));
		status.put("maxPerDay", settings.getPerDay());
		return status;
	}

	/**
	 * Asks the provider for the balance, with the configured credentials. It works while the gateway is
	 * off, so that an account can be checked first: it sends no message and nothing about a person.
	 *
	 * @return ok, balance, message
	 */
	public Map<String, Object> getBalance() {
		SmsSettings settings = settings();
		SmsProvider provider = provider(settings);
		Map<String, Object> result = new LinkedHashMap<String, Object>();
		result.put("ok", false);
		result.put("balance", null);
		result.put("message", null);
		if (!problems(settings, provider).isEmpty()) {
			result.put("message", "The gateway is not configured: see its status");
			return result;
		}
		try {
			Map<String, Object> balance = provider.balance();
			result.put("ok", balance != null);
			result.put("balance", balance);
			result.put("message", balance == null ? "This provider's balance cannot be read here" : null);
		}
		catch (SmsHttpException e) {
			result.put("message", "The provider did not give a balance: " + e.getMessage());
		}
		return result;
	}

	/** @return the newest send records, with masked numbers */
	public List<Map<String, Object>> getMessages(int limit) {
		return store.latest(limit);
	}

	/** @return what became of a message offered earlier with this key, or null; it sends nothing */
	public SmsResult find(SmsPurpose purpose, String key) {
		SmsMessageStore.Row row = store.find(hash(purpose + ":" + key));
		return row == null ? null : new SmsResult(row.status, row.reason, row.provider, row.providerMessageId, row.uuid,
		        row.maskedNumber, row.nextAttempt, true);
	}

	/** Called at module start. */
	public void markInterrupted() {
		int interrupted = store.markInterrupted();
		if (interrupted > 0) {
			log.warn("{} SMS were being sent when the server stopped; whether they went out is not known", interrupted);
		}
	}

	/** Read as the system: who may use the gateway is for the caller to check, and need not read every setting. */
	private static SmsSettings settings() {
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			return new SmsSettings(Context.getAdministrationService());
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
	}

	private SmsProvider provider(SmsSettings settings) {
		SmsCredentials credentials = SmsCredentials.fromEnvironment(environment);
		return SmsProviders.create(settings.getProvider(), new SmsProviders.Setup(settings, credentials,
		        SmsEndpointPolicy.fromEnvironment(environment), tokens(settings, credentials)));
	}

	/** An access token is only good for the account and address it was made for. */
	private synchronized SmsTokens tokens(SmsSettings settings, SmsCredentials credentials) {
		String wanted = hash(settings.getProvider() + "\n" + settings.getBaseUrl("") + "\n" + settings.getTemplate()
		        + "\n" + credentials.getUsername() + "\n" + credentials.getSecret());
		if (!wanted.equals(tokensFor)) {
			tokens = new SmsTokens();
			tokensFor = wanted;
		}
		return tokens;
	}

	private static List<String> problems(SmsSettings settings, SmsProvider provider) {
		if (settings.getProvider().isEmpty()) {
			return Collections.singletonList(SmsSettings.GP_PROVIDER + " is not set");
		}
		if (provider == null) {
			return Collections.singletonList(SmsSettings.GP_PROVIDER + " must be one of " + SmsProviders.ids());
		}
		List<String> problems = new ArrayList<String>(settings.getProblems());
		problems.addAll(provider.problems());
		return problems;
	}

	private static String hash(String value) {
		try {
			StringBuilder hex = new StringBuilder(64);
			for (byte part : MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))) {
				hex.append(String.format("%02x", part));
			}
			return hex.toString();
		}
		catch (NoSuchAlgorithmException e) {
			throw new IllegalStateException(e);
		}
	}

	/** For tests, which cannot set the server's environment. */
	void setEnvironment(Map<String, String> environment) {
		this.environment = environment;
	}
}
