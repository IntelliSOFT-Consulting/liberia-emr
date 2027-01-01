/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.moduleaccess;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

/**
 * The lists over all patients that the pages of the distribution show (LE-703), from {@code page-lists.properties}.
 * {@code scripts/validate/page-lists.cjs} reads the same file and compares it with the pinned frontend apps.
 */
public final class PageLists {
	private static final Properties LISTS = new Properties();
	static {
		try (InputStream in = PageLists.class.getResourceAsStream("/page-lists.properties")) {
			LISTS.load(new InputStreamReader(in, StandardCharsets.UTF_8));
		}
		catch (IOException | NullPointerException e) { throw new IllegalStateException("page-lists.properties could not be read", e); }
	}

	private PageLists() { }

	public static String get(String name) {
		String list = LISTS.getProperty(name);
		if (list == null) { throw new IllegalArgumentException("page-lists.properties has no " + name); }
		return list;
	}
}
