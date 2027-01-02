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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/** Finds the uuids in an address or an answer. Nothing else of either is kept. */
public final class RecordNames {

	/** OpenMRS keeps a uuid in 38 characters, and makes them with 36. */
	private static final int SHORTEST = 36;

	private static final int LONGEST = 38;

	/** The records, inside another one, that can belong to a module with its own view privilege. */
	private static final Set<String> RECORDS = new HashSet<String>(Arrays.asList("encounters", "obs", "diagnoses"));

	private static final List<String> NAMING = Arrays.asList("uuid", "ref", "default", "full", "links");

	private RecordNames() {
	}

	public static Set<String> in(String text) {
		Set<String> found = new HashSet<String>();
		if (text == null) {
			return found;
		}
		int start = 0;
		for (int i = 0; i <= text.length(); i++) {
			if (i == text.length() || !part(text.charAt(i))) {
				if (i - start >= SHORTEST && i - start <= LONGEST) {
					found.add(text.substring(start, i));
				}
				start = i + 1;
			}
		}
		return found;
	}

	/** An answer, compressed or not. One that cannot be unpacked raises an error, so that it is not passed over. */
	static Set<String> in(byte[] answer) {
		byte[] text = answer.length > 2 && answer[0] == (byte) 0x1f && answer[1] == (byte) 0x8b ? unpacked(answer) : answer;
		Set<String> found = new HashSet<String>();
		int start = 0;
		for (int i = 0; i <= text.length; i++) {
			if (i == text.length || !part((char) text[i])) {
				if (i - start >= SHORTEST && i - start <= LONGEST) {
					found.add(ascii(text, start, i - start));
				}
				start = i + 1;
			}
		}
		return found;
	}

	private static String ascii(byte[] text, int from, int length) {
		char[] letters = new char[length];
		for (int i = 0; i < length; i++) {
			letters[i] = (char) text[from + i];
		}
		return new String(letters);
	}

	private static boolean part(char c) {
		return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '-';
	}

	private static byte[] unpacked(byte[] answer) {
		ByteArrayOutputStream out = new ByteArrayOutputStream(answer.length * 6);
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(answer))) {
			byte[] part = new byte[8192];
			for (int n = in.read(part); n >= 0; n = in.read(part)) {
				out.write(part, 0, n);
			}
			return out.toByteArray();
		}
		catch (IOException e) {
			throw new IllegalStateException("The answer could not be unpacked", e);
		}
	}

	/**
	 * Whether a custom representation asks for encounters, observations or diagnoses without their uuid,
	 * and without that of the record of this kind around them.
	 *
	 * @param custom the representation without its prefix
	 * @param record whether the resource itself is one of these
	 */
	public static boolean leavesOutUuid(String custom, boolean record) {
		// For each open bracket: whether it is such a record, and whether a uuid names it. null: not such a record.
		Deque<boolean[]> open = new ArrayDeque<boolean[]>();
		StringBuilder word = new StringBuilder();
		boolean first = true;
		for (char c : (custom + ",").toCharArray()) {
			if (c != '(' && c != ')' && c != ',') {
				word.append(c);
				continue;
			}
			String name = word.toString().trim().replace(":", "").toLowerCase(Locale.ROOT);
			word.setLength(0);
			if (c == '(') {
				open.push(new boolean[] { first ? record : RECORDS.contains(name), false });
				first = false;
				continue;
			}
			if (NAMING.contains(name) && !open.isEmpty()) {
				open.peek()[1] = true;
			}
			if (c == ')' && !open.isEmpty()) {
				boolean[] closed = open.pop();
				if (closed[0] && !closed[1] && !inside(open)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Inside an encounter, say. That one is looked at when its own bracket closes. */
	private static boolean inside(Deque<boolean[]> open) {
		for (boolean[] around : open) {
			if (around[0]) {
				return true;
			}
		}
		return false;
	}

}
