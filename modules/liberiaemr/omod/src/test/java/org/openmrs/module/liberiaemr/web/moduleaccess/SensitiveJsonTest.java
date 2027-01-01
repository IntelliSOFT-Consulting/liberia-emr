/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.web.moduleaccess;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Entry;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRecords.Kind;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;

/** Payloads whose records the database does not know, so the payload itself must be enough or be hidden. */
public class SensitiveJsonTest {
	private static final String QUESTION = "50e845c3-7824-43ee-9d6e-181dda663dac";
	private static final String ANSWER = "44b20263-5eac-40ac-9590-48a289c49c57";
	private static final String TYPE = "58ecade3-772f-45c5-b246-1cbb0bc1a595";
	private static final String PLAIN = "5087AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";
	private static final SensitiveRules RULES = SensitiveRules.parse(Collections.singletonMap("national",
	    "{\"questions\":[\"" + QUESTION + "\"],\"answers\":[\"" + ANSWER + "\"],\"encounterTypes\":[\"" + TYPE + "\"]}"));
	private static final SensitiveJson.Records UNKNOWN = new SensitiveJson.Records() {
		@Override public Map<String, Entry> find(Collection<String> uuids) { return Collections.emptyMap(); }

		@Override public List<Object[]> hiddenTimes(String patient, Collection<String> concepts) { return Collections.emptyList(); }
	};

	private static String mask(String body, Kind listed, SensitiveRules rules) throws Exception {
		return new String(SensitiveJson.mask(body.getBytes(StandardCharsets.UTF_8), rules, UNKNOWN, patient -> "me".equals(patient),
		    listed, "me"), StandardCharsets.UTF_8);
	}

	private static String mask(String body) throws Exception { return mask(body, null, RULES); }

	private static String obs(String question, String value) {
		return "{\"concept\":{\"uuid\":\"" + question + "\",\"display\":\"Test\"},\"display\":\"Test: Secret\",\"value\":" + value + "}";
	}

	private static String inEncounter(String obs) {
		return "{\"encounterType\":{\"uuid\":\"" + PLAIN + "\"},\"obs\":[" + obs + "]}";
	}

	@Test public void nothingToHideReturnsTheSameBytes() throws Exception {
		byte[] body = inEncounter(obs(PLAIN, "1.50")).getBytes(StandardCharsets.UTF_8);
		assertSame(body, SensitiveJson.mask(body, RULES, UNKNOWN, patient -> false, null, null));
	}

	/** SensitiveValueFilter refuses an answer that cannot be read. */
	@Test public void anAnswerIsOneDocument() throws Exception {
		String one = inEncounter(obs(PLAIN, "12"));
		assertEquals(one + " \r\n", mask(one + " \r\n"));
		for (String more : new String[] { inEncounter(obs(QUESTION, "12")), "]", "x" }) {
			try {
				mask(one + more);
				org.junit.Assert.fail(more);
			}
			catch (java.io.IOException expected) { // as it should
			}
		}
	}

	@Test public void aListedQuestionKeepsItsLabelAndLosesItsValue() throws Exception {
		JsonNode obs = new ObjectMapper().readTree(mask(inEncounter(obs(QUESTION, "{\"uuid\":\"x\",\"display\":\"Secret\",\"name\":{\"name\":\"Secret\"},\"names\":[{\"name\":\"Secret\"}]}"))))
		        .path("obs").get(0);
		assertFalse(obs.toString(), obs.toString().contains("Secret"));
		assertEquals("Test: Hidden: sensitive", obs.path("display").asText());
		assertEquals("Hidden: sensitive", obs.path("value").path("display").asText());
		assertEquals("Hidden: sensitive", obs.path("value").path("name").path("name").asText());
		assertEquals("hidden", obs.path("sensitive").asText());
	}

	@Test public void aHiddenRecordKeepsOnlyKnownFields() throws Exception {
		String extra = obs(QUESTION, "12").replaceFirst("\\{", "{\"interpretation\":\"Secret\",\"valueCodedName\":\"Secret\",\"later\":\"Secret\",\"comment\":\"Secret\",");
		assertFalse(mask(inEncounter(extra)).contains("Secret"));
	}

