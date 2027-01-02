/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.viewlog;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.openmrs.api.context.Context;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Writes the log of opened records, away from the requests: a request only leaves a {@link ViewEvent} here. One
 * thread finds the clients, joins what belongs to one sitting, and writes. So two requests at once make one line.
 *
 * <p>What cannot be written waits and is tried again. If something is lost all the same, it is counted, and the
 * administrators are told: in the server log, as an OpenMRS alert, and with an entry in the audit log.
 */
public final class ViewLogWriter {

	public static final String GP_SITTING_MINUTES = "liberiaemr.viewLog.sittingMinutes";

	static final int DEFAULT_SITTING_MINUTES = 15;

	/** A longer one would join different visits. */
	static final int LONGEST_SITTING_MINUTES = 240;

	private static final Logger log = LoggerFactory.getLogger(ViewLogWriter.class);

	private static final ViewLogWriter INSTANCE = new ViewLogWriter();

	private static final int MOST_WAITING = 20000;

	/** Answers that wait to be read. Above this, a request reads its own. */
	private static final long MOST_BYTES = 32L * 1024 * 1024;

	private static final int BATCH = 500;

	private static final long SAVE_EVERY = TimeUnit.MINUTES.toNanos(1);

	/** The clock was changed when it and the running clock differ by more. */
	private static final long CLOCK = TimeUnit.MINUTES.toNanos(1);

	private final BlockingQueue<ViewEvent> waiting = new LinkedBlockingQueue<ViewEvent>(MOST_WAITING);

	private final AtomicLong bytes = new AtomicLong();

	private final AtomicLong lost = new AtomicLong();

	private final Map<String, ViewLine> sittings = new HashMap<String, ViewLine>();

	/** Lines whose sitting is over, until their last change is written. */
	private final List<ViewLine> ended = new ArrayList<ViewLine>();

	/** Taken from the queue, and not in a line yet. */
	private final List<ViewEvent> taken = new ArrayList<ViewEvent>();

	private volatile Thread thread;

	private volatile long failingSince;

	private volatile int failures;

	private boolean told;

	ViewLogWriter() {
	}

	public static ViewLogWriter get() {
		return INSTANCE;
	}

	/** Never waits and never fails: the request goes on. */
	public void add(ViewEvent event) {
		try {
			int size = event.answer == null ? 0 : event.answer.length;
			if (size > 0 && bytes.get() + size > MOST_BYTES) {
				event.readAnswer();
				size = 0;
			}
			bytes.addAndGet(size);
			if (!waiting.offer(event)) {
				bytes.addAndGet(-size);
				lose(1, null);
			}
		}
		catch (RuntimeException e) {
			lose(1, e);
		}
	}

	/** Counts what was lost. The first one is an error in the server log at once, and the rest follows with the alert. */
	public void lose(long count, Throwable cause) {
		if (lost.getAndAdd(count) == 0) {
			log.error("An opened record could not be logged ({})", cause == null ? "too many are waiting" : cause.toString());
		}
	}

	/** Whether what was opened is written down at the moment. */
	public boolean isWriting() {
		return failingSince == 0 && lost.get() == 0;
	}

	public synchronized void start() {
		if (thread != null) {
			return;
		}
		Thread started = new Thread(this::run, "liberiaemr-view-log");
		started.setDaemon(true);
		thread = started;
		started.start();
	}

