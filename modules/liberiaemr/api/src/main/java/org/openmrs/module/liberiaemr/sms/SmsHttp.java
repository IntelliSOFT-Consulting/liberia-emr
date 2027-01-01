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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * The gateway's only way out. Every address is checked against {@link SmsEndpointPolicy}, redirects
 * are not followed, certificates and host names are verified (the JDK's default, left alone), and
 * both time-outs are set. It logs nothing.
 * <p>
 * The body is streamed with a fixed length. That is not for speed: without it the JDK itself repeats a
 * POST once when the connection drops, which would send a message twice.
 */
class SmsHttp {

	static final String JSON = "application/json";

	static final String FORM = "application/x-www-form-urlencoded";

	private static final int MAX_ANSWER_BYTES = 64 * 1024;

	private final SmsEndpointPolicy policy;

	private final int timeoutMs;

	SmsHttp(SmsEndpointPolicy policy, int timeoutMs) {
		this.policy = policy;
		this.timeoutMs = timeoutMs;
	}

	/** @param body null for GET */
	SmsHttpResponse request(String method, String url, Map<String, String> headers, String contentType, String body)
	        throws SmsHttpException {
		try {
			policy.check(url);
		}
		catch (IllegalArgumentException e) {
			throw new SmsHttpException("address-not-allowed", false);
		}
		HttpURLConnection connection = null;
		boolean connected = false;
		try {
			connection = (HttpURLConnection) new URL(url).openConnection();
			connection.setRequestMethod(method);
			connection.setInstanceFollowRedirects(false);
			connection.setUseCaches(false);
			connection.setConnectTimeout(timeoutMs);
			connection.setReadTimeout(timeoutMs);
			for (Map.Entry<String, String> header : headers.entrySet()) {
				connection.setRequestProperty(header.getKey(), header.getValue());
			}
			connection.setRequestProperty("Accept", JSON);
			byte[] bytes = null;
			if (body != null) {
				bytes = body.getBytes(StandardCharsets.UTF_8);
				connection.setRequestProperty("Content-Type",
				    FORM.equals(contentType) ? contentType : contentType + "; charset=UTF-8");
				connection.setDoOutput(true);
				connection.setFixedLengthStreamingMode(bytes.length);
			}
			// Up to here nothing was sent: a failure to connect, or a bad certificate, is safe to repeat.
			connection.connect();
			connected = true;
			if (bytes != null) {
				try (OutputStream out = connection.getOutputStream()) {
					out.write(bytes);
				}
			}
			int status = connection.getResponseCode();
			if (status < 0) {
				throw new SmsHttpException("no-http-answer", true);
			}
			return new SmsHttpResponse(status, read(connection, status), retryAfter(connection));
		}
		catch (IOException e) {
			// The exception's own message can hold the address, and with it an account id.
			throw new SmsHttpException(e.getClass().getSimpleName(), connected);
		}
		catch (IllegalArgumentException e) {
			// A header value with a line break, for example. It happens before the connection.
			throw new SmsHttpException("invalid-request", connected);
		}
		finally {
			if (connection != null) {
				connection.disconnect();
			}
		}
	}

	/** Bounded in size and in time: a server that sends one byte at a time never trips the read time-out. */
	private String read(HttpURLConnection connection, int status) throws IOException {
		InputStream in = status >= 400 ? connection.getErrorStream() : connection.getInputStream();
		if (in == null) {
			return "";
		}
		long deadline = System.nanoTime() + timeoutMs * 1000000L;
		ByteArrayOutputStream bytes = new ByteArrayOutputStream();
		try (InputStream body = in) {
			byte[] buffer = new byte[4096];
			int count;
			while ((count = body.read(buffer)) >= 0) {
				bytes.write(buffer, 0, count);
				if (bytes.size() > MAX_ANSWER_BYTES || System.nanoTime() - deadline > 0) {
					throw new IOException("The answer is too long or too slow");
				}
			}
		}
		return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
	}

	/** @return Retry-After in seconds; 0 when absent or a date */
	private static long retryAfter(HttpURLConnection connection) {
		String value = connection.getHeaderField("Retry-After");
		return value != null && value.trim().matches("[0-9]{1,9}") ? Long.parseLong(value.trim()) : 0;
	}

	static String encode(String value) {
		try {
			return URLEncoder.encode(value, "UTF-8");
		}
		catch (UnsupportedEncodingException e) {
			throw new IllegalStateException(e);
		}
	}

	static String form(Map<String, String> fields) {
		StringBuilder form = new StringBuilder();
		for (Map.Entry<String, String> field : fields.entrySet()) {
			form.append(form.length() == 0 ? "" : "&").append(encode(field.getKey())).append('=')
			        .append(encode(field.getValue()));
		}
		return form.toString();
	}
}
