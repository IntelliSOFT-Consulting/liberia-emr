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
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Any SMS provider, on this machine. Tests never reach a real one. */
final class StubSmsServer implements AutoCloseable {

	static final class Call {

		String method;

		String uri;

		Headers headers;

		String body;
	}

	static final class Reply {

		final int status;

		final String body;

		long delayMs;

		final Map<String, String> headers = new LinkedHashMap<String, String>();

		Reply(int status, String body) {
			this.status = status;
			this.body = body;
		}

		Reply after(long millis) {
			delayMs = millis;
			return this;
		}

		Reply header(String name, String value) {
			headers.put(name, value);
			return this;
		}
	}

	private final HttpServer server;

	private final ExecutorService threads = Executors.newCachedThreadPool();

	final List<Call> calls = new CopyOnWriteArrayList<Call>();

	/** Used up first, one for each call to anything but the token address; then {@link #reply} again and again. */
	final List<Reply> next = new CopyOnWriteArrayList<Reply>();

	volatile Reply reply = new Reply(200, "{}");

	volatile Reply token = new Reply(200, "{\"token_type\":\"Bearer\",\"access_token\":\"tok-1\",\"expires_in\":\"3600\"}");

	final List<Call> tokenCalls = new CopyOnWriteArrayList<Call>();

	StubSmsServer() throws IOException {
		server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
		server.createContext("/", exchange -> {
			try {
				serve(exchange);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			finally {
				exchange.close();
			}
		});
		server.setExecutor(threads);
		server.start();
	}

	String url() {
		return "http://127.0.0.1:" + server.getAddress().getPort();
	}

	Call last() {
		return calls.get(calls.size() - 1);
	}

	private void serve(HttpExchange exchange) throws IOException, InterruptedException {
		Call call = new Call();
		call.method = exchange.getRequestMethod();
		call.uri = exchange.getRequestURI().toASCIIString();
		call.headers = exchange.getRequestHeaders();
		ByteArrayOutputStream body = new ByteArrayOutputStream();
		InputStream in = exchange.getRequestBody();
		for (int b = in.read(); b >= 0; b = in.read()) {
			body.write(b);
		}
		call.body = new String(body.toByteArray(), StandardCharsets.UTF_8);
		Reply answer;
		if (call.uri.contains("token")) {
			tokenCalls.add(call);
			answer = token;
		} else {
			calls.add(call);
			answer = next.isEmpty() ? reply : next.remove(0);
		}
		Thread.sleep(answer.delayMs);
		for (Map.Entry<String, String> header : answer.headers.entrySet()) {
			exchange.getResponseHeaders().add(header.getKey(), header.getValue());
		}
		byte[] bytes = answer.body.getBytes(StandardCharsets.UTF_8);
		exchange.sendResponseHeaders(answer.status, bytes.length == 0 ? -1 : bytes.length);
		if (bytes.length > 0) {
			exchange.getResponseBody().write(bytes);
		}
	}

	@Override
	public void close() {
		server.stop(0);
		threads.shutdownNow();
	}
}