	@Test public void aListedAnswerHidesAnyQuestion() throws Exception {
		String masked = mask(inEncounter(obs(PLAIN, "{\"uuid\":\"" + ANSWER + "\",\"display\":\"Secret\"}")));
		assertFalse(masked, masked.contains("Secret") || masked.contains(ANSWER));
	}

	@Test public void whatCannotBeDecidedIsHidden() throws Exception {
		for (String obs : new String[] { "{\"display\":\"Test: Secret\"}", "{\"value\":\"Secret\"}",
		        "{\"concept\":{\"uuid\":\"" + PLAIN + "\"},\"value\":{\"display\":\"Secret\"}}",
		        "{\"concept\":{\"uuid\":\"" + PLAIN + "\"},\"display\":\"Test: Secret\"}" }) {
			assertFalse(obs, mask(inEncounter(obs)).contains("Secret"));
		}
		// A list of the resource itself, in a representation without a uuid.
		assertFalse(mask("{\"results\":[{\"display\":\"Test: Secret\"}]}", Kind.OBS, RULES).contains("Secret"));
		assertFalse(mask("{\"results\":[{\"display\":\"Secret 30/12/2026\"}]}", Kind.ENCOUNTER, RULES).contains("Secret"));
		assertFalse(mask("{\"display\":\"Test: Secret\"}", Kind.OBS, RULES).contains("Secret"));
	}

	@Test public void aGroupHidesTheValuesItRepeats() throws Exception {
		String group = "{\"uuid\":\"g\",\"concept\":{\"uuid\":\"" + PLAIN + "\",\"display\":\"Group\"},\"display\":\"Group: 12, Secret\",\"value\":null,"
		        + "\"groupMembers\":[" + obs(PLAIN, "12.0").replace("Secret", "12") + "," + obs(QUESTION, "\"Secret\"") + "]}";
		String masked = mask(inEncounter(group));
		assertFalse(masked, masked.contains("Secret"));
		assertTrue(masked, masked.contains("\"value\":12.0") && masked.contains("Group: Hidden: sensitive") && masked.contains("\"value\":null"));
	}

	@Test public void aListedEncounterHidesItsNameItsQuestionsAndItsValues() throws Exception {
		String masked = mask("{\"display\":\"Secret 30/12\",\"encounterType\":{\"uuid\":\"" + TYPE + "\",\"display\":\"Secret\",\"editPrivilege\":{\"display\":\"Edit\"}},"
		        + "\"form\":{\"uuid\":\"f\",\"display\":\"Secret\",\"resources\":[{\"valueReference\":\"Secret\"}]},\"obs\":[" + obs(PLAIN, "12") + "],"
		        + "\"diagnoses\":[{\"display\":\"Secret\",\"rank\":1,\"diagnosis\":{\"coded\":{\"display\":\"Secret\"}}}],\"encounterProviders\":[{\"display\":\"Provider\"}]}");
		assertFalse(masked, masked.contains("Secret") || masked.contains(TYPE) || masked.contains("\"display\":\"Test"));
		assertTrue(masked, masked.contains("\"editPrivilege\":{\"display\":\"Edit\"}") && masked.contains("Provider") && masked.contains("\"rank\":1"));
	}

	@Test public void whileTheRulesCannotBeUsedValuesAreHiddenAndQuestionsAreNot() throws Exception {
		String masked = mask(inEncounter(obs(PLAIN, "\"Secret\"")), null, SensitiveRules.hideEverything("why"));
		assertFalse(masked, masked.contains("Secret"));
		assertTrue(masked, masked.contains("Test: Hidden: sensitive"));
	}

	@Test public void theDefinitionOfAQuestionIsNotAnAnswer() throws Exception {
		String body = "{\"uuid\":\"o\",\"concept\":{\"uuid\":\"" + PLAIN + "\",\"answers\":[{\"uuid\":\"" + ANSWER + "\"}]}}";
		assertEquals(body, mask(body));
	}

