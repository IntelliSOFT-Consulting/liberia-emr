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

import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;

/** Any provider with a plain HTTP API, described by {@link SmsHttpTemplate} in the settings. */
final class HttpTemplateProvider extends AbstractHttpProvider {

	private final SmsHttpTemplate template;

	private final String templateProblem;

	HttpTemplateProvider(SmsProviders.Setup setup) {
		super(setup, "");
		SmsHttpTemplate parsed = null;
		String problem = null;
		try {
			parsed = SmsHttpTemplate.parse(setup.settings.getTemplate());
		}
		catch (IllegalArgumentException e) {
			problem = SmsSettings.GP_TEMPLATE + ": " + e.getMessage();
		}
		this.template = parsed;
		this.templateProblem = problem;
	}

	@Override
	public List<String> problems() {
		List<String> problems = super.problems();
		if (template == null) {
			problems.add(templateProblem);
			return problems;
		}
		if (template.needsUsername()) {
			needUsername(problems, "the template uses it");
		}
		if (template.needsSecret()) {
			needSecret(problems, "the template uses it");
		}
		if (template.getTokenUrl() != null) {
			try {
				setup.policy.checkBase(template.getTokenUrl());
			}
			catch (IllegalArgumentException e) {
				problems.add("authentication.tokenUrl: " + e.getMessage());
			}
		}
		return problems;
	}

	@Override
	public SmsAnswer send(SmsMessage message) {
		SmsHttpTemplate.Values values = new SmsHttpTemplate.Values(message, setup.credentials);
		SmsHttpResponse response = null;
		try {
			for (int attempt = 1; attempt <= 2; attempt++) {
				String token = template.getTokenUrl() == null ? null : setup.tokens.get(setup.http,
				    template.getTokenUrl(), setup.credentials, template.getScope());
				Map<String, String> headers = template.headers(values, setup.credentials, token);
				response = setup.http.request(template.getMethod(), baseUrl + template.path(values), headers,
				    template.getContentType(), template.body(values));
				if (response.getStatus() != 401 || token == null) {
					break;
				}
				setup.tokens.forget();
			}
		}
		catch (SmsTokens.TokenException e) {
			return e.getAnswer();
		}
		catch (SmsHttpException e) {
			return SmsAnswers.ofException(e);
		}
		return read(response, message);
	}

	private SmsAnswer read(SmsHttpResponse response, SmsMessage message) {
		JsonNode body = response.json();
		String code = template.getErrorPath() == null ? null : SmsAnswers.code(body, template.getErrorPath());
		if (template.getTryLaterStatuses().contains(response.getStatus())) {
			return SmsAnswer.tryLater("http-" + response.getStatus() + (code == null ? "" : ":" + code),
			    response.getRetryAfterSeconds());
		}
		if (!response.isSuccess()) {
			return SmsAnswers.ofFailure(response, code);
		}
		if (template.getSuccessPath() != null) {
			JsonNode found = body.at(template.getSuccessPath());
			if (!found.isValueNode()) {
				return SmsAnswer.unknown("malformed-answer");
			}
			if (!template.getSuccessValues().contains(found.asText())) {
				return SmsAnswer.refused(code == null ? "not-successful" : code);
			}
		}
		if (template.getIdPath() == null) {
			return SmsAnswer.accepted(null);
		}
		String id = body.at(template.getIdPath()).asText("");
		// Without a rule for success, the id is the only sign that this is the provider's answer.
		if (id.isEmpty() && template.getSuccessPath() == null) {
			return SmsAnswer.unknown("malformed-answer");
		}
		return SmsAnswer.accepted(SmsAnswers.safeId(id, message));
	}
}