	/** Writes what is left. */
	public void stop() {
		Thread stopping;
		synchronized (this) {
			stopping = thread;
			thread = null;
		}
		if (stopping == null) {
			return;
		}
		if (failures > 0) {
			// It waits before it tries again.
			stopping.interrupt();
		}
		try {
			stopping.join(TimeUnit.SECONDS.toMillis(20));
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		if (stopping.isAlive()) {
			log.error("The log of opened records did not finish writing before the server stopped");
		}
	}

	private void run() {
		while (thread == Thread.currentThread()) {
			try {
				ViewEvent first = waiting.poll(1, TimeUnit.SECONDS);
				if (first != null) {
					take(first);
					// A page sends its requests together, so they are written together.
					TimeUnit.MILLISECONDS.sleep(300);
				}
				if (failures > 0) {
					TimeUnit.SECONDS.sleep(Math.min(60, 1L << Math.min(failures, 6)));
				}
				writeInSession(false);
			}
			catch (InterruptedException e) {
				log.debug("The log of opened records stops");
			}
			catch (Throwable e) {
				failed(e);
			}
		}
		try {
			writeInSession(true);
			if (!isWriting() || !taken.isEmpty() || !waiting.isEmpty()) {
				log.error("The server stops, and {} answers were not written to the log of opened records", left());
			}
		}
		catch (Throwable e) {
			log.error("The last opened records could not be written", e);
		}
	}

	private long left() {
		return taken.size() + waiting.size() + lost.get();
	}

	private void writeInSession(boolean all) {
		if (waiting.isEmpty() && taken.isEmpty() && lost.get() == 0 && due(all).isEmpty()) {
			return;
		}
		Context.openSession();
		try {
			write(Context.getRegisteredComponent("liberiaemr.ViewLogStore", ViewLogStore.class), all);
		}
		finally {
			Context.closeSession();
		}
	}

	private void take(ViewEvent event) {
		bytes.addAndGet(event.answer == null ? 0 : -event.answer.length);
		try {
			event.readAnswer();
			taken.add(event);
		}
		catch (RuntimeException e) {
			lose(1, e);
			event.answer = null;
			taken.add(event);
		}
	}

	/**
	 * One round, in the session of the caller. A failure is kept for the next round.
	 *
	 * @param all also what would otherwise wait for the next minute
	 */
	synchronized void write(ViewLogStore store, boolean all) {
		try {
			do {
				while (taken.size() < BATCH && !waiting.isEmpty()) {
					take(waiting.poll());
				}
				if (!taken.isEmpty()) {
					place(find(store), sittingNanos(store));
					taken.clear();
				}
			} while (!waiting.isEmpty());
			save(store, due(all));
		}
		catch (RuntimeException e) {
			failed(e);
			tell(store);
			return;
		}
		if (failures > 0) {
			log.info("The log of opened records is written again");
			failures = 0;
		}
		tell(store);
		failingSince = 0;
	}

	private List<ViewLogStore.Opened> find(ViewLogStore store) {
		try {
			return store.find(taken);
		}
		catch (RuntimeException e) {
			if (failures < 3 || !store.answers()) {
				throw e;
			}
			// The database works, so one of them is at fault. It must not hold up the others.
			List<ViewLogStore.Opened> opened = new ArrayList<ViewLogStore.Opened>();
			for (ViewEvent event : taken) {
				try {
					opened.addAll(store.find(Collections.singletonList(event)));
				}
				catch (RuntimeException one) {
					lose(1, one);
				}
			}
			return opened;
		}
	}

	private long sittingNanos(ViewLogStore store) {
		return TimeUnit.MINUTES.toNanos(
		    Math.min(store.number(GP_SITTING_MINUTES, DEFAULT_SITTING_MINUTES), LONGEST_SITTING_MINUTES));
	}

	private void place(List<ViewLogStore.Opened> opened, long sitting) {
		for (ViewLogStore.Opened one : opened) {
			String key = ViewLine.key(one.event.user.getUserId(), one.patient, one.encounter);
			ViewLine line = sittings.get(key);
			if (line == null || !line.covers(one.event, sitting, CLOCK)) {
				if (line != null && line.changed) {
					ended.add(line);
				}
				line = new ViewLine(one.event, one.patient, one.encounter, one.encounterType);
				sittings.put(key, line);
			}
			line.add(one.event);
		}
		long now = System.nanoTime();
		for (Iterator<ViewLine> lines = sittings.values().iterator(); lines.hasNext();) {
			ViewLine line = lines.next();
			if (!line.changed && now - line.lastNanos > sitting) {
				lines.remove();
			}
		}
	}

	private List<ViewLine> due(boolean all) {
		List<ViewLine> due = new ArrayList<ViewLine>(ended);
		long now = System.nanoTime();
		for (ViewLine line : sittings.values()) {
			if (line.changed && (all || line.soon || now - line.savedNanos >= SAVE_EVERY)) {
				due.add(line);
			}
		}
		return due;
	}

	private void save(ViewLogStore store, Collection<ViewLine> lines) {
		List<ViewLine> some = new ArrayList<ViewLine>();
		for (ViewLine line : lines) {
			some.add(line);
			if (some.size() == BATCH) {
				saveSome(store, some);
				some.clear();
			}
		}
		if (!some.isEmpty()) {
			saveSome(store, some);
		}
	}

	private void saveSome(ViewLogStore store, List<ViewLine> lines) {
		try {
			store.save(lines);
			lines.forEach(this::saved);
		}
		catch (RuntimeException e) {
			lines.forEach(line -> line.tried = true);
			if (failures < 3 || !store.answers()) {
				throw e;
			}
			// The database works, so one of the lines is at fault. It must not hold up the others.
			for (ViewLine line : lines) {
				try {
					store.save(Collections.singletonList(line));
				}
				catch (RuntimeException one) {
					lose(line.answers, one);
				}
				saved(line);
			}
		}
	}

	private void saved(ViewLine line) {
		line.written = true;
		line.changed = false;
		line.soon = false;
		line.savedNanos = System.nanoTime();
		ended.remove(line);
	}

	private void failed(Throwable cause) {
		if (failures++ == 0) {
			failingSince = System.currentTimeMillis();
			told = false;
			log.error("The log of opened records cannot be written. It is tried again until it can", cause);
		}
	}

	/** Once when writing starts to fail, as far as the database still takes it, and once with what was lost. */
	private void tell(ViewLogStore store) {
		long count = failures == 0 ? lost.get() : 0;
		if (count == 0 && (failures < 2 || told)) {
			return;
		}
		try {
			store.tell(count, new Date(failingSince == 0 ? System.currentTimeMillis() : failingSince));
			told = failures > 0;
			lost.addAndGet(-count);
			if (count > 0) {
				log.error("{} answers are missing in the log of opened records", count);
			}
		}
		catch (RuntimeException e) {
			log.warn("The administrators could not be told that the log of opened records fails ({})", e.getClass().getName());
		}
	}

	/** For tests: as after a restart of the server. */
	synchronized void forget() {
		waiting.clear();
		taken.clear();
		sittings.clear();
		ended.clear();
		bytes.set(0);
		lost.set(0);
		failures = 0;
		failingSince = 0;
		told = false;
	}
}