	// --- FHIR -------------------------------------------------------------------------------------

	private static String fhir(String question, String patient, String rest) {
		return "{\"resourceType\":\"Observation\",\"id\":\"o\",\"text\":{\"div\":\"Secret\"},\"status\":\"final\",\"code\":{\"coding\":[{\"code\":\""
		        + question + "\",\"display\":\"Test\"}],\"text\":\"Test\"},\"subject\":{\"reference\":\"Patient/" + patient + "\"}," + rest + "}";
	}

	@Test public void aBundleHidesValuesAndKeepsItsPaging() throws Exception {
		String body = "{\"resourceType\":\"Bundle\",\"total\":40,\"link\":[{\"relation\":\"next\",\"url\":\"http://x?_getpages=1&_getpagesoffset=10\"}],\"entry\":[{\"resource\":"
		        + fhir(QUESTION, "you", "\"valueQuantity\":{\"value\":7,\"unit\":\"Secret\"},\"interpretation\":[{\"text\":\"Secret\"}],\"referenceRange\":[{\"text\":\"Secret\"}],\"extension\":[{\"valueString\":\"Secret\"}],\"component\":[{\"valueString\":\"Secret\"}]") + "}]}";
		JsonNode masked = new ObjectMapper().readTree(mask(body));
		assertFalse(masked.toString(), masked.toString().contains("Secret"));
		assertEquals(40, masked.path("total").asInt());
		assertTrue(masked.path("link").get(0).path("url").asText().contains("_getpages=1"));
		JsonNode observation = masked.path("entry").get(0).path("resource");
		assertEquals("Hidden: sensitive", observation.path("valueString").asText());
		assertEquals("Test", observation.path("code").path("text").asText());
		assertEquals("REDACTED", observation.path("meta").path("security").get(0).path("code").asText());
	}

	@Test public void anotherPatientInTheSameBundleStaysHidden() throws Exception {
		String body = "{\"resourceType\":\"Bundle\",\"entry\":[{\"resource\":" + fhir(QUESTION, "me", "\"valueString\":\"Mine\"") + "},{\"resource\":"
		        + fhir(QUESTION, "you", "\"valueString\":\"Yours\"") + "}]}";
		String masked = mask(body);
		assertTrue(masked, masked.contains("Mine") && !masked.contains("Yours"));
	}

	@Test public void anEncounterAConditionAndAnyListedCodeLoseTheirNames() throws Exception {
		String type = "\"type\":[{\"coding\":[{\"code\":\"" + TYPE + "\",\"display\":\"Secret\"}]}]";
		String code = "\"code\":{\"coding\":[{\"code\":\"" + ANSWER + "\",\"display\":\"Secret\"}],\"text\":\"Secret\"}";
		for (String body : new String[] { "{\"resourceType\":\"Encounter\",\"id\":\"e\"," + type + "}",
		        "{\"resourceType\":\"Condition\",\"id\":\"c\"," + code + ",\"note\":[{\"text\":\"Secret\"}]}",
		        "{\"resourceType\":\"DiagnosticReport\",\"id\":\"d\",\"text\":{\"div\":\"Secret\"}," + code + "}" }) {
			String masked = mask(body);
			assertFalse(masked, masked.contains("Secret") || masked.contains(TYPE) || masked.contains(ANSWER));
			assertTrue(masked, masked.contains("Hidden: sensitive") && masked.contains("REDACTED"));
		}
	}

	// --- the placeholder on its way back ----------------------------------------------------------

	@Test public void thePlaceholderIsFoundHoweverItIsWritten() {
		for (String body : new String[] { "{\"value\":\"hidden-sensitive-value\"}", "{\"comment\":\"x Hidden: sensitive\"}",
		        "{\"value\":\"\\u0048idden: sensitive\"}" }) {
			assertTrue(body, SensitiveValueFilter.carriesPlaceholder(body.getBytes(StandardCharsets.UTF_8)));
		}
		assertFalse(SensitiveValueFilter.carriesPlaceholder("{\"value\":\"hidden\"}".getBytes(StandardCharsets.UTF_8)));
	}
}
