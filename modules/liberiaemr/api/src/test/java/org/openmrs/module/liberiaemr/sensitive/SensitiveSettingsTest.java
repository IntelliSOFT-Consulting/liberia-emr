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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.HashMap;
import java.util.Map;
import org.junit.Test;

public class SensitiveSettingsTest {
	private static final String A = "50e845c3-7824-43ee-9d6e-181dda663dac";
	private static final String B = "13ac6924-2a97-4dfa-afbc-82b852a3b2bd";
	private static final String CIEL = "703AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

	private static SensitiveSettings of(String... pairs) {
		Map<String, String> stored = new HashMap<>();
		for (int i = 0; i < pairs.length; i += 2) { stored.put(pairs[i], pairs[i + 1]); }
		return SensitiveSettings.of(stored);
	}

	private static SensitiveRules rules(String... pairs) {
		Map<String, String> layers = new HashMap<>();
		for (int i = 0; i < pairs.length; i += 2) { layers.put(pairs[i], pairs[i + 1]); }
		return SensitiveRules.parse(layers);
	}

	@Test public void theSwitchIsOffWhenNothingSetsIt() {
		assertFalse(of().enabled());
		assertNull(of().rules());
		assertFalse(of(SensitiveSettings.ENABLED, "", SensitiveSettings.ENABLED_NATIONAL, "false").enabled());
	}

	@Test public void aSiteOverridesTheNationalChoiceAndAnAdministratorOverridesBoth() {
		String n = SensitiveSettings.ENABLED_NATIONAL, s = SensitiveSettings.ENABLED_SITE, a = SensitiveSettings.ENABLED;
		assertTrue(of(n, "false", s, "true").enabled());
		assertFalse(of(n, "true", s, "false").enabled());
		assertTrue(of(n, "true", s, " ").enabled());
		assertTrue(of(n, "false", s, "false", a, "true").enabled());
		assertFalse(of(n, "true", s, "true", a, "false").enabled());
	}

	@Test public void aMisspeltSwitchHidesMoreNotLess() {
		assertTrue(of(SensitiveSettings.ENABLED, "flase").enabled());
	}

	@Test public void minutesStayInRange() {
		assertEquals(5, of().minutes());
		assertEquals(5, of(SensitiveSettings.REVEAL_MINUTES, "soon").minutes());
		assertEquals(1, of(SensitiveSettings.REVEAL_MINUTES, "0").minutes());
		assertEquals(60, of(SensitiveSettings.REVEAL_MINUTES, "999").minutes());
		assertEquals(10, of(SensitiveSettings.REVEAL_MINUTES, "10").minutes());
	}

	@Test public void onWithoutRulesHidesEverythingAndSaysWhy() {
		SensitiveRules rules = of(SensitiveSettings.ENABLED, "true").rules();
		assertTrue(rules.hidesEverything());
		assertEquals("The national rules are missing", rules.problem());
	}

	@Test public void theRulesOfEveryLayerAreAddedTogether() {
		SensitiveRules rules = of(SensitiveSettings.ENABLED, "true", SensitiveSettings.RULES + "national",
		    "{\"questions\":[\"" + A + "\"],\"answers\":[\"" + CIEL + "\"]}", SensitiveSettings.RULES + "careysburg",
		    "{\"questions\":[\"" + B + "\"]}").rules();
		assertNull(rules.problem());
		assertTrue(rules.lists(SensitiveRules.QUESTIONS, A) && rules.lists(SensitiveRules.QUESTIONS, B.toUpperCase()));
		assertTrue(rules.lists(SensitiveRules.ANSWERS, CIEL));
		assertFalse(rules.lists(SensitiveRules.ANSWERS, A));
	}

	@Test public void aSiteCannotTakeFromTheNationalList() {
		SensitiveRules rules = rules("national", "{\"questions\":[\"" + A + "\"]}", "site", "{\"questions\":[]}", "other", "");
		assertTrue(rules.lists(SensitiveRules.QUESTIONS, A));
	}

	@Test public void rulesThatCannotBeUsedHideEverything() {
		String good = "{\"questions\":[\"" + A + "\"]}";
		for (String bad : new String[] { "{", "[]", "{\"question\":[]}", "{\"questions\":\"" + A + "\"}",
		        "{\"questions\":[\"${var.concept.hiv.test-result.uuid}\"]}", "{\"questions\":[\"\"]}", "{\"orders\":[]}" }) {
			for (SensitiveRules rules : new SensitiveRules[] { rules("national", bad), rules("national", good, "site", bad) }) {
				assertTrue(bad, rules.hidesEverything());
				assertTrue(bad, rules.lists(SensitiveRules.QUESTIONS, B));
				assertFalse(bad, rules.names(SensitiveRules.ANSWERS, B));
			}
		}
		assertTrue(rules("national", "{\"questions\":[]}").hidesEverything());
		assertTrue(rules("site", good).hidesEverything());
	}
}
