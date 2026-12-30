/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.sensitive;

import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.GlobalProperty;
import org.openmrs.api.context.Context;
import org.openmrs.util.PrivilegeConstants;

/**
 * The switch, the rules, and the length of a reveal (ADR 0016), read for each request so that a change
 * applies at once.
 *
 * <p>The switch has one property for each level, because Initializer writes a changed file over whatever
 * is in the database: with one shared property, a changed national file would undo a site's choice and an
 * administrator's. No content package may ship {@link #ENABLED}.
 */
public final class SensitiveSettings {
	private static final String PREFIX = "liberiaemr.sensitiveValues.";
	/** An administrator's choice. Blank follows the content packages. */
	public static final String ENABLED = PREFIX + "enabled";
	public static final String ENABLED_SITE = PREFIX + "enabled.site";
	public static final String ENABLED_NATIONAL = PREFIX + "enabled.national";
	public static final String RULES = PREFIX + "rules.";
	public static final String REVEAL_MINUTES = PREFIX + "revealMinutes";
	public static final int DEFAULT_MINUTES = 5;
	private static final int MAX_MINUTES = 60;
	/** Held by no role until the MOH and the clinical team name them. */
	public static final String PRIVILEGE = "View Sensitive Values";

	private static final Log log = LogFactory.getLog(SensitiveSettings.class);

	private static volatile String logged;

	private final boolean enabled;
	private final SensitiveRules rules;
	private final int minutes;

	private SensitiveSettings(boolean enabled, SensitiveRules rules, int minutes) {
		this.enabled = enabled;
		this.rules = rules;
		this.minutes = minutes;
	}

	public static SensitiveSettings read() {
		Map<String, String> stored = new TreeMap<>();
		Context.addProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		try {
			for (GlobalProperty property : Context.getAdministrationService().getGlobalPropertiesByPrefix(PREFIX)) {
				stored.put(property.getProperty(), property.getPropertyValue());
			}
		}
		catch (RuntimeException e) {
			log.error("The sensitive value settings could not be read, so every value is hidden", e);
			return new SensitiveSettings(true, SensitiveRules.hideEverything("The settings could not be read"),
			        DEFAULT_MINUTES);
		}
		finally {
			Context.removeProxyPrivilege(PrivilegeConstants.GET_GLOBAL_PROPERTIES);
		}
		return of(stored);
	}

	static SensitiveSettings of(Map<String, String> stored) {
		boolean enabled = enabled(stored);
		SensitiveRules rules = null;
		if (enabled) {
			Map<String, String> layers = new TreeMap<>();
			for (Map.Entry<String, String> property : stored.entrySet()) {
				if (property.getKey().toLowerCase(Locale.ROOT).startsWith(RULES.toLowerCase(Locale.ROOT))) {
					layers.put(property.getKey().substring(RULES.length()), property.getValue());
				}
			}
			rules = SensitiveRules.parse(layers);
			// Read for each request, so said once for each problem.
			if (rules.hidesEverything() && !rules.problem().equals(logged)) {
				log.error("Every value is hidden. " + rules.problem());
			}
			logged = rules.problem();
		}
		return new SensitiveSettings(enabled, rules, minutes(stored.get(REVEAL_MINUTES)));
	}

	/** The administrator's choice, then the site's, then the national one, then off. */
	private static boolean enabled(Map<String, String> stored) {
		for (String name : new String[] { ENABLED, ENABLED_SITE, ENABLED_NATIONAL }) {
			String value = stored.get(name);
			if (value == null || value.trim().isEmpty()) { continue; }
			// Anything but a plain "false" is on, so a misspelt value hides more, not less.
			return !"false".equalsIgnoreCase(value.trim());
		}
		return false;
	}

	private static int minutes(String value) {
		try { return Math.max(1, Math.min(MAX_MINUTES, Integer.parseInt(value.trim()))); }
		catch (RuntimeException e) { return DEFAULT_MINUTES; }
	}

	public boolean enabled() { return enabled; }

	/** Null while the switch is off. */
	public SensitiveRules rules() { return rules; }

	public int minutes() { return minutes; }
}
