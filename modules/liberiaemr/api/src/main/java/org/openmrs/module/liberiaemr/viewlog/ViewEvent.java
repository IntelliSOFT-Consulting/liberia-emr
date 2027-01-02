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

import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;

import org.openmrs.Role;
import org.openmrs.User;

/** One answer that the server gave to a signed-in user: what was asked for and what came back, as names of records only. */
public final class ViewEvent {

	/** How the record was read. A line holds the sum of the ways of its sitting. */
	public static final int PAGE = 1;

	public static final int REST = 2;

	public static final int FHIR = 4;

	public static final int EXPORT = 8;

	public static final int OLDER = 16;

	static final int MAX_ROLES = 500;

	final User user;

	final String roles;

	final Integer location;

	final int way;

	/** The uuids in the address and the parameters. */
	final Set<String> asked = new HashSet<String>();

	/** The numbers in the parameters of the older pages, each as "kind:number". */
	final Set<String> numbers = new HashSet<String>();

	/** The answer as it was sent. The writer reads the uuids in it, and keeps nothing else. */
	byte[] answer;

	/** Uuids read from the answer already. */
	Set<String> answered = Collections.emptySet();

	/** The client may be known only from the answer: one record was asked for, or something was saved. */
	boolean clientInAnswer;

	/** The records were asked for without their uuids, so the answer cannot tell which ones it shows. */
	boolean unnamed;

	/** The answer is a tree of results: it names the concepts, and no record. */
	boolean tree;

	/** The days that the tree was asked for, or null. */
	Date from;

	Date to;

	long time = System.currentTimeMillis();

	long nanos = System.nanoTime();

	public ViewEvent(User user, Integer location, int way) {
		this.user = user;
		this.roles = roles(user);
		this.location = location;
		this.way = way;
	}

	private static String roles(User user) {
		Set<String> names = new TreeSet<String>();
		if (user.getRoles() != null) {
			for (Role role : user.getRoles()) {
				names.add(role.getRole());
			}
		}
		String joined = String.join(", ", names);
		return joined.length() > MAX_ROLES ? joined.substring(0, MAX_ROLES) : joined;
	}

	public ViewEvent asked(Collection<String> uuids) {
		asked.addAll(uuids);
		return this;
	}

	public ViewEvent number(String kind, int number) {
		numbers.add(kind + ":" + number);
		return this;
	}

	public ViewEvent answer(byte[] bytes) {
		answer = bytes;
		return this;
	}

	public ViewEvent clientInAnswer(boolean value) {
		clientInAnswer = value;
		return this;
	}

	public ViewEvent unnamed(boolean value) {
		unnamed = value;
		return this;
	}

	public ViewEvent tree(Date from, Date to) {
		this.tree = true;
		this.from = from;
		this.to = to;
		return this;
	}

	public boolean namesSomething() {
		return !asked.isEmpty() || !numbers.isEmpty() || (answer != null && answer.length > 0);
	}

	/** Reads the uuids of the answer and lets the answer go. */
	void readAnswer() {
		byte[] bytes = answer;
		if (bytes != null) {
			answered = RecordNames.in(bytes);
			answer = null;
		}
	}
}
