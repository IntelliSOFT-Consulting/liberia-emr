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
import static org.junit.Assert.assertTrue;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessPolicy;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessPolicy.Verdict;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier;

public class ClinicalJsonTest {
	private final ModuleRecordClassifier classifier = new ModuleRecordClassifier();

	@Test public void nurseVisitPayloadDropsALaboratoryEncounterAndKeepsVitals() {
		String lab = ContentUuids.get("var.encountertypes.lab-results.uuid");
		String vitals = ContentUuids.get("var.encountertype.vitals.uuid");
		String body = "{\"encounters\":["
		        + "{\"uuid\":\"lab\",\"encounterType\":{\"uuid\":\"" + lab + "\"},\"obs\":[{\"uuid\":\"hb\",\"display\":\"hemoglobin\"}]},"
		        + "{\"uuid\":\"vitals\",\"encounterType\":{\"uuid\":\"" + vitals + "\"},\"obs\":[{\"uuid\":\"pulse\",\"display\":\"pulse\"}]}"
		        + "]}";
		String filtered = ClinicalJson.filter(body, (kind, uuid, form, type) -> {
			if (!"encounter".equals(kind)) { return true; }
			return ModuleAccessPolicy.read(classifier.assessEncounterIdentity(form, type, type),
			    Collections.singleton("Write Labor and Delivery")) == Verdict.ALLOW;
		});
		assertFalse(filtered.contains("hemoglobin"));
		assertFalse(filtered.contains("\"uuid\":\"lab\""));
		assertTrue(filtered.contains("pulse"));
		assertTrue(filtered.contains("vitals"));
	}

	@Test public void physicianAssistantVisitPayloadKeepsReadableModulesAndDropsTheRest() {
		String pnc = ContentUuids.get("var.form.pnc-national.uuid");
		String immunization = ContentUuids.get("var.form.immunization.uuid");
		String consultation = ContentUuids.get("var.form.opd-consultation.uuid");
		String vitals = ContentUuids.get("var.encountertype.vitals.uuid");
		String type = ContentUuids.get("var.encountertype.consultation.uuid");
		String body = "{\"encounters\":["
		        + "{\"uuid\":\"pnc\",\"form\":{\"uuid\":\"" + pnc + "\"},\"encounterType\":{\"uuid\":\"" + type + "\"},\"obs\":[{\"uuid\":\"pnc-obs\",\"display\":\"pnc-note\"}]},"
		        + "{\"uuid\":\"shot\",\"form\":{\"uuid\":\"" + immunization + "\"},\"encounterType\":{\"uuid\":\"" + type + "\"},\"obs\":[{\"uuid\":\"shot-obs\",\"display\":\"vaccine\"}]},"
		        + "{\"uuid\":\"consult\",\"form\":{\"uuid\":\"" + consultation + "\"},\"encounterType\":{\"uuid\":\"" + type + "\"},\"obs\":[{\"uuid\":\"consult-obs\",\"display\":\"diagnosis\"}]},"
		        + "{\"uuid\":\"vitals\",\"encounterType\":{\"uuid\":\"" + vitals + "\"},\"obs\":[{\"uuid\":\"pulse-obs\",\"display\":\"pulse\"}]}"
		        + "]}";
		final java.util.Set<String> privileges = new HashSet<>(Arrays.asList("Manage General Consultation", "Manage ANC",
		        "Manage Laboratory", "Manage Pharmacy", "Read Labor and Delivery", "Read Immunization"));
		String filtered = ClinicalJson.filter(body, (kind, uuid, form, encounterType) -> {
			if (!"encounter".equals(kind)) { return true; }
			org.openmrs.module.liberiaemr.moduleaccess.ModuleRecordClassifier.Ownership ownership = classifier
			        .assessEncounterIdentity(form, encounterType, encounterType);
			boolean hadGenericRead = false;
			if (!hadGenericRead && (ownership.isUnrelated() || ownership.excluded)) { return false; }
			return ModuleAccessPolicy.read(ownership, privileges) == Verdict.ALLOW;
		});
		assertFalse(filtered.contains("pnc-note"));
		assertFalse(filtered.contains("\"uuid\":\"pnc\""));
		assertFalse(filtered.contains("pulse"));
		assertTrue(filtered.contains("vaccine"));
		assertTrue(filtered.contains("diagnosis"));
	}

	@Test public void fhirOrderBundleDropsTheModuleTheRoleCannotRead() {
		String body = "{\"resourceType\":\"Bundle\",\"entry\":["
		        + "{\"resource\":{\"resourceType\":\"ServiceRequest\",\"id\":\"lab-order\"}},"
		        + "{\"resource\":{\"resourceType\":\"MedicationRequest\",\"id\":\"drug-order\"}},"
		        + "{\"resource\":{\"resourceType\":\"Observation\",\"id\":\"vitals-obs\"}}"
		        + "]}";
		String pharmacist = ClinicalJson.filter(body, (kind, uuid, form, type) -> !"ServiceRequest".equals(kind));
		assertFalse(pharmacist.contains("lab-order"));
		assertTrue(pharmacist.contains("drug-order"));
		assertTrue(pharmacist.contains("vitals-obs"));
		String lab = ClinicalJson.filter(body, (kind, uuid, form, type) -> !"MedicationRequest".equals(kind));
		assertTrue(lab.contains("lab-order"));
		assertFalse(lab.contains("drug-order"));
	}

	@Test public void policyDeniesTheOrdersThoseFhirResourcesWouldLoad() {
		ModuleRecordClassifier classifier = this.classifier;
		org.openmrs.TestOrder test = new org.openmrs.TestOrder();
		test.setOrderType(new org.openmrs.OrderType());
		test.getOrderType().setUuid(org.openmrs.OrderType.TEST_ORDER_TYPE_UUID);
		org.openmrs.DrugOrder drug = new org.openmrs.DrugOrder();
		drug.setOrderType(new org.openmrs.OrderType());
		drug.getOrderType().setUuid(org.openmrs.OrderType.DRUG_ORDER_TYPE_UUID);
		assertTrue(ModuleAccessPolicy.read(classifier.assessOrder(test), ModuleAccess.PHARMACY.writePrivileges()) == Verdict.DENY);
		assertTrue(ModuleAccessPolicy.read(classifier.assessOrder(drug), ModuleAccess.LABORATORY.writePrivileges()) == Verdict.DENY);
		assertTrue(ModuleAccessPolicy.read(classifier.assessOrder(drug), ModuleAccess.PHARMACY.writePrivileges()) == Verdict.ALLOW);
		assertTrue(ModuleAccessPolicy.read(classifier.assessOrder(test), ModuleAccess.LABORATORY.writePrivileges()) == Verdict.ALLOW);
	}

	@Test public void unreadableClinicalContentFailsClosed() {
		String filtered = ClinicalJson.filter("{\"resourceType\":\"Bundle\",\"entry\":[{\"resource\":{\"resourceType\":\"Observation\"",
		    (kind, uuid, form, type) -> true);
		assertFalse(filtered.contains("Observation"));
		assertTrue(filtered.contains("entry"));
		assertEquals("{\"results\":[]}", ClinicalJson.filter("truncated sensitive content", (kind, uuid, form, type) -> true));
	}

	@Test public void fhirXmlCannotPassThroughOnAFilteredClinicalUrl() {
		String xml = "<Observation xmlns=\"http://hl7.org/fhir\"><id value=\"protected-result\"/>"
		        + "<valueString value=\"sensitive content\"/></Observation>";
		assertEquals("{\"results\":[]}", ClinicalJson.filter(xml, (kind, uuid, form, type) -> true));
	}

	@Test public void keeperFailureDropsTheClinicalRecord() {
		String body = "{\"resourceType\":\"Observation\",\"id\":\"protected-result\"}";
		assertFalse(ClinicalJson.filter(body, (kind, uuid, form, type) -> {
			throw new IllegalStateException("lookup failed");
		}).contains("protected-result"));
	}

	@Test public void corruptGzipFailsClosedAndValidGzipStillDecodes() throws Exception {
		java.lang.reflect.Method gunzip = ClinicalResponseFilter.class.getDeclaredMethod("gunzip", byte[].class);
		gunzip.setAccessible(true);
		byte[] plain = "{\"resourceType\":\"Observation\",\"id\":\"protected-result\"}"
		        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
		java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
		try (java.util.zip.GZIPOutputStream zip = new java.util.zip.GZIPOutputStream(out)) { zip.write(plain); }
		byte[] compressed = out.toByteArray();
		org.junit.Assert.assertArrayEquals(plain, (byte[]) gunzip.invoke(null, (Object) compressed));
		byte[] truncated = Arrays.copyOf(compressed, compressed.length - 4);
		assertEquals("{\"results\":[]}", new String((byte[]) gunzip.invoke(null, (Object) truncated),
		    java.nio.charset.StandardCharsets.UTF_8));
	}

	@Test public void filterCoversDirectEncounterAndObsButNotOrdersMetadataOrAppointments() {
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/visit/uuid"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/fhir2/R4/ServiceRequest"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/fhir2/R4/MedicationRequest"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/fhir2/R4/Observation"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/encounter"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/encounter/uuid"));
		for (String servlet : new String[] { "ms/fhir2Servlet", "ms/fhir2R3Servlet", "moduleServlet/fhir2Servlet", "moduleServlet/fhir2R3Servlet" }) {
			assertTrue(servlet, ClinicalResponseFilter.interesting("/openmrs/" + servlet + "/Observation"));
			assertTrue(servlet, NoStoreFilter.covered("/openmrs/" + servlet + "/Observation"));
		}
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ms/legacyui/quickReportServlet"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/encountertype/uuid"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/encounterrole"));
		// REST checks Get Observations while rendering, after the service call (LE-39).
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/obs"));
		assertTrue(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/obs/uuid"));
		// Complex obs bytes are not JSON and must not be buffered and emptied.
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/obs/uuid/value"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/obstree"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/order/uuid"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/appointments/appointment"));
		assertFalse(ClinicalResponseFilter.interesting("/openmrs/ws/rest/v1/patient/uuid"));
	}

	// Direct /encounter payloads: nested records are decided on their own module, as a direct read would be.
	private static final String LAB = "lab-order", DRUG = "drug-order", RESULT = "lab-result", PLAIN = "plain-obs",
	        FP = "fp-obs";

	private String encounter(String typeUuid, String nested) {
		return "{\"results\":[{\"uuid\":\"enc\",\"encounterType\":{\"uuid\":\"" + typeUuid + "\"},"
		        + "\"display\":\"kept-encounter\"," + nested + "}]}";
	}

	private ClinicalJson.Keeper role(String... privileges) {
		java.util.Set<String> held = new java.util.HashSet<>(java.util.Arrays.asList(privileges));
		return (kind, uuid, form, type) -> {
			if ("encounter".equals(kind)) {
				return ModuleAccessPolicy.read(classifier.assessEncounterIdentity(form, type, type), held) == Verdict.ALLOW;
			}
			ModuleAccess module = LAB.equals(uuid) || RESULT.equals(uuid) ? ModuleAccess.LABORATORY
			        : DRUG.equals(uuid) ? ModuleAccess.PHARMACY : FP.equals(uuid) ? ModuleAccess.FAMILY_PLANNING : null;
			return module == null || module.allows(held, ModuleAccess.Access.READ);
		};
	}

	private String consultation() {
		return encounter("unrelated-order-encounter", "\"orders\":[{\"uuid\":\"" + LAB + "\",\"display\":\"malaria-smear\"},"
		        + "{\"uuid\":\"" + DRUG + "\",\"display\":\"amoxicillin\"}],"
		        + "\"obs\":[{\"uuid\":\"" + RESULT + "\",\"display\":\"smear-result\"},{\"uuid\":\"" + PLAIN + "\",\"display\":\"note\"}]");
	}

	@Test public void directEncounterDropsNestedRecordsEachRoleCannotRead() {
		String nurse = ClinicalJson.filter(consultation(), role("Write Labor and Delivery", "Manage Pharmacy"));
		assertFalse(nurse.contains("malaria-smear"));
		assertFalse(nurse.contains("smear-result"));
		assertTrue(nurse.contains("amoxicillin"));
		assertTrue(nurse.contains("note"));
		assertTrue(nurse.contains("kept-encounter"));
		String pharmacist = ClinicalJson.filter(consultation(), role("Manage Pharmacy"));
		assertFalse(pharmacist.contains("malaria-smear"));
		assertTrue(pharmacist.contains("amoxicillin"));
		String technician = ClinicalJson.filter(consultation(), role("Manage Laboratory"));
		assertTrue(technician.contains("malaria-smear"));
		assertTrue(technician.contains("smear-result"));
		assertFalse(technician.contains("amoxicillin"));
	}

	@Test public void physicianAssistantReadsLaborButNotANestedFamilyPlanningRecord() {
		String labor = ContentUuids.get("var.encountertype.labor-delivery.uuid");
		String body = encounter(labor, "\"obs\":[{\"uuid\":\"" + FP + "\",\"display\":\"fp-method\"},"
		        + "{\"uuid\":\"" + PLAIN + "\",\"display\":\"cervix\"}]");
		String assistant = ClinicalJson.filter(body, role("Read Labor and Delivery", "Manage Laboratory", "Manage Pharmacy"));
		assertTrue(assistant.contains("kept-encounter"));
		assertTrue(assistant.contains("cervix"));
		assertFalse(assistant.contains("fp-method"));
	}

	@Test public void vitalsCannotCarryAProtectedOrderOrGroupMember() {
		String vitals = ContentUuids.get("var.encountertype.vitals.uuid");
		String body = encounter(vitals, "\"obs\":[{\"uuid\":\"" + PLAIN + "\",\"display\":\"pulse\","
		        + "\"order\":{\"uuid\":\"" + LAB + "\",\"display\":\"malaria-smear\"},"
		        + "\"groupMembers\":[{\"uuid\":\"" + RESULT + "\",\"display\":\"smear-result\"},"
		        + "{\"uuid\":\"bp\",\"display\":\"blood-pressure\"}]}]");
		String nurse = ClinicalJson.filter(body, role("Write Labor and Delivery", "Manage Pharmacy"));
		assertTrue(nurse.contains("pulse"));
		assertTrue(nurse.contains("blood-pressure"));
		assertFalse(nurse.contains("malaria-smear"));
		assertFalse(nurse.contains("smear-result"));
		assertTrue(ClinicalJson.filter(body, role("Manage Laboratory")).contains("malaria-smear"));
	}

	@Test public void aNestedRecordWithoutUuidCannotBeDecidedAndIsDropped() {
		String body = encounter("unrelated-order-encounter",
		    "\"orders\":[{\"display\":\"malaria-smear\"}],\"obs\":[{\"display\":\"smear-result\",\"value\":4}]");
		String filtered = ClinicalJson.filter(body, (kind, uuid, form, type) -> true);
		assertTrue(filtered.contains("kept-encounter"));
		assertFalse(filtered.contains("malaria-smear"));
		assertFalse(filtered.contains("smear-result"));
	}

	/** Keeps the uuids that start with "shown". */
	private static String nested(String body, boolean references) {
		return new String(ClinicalJson.filterNested(body.getBytes(java.nio.charset.StandardCharsets.UTF_8), (kind, uuids) -> {
			HashSet<String> kept = new HashSet<>();
			for (String uuid : uuids) { if (uuid.startsWith("shown")) { kept.add(uuid); } }
			return kept;
		}, references), java.nio.charset.StandardCharsets.UTF_8);
	}

	@Test public void recordsNestedInAnotherResourceAreDecided() {
		String kept = "{\"uuid\":\"shown\",\"display\":\"a\"}";
		String others = ",{\"uuid\":\"hidden\",\"display\":\"b\"},{\"display\":\"no uuid\"}";
		for (String name : new String[] { "encounters", "nonVoidedEncounters", "adtEncounters", "obs", "allObs", "groupMembers",
		        "relatedObservations", "observations", "visitNotes", "orders", "ordersWithoutOrderGroups", "drugOrders", "diagnoses",
		        "primaryDiagnoses", "previousVersions" }) {
			assertEquals(name, "{\"uuid\":\"hidden\",\"" + name + "\":[" + kept + "]}",
			    nested("{\"uuid\":\"hidden\",\"" + name + "\":[" + kept + others + "]}", true));
		}
		for (String name : new String[] { "obsGroup", "dispositionObsGroup", "previousVersion", "order", "previousOrder", "drugOrder" }) {
			assertEquals(name, "{}", nested("{\"" + name + "\":{\"uuid\":\"hidden\"}}", true));
			assertEquals(name, "{}", nested("{\"" + name + "\":{\"display\":\"no uuid\"}}", true));
			assertEquals(name, "{\"" + name + "\":" + kept + "}", nested("{\"" + name + "\":" + kept + "}", true));
		}
		// Under any name, an object with an encounter type is an encounter. A form has one as well.
		assertEquals("{}", nested("{\"something\":{\"uuid\":\"hidden\",\"encounterType\":{\"uuid\":\"t\"}}}", true));
		String form = "{\"form\":{\"uuid\":\"f\",\"encounterType\":{\"uuid\":\"t\"}},\"sortOrder\":3}";
		assertEquals(form, nested(form, true));
	}

	private static String dated(String body) {
		return new String(ClinicalJson.filterNested(body.getBytes(), new ClinicalJson.NestedRule() {
			@Override
			public java.util.Set<String> readable(ClinicalJson.Nested kind, java.util.Set<String> uuids) { return new HashSet<>(Collections.singleton("shown")); }

			@Override
			public String date(String uuid) { return "hidden".equals(uuid) ? "01/01/2027" : null; }
		}, true));
	}

	@Test public void anEncounterOfAnotherModuleKeepsWhatAPageShowsOfIt() {
		String content = ",\"form\":{\"uuid\":\"f\"},\"encounterType\":{\"uuid\":\"t\",\"display\":\"HIV Visit\"},\"obs\":[{\"uuid\":\"hidden-o\"}]";
		String whole = "{\"uuid\":\"hidden\",\"display\":\"HIV Visit 01/01/2027\",\"encounterDatetime\":\"now\","
		        + "\"location\":{\"uuid\":\"l\",\"display\":\"HIV clinic\",\"tags\":[{\"display\":\"HIV\"}]},"
		        + "\"encounterProviders\":[{\"uuid\":\"ep\",\"display\":\"p: HIV nurse\",\"provider\":{\"uuid\":\"p\",\"display\":\"p\"}}],"
		        + "\"visit\":{\"uuid\":\"v\",\"display\":\"HIV @ clinic\",\"visitType\":{\"display\":\"HIV\"},\"location\":{\"display\":\"HIV clinic\"},"
		        + "\"startDatetime\":\"s\",\"stopDatetime\":null,\"encounters\":[]}" + content + "}";
		String visit = "\"visit\":{\"uuid\":\"v\",\"startDatetime\":\"s\",\"stopDatetime\":null}}";
		String start = "{\"uuid\":\"hidden\",\"display\":\"01/01/2027\",\"encounterDatetime\":\"now\",";
		for (String name : new String[] { "encounter", "latestEncounter", "encounterAssigningToCurrentInpatientLocation", "mostRecentVisitNote" }) {
			assertEquals("{\"" + name + "\":" + start + visit + "}", dated("{\"" + name + "\":" + whole + "}"));
			assertEquals("without Get Encounters", "{}", nested("{\"" + name + "\":" + whole + "}", false));
			String readable = ("{\"" + name + "\":" + whole + "}").replace("hidden", "shown");
			assertEquals(readable, nested(readable, true));
			assertEquals(readable, nested(readable, false));
		}
		// The ward page shows who asked for a bed, and where.
		assertEquals("{\"dispositionEncounter\":" + start + "\"location\":{\"uuid\":\"l\",\"display\":\"HIV clinic\"},"
		        + "\"encounterProviders\":[{\"provider\":{\"uuid\":\"p\",\"display\":\"p\"}}]," + visit + "}",
		    dated("{\"dispositionEncounter\":" + whole + "}"));
		String time = "{\"encounterAssigningToCurrentInpatientLocation\":{\"encounterDatetime\":\"now\"}}";
		assertEquals(time, nested(time, true));
	}

	@Test public void everyEncounterThatEmrapiNamesIsRecognized() {
		for (String name : new String[] { "admissionEncounter", "checkInEncounter", "dispositionEncounter", "earliestCheckInEncounter",
		        "earliestEncounter", "encounterAssigningToCurrentInpatientLocation", "firstAdmissionOrTransferEncounter", "firstEncounter",
		        "lastEncounter", "latestAdmissionOrTransferEncounter", "latestAdtEncounter", "latestEncounter", "mostRecentCheckInEncounter",
		        "mostRecentEncounter", "mostRecentVisitNote", "oldestEncounter" }) {
			assertEquals(name, "{\"" + name + "\":{\"uuid\":\"hidden\"}}", nested("{\"" + name + "\":{\"uuid\":\"hidden\",\"form\":{\"uuid\":\"f\"}}}", true));
		}
		for (String name : new String[] { "admissionAndTransferEncounters", "adtEncounters", "allEncounters", "sortedEncounters" }) {
			assertEquals(name, "{\"" + name + "\":[]}", nested("{\"" + name + "\":[{\"uuid\":\"hidden\"}]}", true));
		}
		String others = "{\"encounterRole\":{\"uuid\":\"r\",\"name\":\"n\"},\"admissionEncounterType\":{\"uuid\":\"t\",\"name\":\"n\"}}";
		assertEquals(others, nested(others, true));
	}

	@Test public void aFormIsNotAnEncounterUnderAnyName() {
		for (String name : new String[] { "form", "admissionForm", "transferForm", "dischargeForm" }) {
			String settings = "{\"" + name + "\":{\"uuid\":\"f\",\"encounterType\":{\"uuid\":\"t\"}}}";
			assertEquals(settings, nested(settings, true));
			assertEquals(settings, nested(settings, false));
		}
	}

	@Test public void aReferenceWithoutANameIsNotLookedUp() {
		String orders = "{\"results\":[{\"uuid\":\"o\",\"encounter\":{\"uuid\":\"hidden\",\"encounterDatetime\":\"now\"}}]}";
		assertEquals(orders, new String(ClinicalJson.filterNested(orders.getBytes(), (kind, uuids) -> { throw new IllegalStateException(); }, true)));
	}

	@Test public void whatBeginsLikeTextIsToldFromText() throws Exception {
		for (String charset : new String[] { "UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE", "UTF-32BE", "UTF-32LE" }) {
			for (String text : new String[] { "{\"obs\":[{\"uuid\":\"hidden\"}]}", " [{\"obs\":1}]", "<list><obs/></list>", "\n<?xml version=\"1.0\"?><obs/>" }) {
				byte[] body = text.getBytes(charset);
				assertEquals(charset, Boolean.TRUE, ClinicalJson.startsText(body));
				assertTrue(charset + text, ClinicalJson.mayNest(body));
				assertTrue(charset + text, ClinicalJson.document(body));
			}
			assertEquals(charset, "{\"obs\":[]}", new String(ClinicalJson.filterNested("{\"obs\":[{\"uuid\":\"hidden\"}]}".getBytes(charset),
			    (kind, uuids) -> new HashSet<>(), true)));
		}
		assertTrue(ClinicalJson.mayNest(new byte[] { (byte) 0xef, (byte) 0xbb, (byte) 0xbf, '{', '"', 'o', 'b', 's', '"', '}' }));
		for (int first : new int[] { 0xef, 0xf0, 0xfe, 0xff, 0x89, '%', 'P' }) {
			byte[] file = { (byte) first, (byte) 0xd8, (byte) 0xff, 'o', 'b', 's' };
			assertEquals(Boolean.FALSE, ClinicalJson.startsText(file));
			assertFalse(ClinicalJson.mayNest(file));
		}
		assertFalse(ClinicalJson.document(new byte[] { '{', 7, 'o', 'b', 's' }));
		assertFalse(ClinicalJson.document(new byte[] { '<', 7, 'o', 'b', 's' }));
	}

	@Test public void oneAnswerIsOneDocument() {
		String visible = "{\"encounters\":[]}";
		String next = "{\"encounters\":[{\"uuid\":\"hidden\"}]}";
		for (String body : new String[] { visible + next, visible + "\n" + next, visible + "x", "[] []" }) {
			assertTrue(body, ClinicalJson.document(body.getBytes()));
			assertEquals("{\"results\":[]}", nested(body, true));
			assertEquals("{\"results\":[]}", ClinicalJson.filter(body, (kind, uuid, form, type) -> true));
			assertEquals("{\"results\":[]}", new String(ClinicalJson.filterViews(body.getBytes(), new HashSet<>(),
			    uuids -> new java.util.HashMap<>(), false, true)));
		}
		assertEquals(visible + " \n", nested(visible + " \n", true));
	}

	@Test public void nestedRecordsFailClosed() {
		assertEquals("{\"results\":[]}", nested("<list><obs/></list>", true));
		assertEquals("{\"results\":[]}", nested("{\"obs\":[", true));
		assertEquals("{\"results\":[]}", new String(ClinicalJson.filterNested("{\"obs\":[{\"uuid\":\"shown\"}]}".getBytes(),
		    (kind, uuids) -> { throw new IllegalStateException("lookup failed"); }, true)));
		assertTrue(ClinicalJson.mayNest("<list><obs/></list>".getBytes()));
		assertFalse(ClinicalJson.mayNest("%PDF-1.4 order".getBytes()));
		assertFalse(ClinicalJson.mayNest("{\"uuid\":\"u\",\"display\":\"Anna\"}".getBytes()));
	}

	@Test public void fhirConditionIsDecided() {
		String body = "{\"resourceType\":\"Bundle\",\"entry\":[{\"resource\":{\"resourceType\":\"Condition\",\"id\":\"opd\"}},"
		        + "{\"resource\":{\"resourceType\":\"Condition\",\"id\":\"anc\"}}]}";
		String filtered = ClinicalJson.filter(body, (kind, uuid, form, type) -> "Condition".equals(kind) && "anc".equals(uuid));
		assertTrue(filtered.contains("\"anc\""));
		assertFalse(filtered.contains("\"opd\""));
	}

	@Test public void diagnosisPathsAndRepresentationsAreRecognized() {
		assertTrue(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/patientdiagnoses"));
		assertTrue(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/patientdiagnoses/uuid"));
		assertTrue(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/emrapi/patientdiagnoses"));
		assertTrue(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/emrapi/patientuniquediagnoses"));
		assertTrue(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/emrapi/patient/uuid/visit"));
		assertFalse(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/patient/uuid"));
		assertFalse(ClinicalResponseFilter.isDiagnosis("/openmrs/ws/rest/v1/emrapi/locationThatSupportsVisits"));
	}

	@Test public void aRepresentationIsSearchedAsRestReadsIt() {
		assertEquals("(uuid,allergies:(uuid))", ClinicalResponseFilter.asRestReads("custom:(uuid,allercustom:gies:(uuid))"));
		assertEquals("once, in this case only", "(acustom:b,Custom:c)", ClinicalResponseFilter.asRestReads("custom:(acuscustom:tom:b,Custom:c)"));
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws/rest/v1/patient/uuid");
		request.addParameter("v", "custom:(uuid)");
		assertFalse(ClinicalResponseFilter.namesAllergies(request));
		// REST reads the first. Each is searched.
		request.addParameter("v", "custom:(allergyStacustom:tus)");
		assertTrue(ClinicalResponseFilter.namesAllergies(request));
		assertFalse(ClinicalResponseFilter.namesAPath(request));
		request.addParameter("v", "custom:(custom:visit[0]custom:.uuid)");
		assertTrue(ClinicalResponseFilter.namesAPath(request));
	}

	@Test public void unrelatedRestJsonIsUnchanged() {
		String body = "{\"results\":[{\"uuid\":\"t\",\"display\":\"Consultation\",\"retired\":false}]}";
		assertTrue(ClinicalJson.filter(body, (kind, uuid, form, type) -> false).contains("Consultation"));
	}

	// The encounter type's view privilege. "lim*" belongs to a type the caller may not view, "open*" to one they may.
	private static String views(String body, boolean decided) { return views(body, decided, false); }

	private static String views(String body, boolean decided, boolean counted) {
		return new String(ClinicalJson.filterViews(body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
		    Collections.singleton("refused-type"), uuids -> {
			    java.util.Map<String, Boolean> viewable = new java.util.HashMap<>();
			    for (String uuid : uuids) {
				    if (uuid.startsWith("lim-") || uuid.startsWith("open-")) { viewable.put(uuid, uuid.startsWith("open-")); }
			    }
			    return viewable;
		    }, decided, counted), java.nio.charset.StandardCharsets.UTF_8);
	}

	@Test public void viewPrivilegeAppliesToEachRecordOfAVisit() {
		String kept = "{\"uuid\":\"open-e\",\"display\":\"Open\",\"obs\":[{\"uuid\":\"open-o\",\"groupMembers\":[{\"value\":4}]}]}";
		String visit = "{\"uuid\":\"v\",\"encounters\":[%s" + kept + "]}";
		String limited = "{\"uuid\":\"lim-e\",\"display\":\"Limited\"},";
		assertEquals(String.format(visit, ""), views(String.format(visit, limited), false));
		assertEquals("{\"visitNotes\":[],\"diagnoses\":[{\"uuid\":\"open-d\"}]}", views(
		    "{\"visitNotes\":[{\"uuid\":\"lim-o\"}],\"diagnoses\":[{\"uuid\":\"lim-d\"},{\"uuid\":\"open-d\"}]}", false));
		assertEquals("[]", views("[{\"encounterUuid\":\"lim-e\",\"observations\":[{\"value\":4}]}]", false));
	}

	@Test public void viewPrivilegeLeavesOutTheEncounterOfAnOrderAndKeepsTheOrder() {
		assertEquals("{\"uuid\":\"ord\",\"display\":\"Test\"}",
		    views("{\"uuid\":\"ord\",\"encounter\":{\"uuid\":\"lim-e\",\"display\":\"Limited\"},\"display\":\"Test\"}", false));
	}

	@Test public void viewPrivilegeReturnsTheSameBodyWhenNothingIsLeftOut() {
		String body = "{ \"results\" : [ {\"uuid\":\"open-e\", \"form\":{\"uuid\":\"f\",\"encounterType\":{\"uuid\":\"refused-type\"}}} ] }";
		assertEquals(body, views(body, false));
		assertEquals("", views("", false));
	}

	@Test public void viewPrivilegeDecidesARecordWithoutAUuidFromWhatSurroundsIt() {
		assertEquals("{\"encounters\":[]}", views("{\"encounters\":[{\"display\":\"Limited\"}]}", true));
		assertEquals("{\"encounters\":[{\"encounterType\":{\"uuid\":\"open-type\"}}]}", views(
		    "{\"encounters\":[{\"encounterType\":{\"uuid\":\"refused-type\"}},{\"encounterType\":{\"uuid\":\"open-type\"}}]}", false));
		String results = "{\"results\":[{\"obs\":[{\"value\":4}],\"encounter\":{\"display\":\"Open\"}}]}";
		assertEquals(results, views(results, true));
		assertEquals("{\"results\":[{\"obs\":[]}]}", views(results, false));
		assertEquals("{\"uuid\":\"open-o\",\"order\":{\"uuid\":\"ord\"}}",
		    views("{\"uuid\":\"open-o\",\"order\":{\"uuid\":\"ord\",\"encounter\":{\"display\":\"Limited\"}}}", true));
	}

	@Test public void viewPrivilegeAppliesToAFhirBundleItsReferencesAndItsTotal() {
		String body = "{\"resourceType\":\"Bundle\",\"total\":%d,\"entry\":[%s{\"fullUrl\":\"o\",\"resource\":"
		        + "{\"resourceType\":\"Observation\",\"id\":\"open-o\",\"encounter\":{\"reference\":\"Encounter/open-e\"}}},"
		        + "{\"fullUrl\":\"m\",\"resource\":{\"resourceType\":\"MedicationRequest\",\"id\":\"ord\"%s}}]}";
		String limited = "{\"fullUrl\":\"x\",\"resource\":{\"resourceType\":\"Observation\",\"id\":\"lim-o\"}},"
		        + "{\"fullUrl\":\"r\",\"resource\":{\"resourceType\":\"DiagnosticReport\",\"id\":\"rep\",\"encounter\":"
		        + "{\"reference\":\"Encounter/lim-e/_history/1\"}}},";
		assertEquals(String.format(body, 2, "", ""), views(
		    String.format(body, 4, limited, ",\"encounter\":{\"reference\":\"Encounter/lim-e\"}"), false));
		// The query counted what may be read, and an entry that was only included is not in the total.
		assertEquals(String.format(body, 2, "", ""), views(String.format(body, 2, limited, ""), false, true));
	}

	@Test public void viewPrivilegeLeavesOutAReportWithAResultOfAnotherEncounterType() {
		String report = "{\"resourceType\":\"DiagnosticReport\",\"id\":\"rep\",\"result\":[{\"reference\":\"Observation/open-o\"},"
		        + "{\"reference\":\"Observation/%s\"}]}";
		assertEquals("{}", views(String.format(report, "lim-o"), false));
		assertEquals(String.format(report, "open-p"), views(String.format(report, "open-p"), false));
	}

	@Test public void aBundleEntryGoesWithItsResource() {
		String body = "{\"resourceType\":\"Bundle\",\"entry\":[{\"fullUrl\":\"a\",\"resource\":{\"resourceType\":\"%s\",\"id\":\"a\"}},"
		        + "{\"fullUrl\":\"b\",\"resource\":{\"resourceType\":\"Patient\",\"id\":\"b\"}}]}";
		// ProcedureRequest is the name of a ServiceRequest in FHIR R3.
		for (String kind : new String[] { "Encounter", "ServiceRequest", "ProcedureRequest", "DiagnosticReport" }) {
			assertEquals("{\"resourceType\":\"Bundle\",\"entry\":[{\"fullUrl\":\"b\",\"resource\":{\"resourceType\":\"Patient\",\"id\":\"b\"}}]}",
			    ClinicalJson.filter(String.format(body, kind), (type, uuid, form, encounterType) -> !kind.equals(type)));
		}
	}

	@Test public void viewPrivilegeFailsClosedOnWhatItCannotRead() {
		assertEquals("{\"results\":[]}", views("<visit><encounters/></visit>", false));
		assertEquals("{\"results\":[]}", views("{\"encounters\":[{\"uuid\":", false));
		assertEquals("%PDF-1.4 content", views("%PDF-1.4 content", false));
		assertEquals("{\"results\":[]}", new String(ClinicalJson.filterViews("{\"uuid\":\"open-e\"}".getBytes(),
		    Collections.singleton("refused-type"), uuids -> { throw new IllegalStateException("lookup failed"); }, false, false)));
	}

	@Test public void everyResourceThatCanHoldARecordIsRecognized() {
		for (String path : new String[] { "order", "order/uuid", "ordergroup", "medicationdispense", "queue-entry", "condition/uuid",
		        "queue/uuid/entry", "emrapi/patient/uuid/visit", "emrapi/encounter/uuid", "emrapi/inpatient/request", "patient",
		        "form/a/b/c/emrapi/inpatient/request", "session/emrapi/encounter/uuid", "obstree/emrapi/patient/uuid/visit", "FORM/a/EmrApi/encounter",
		        "attachment/emrapi/inpatient/admission", "liberiaemr/emrapi/inpatient/request", "programenrollment", "bedPatientAssignment", "billing/bill", "aResourceOfANewModule" }) {
			assertTrue(path, ClinicalResponseFilter.nests("/openmrs/ws/rest/v1/" + path));
		}
		for (String path : new String[] { "ordertype", "orderset", "obstree", "attachment/uuid/bytes", "obs/uuid/value", "form/uuid", "location", "session" }) {
			assertFalse(path, ClinicalResponseFilter.nests("/openmrs/ws/rest/v1/" + path));
		}
	}

	/** A custom representation can name any getter. A new one that leads to these records has to be decided too. */
	@Test public void everyNameUnderWhichRestCanNestAnEncounterOrObservationIsDecided() {
		for (Class<?> type : new Class<?>[] { org.openmrs.Visit.class, org.openmrs.Encounter.class, org.openmrs.Obs.class,
		        org.openmrs.Order.class, org.openmrs.Diagnosis.class }) {
			for (java.lang.reflect.Method method : type.getMethods()) {
				if (method.getParameterTypes().length > 0 || !method.getName().startsWith("get")) { continue; }
				String name = java.beans.Introspector.decapitalize(method.getName().substring(3));
				String returned = method.getGenericReturnType().getTypeName();
				if (returned.matches(".*\\borg\\.openmrs\\.Encounter(?![\\w$]).*")) {
					assertTrue(type + " " + name, "encounter".equals(name) || ClinicalJson.ENCOUNTER_LISTS.contains(name));
				}
				if (returned.matches(".*\\borg\\.openmrs\\.Order(?![\\w$]).*")) {
					assertTrue(type + " " + name, ClinicalJson.ORDERS.contains(name));
				}
				if (returned.matches(".*\\borg\\.openmrs\\.Obs(?![\\w$]).*")) {
					assertTrue(type + " " + name, ClinicalJson.OBSERVATIONS.contains(name));
				}
			}
		}
	}

	@Test public void otherNamesForTheSameRecordsAreDecidedAsWell() {
		ClinicalJson.Keeper keeper = (kind, uuid, form, type) -> uuid != null && !uuid.startsWith("hidden");
		String kept = "{\"uuid\":\"shown\",\"display\":\"a\"}";
		String hidden = "{\"uuid\":\"hidden\",\"display\":\"b\"}";
		String unnamed = "{\"display\":\"c\"}";
		for (String name : new String[] { "encounters", "nonVoidedEncounters", "obs", "allObs", "groupMembers", "relatedObservations",
		        "orders", "ordersWithoutOrderGroups", "visitNotes" }) {
			assertEquals(name, "{\"" + name + "\":[" + kept + "]}",
			    ClinicalJson.filter("{\"" + name + "\":[" + kept + "," + hidden + "," + unnamed + "]}", keeper));
		}
		for (String name : new String[] { "encounter", "obsGroup", "previousVersion", "previousOrder", "dispositionObsGroup" }) {
			assertEquals(name, "{}", ClinicalJson.filter("{\"" + name + "\":" + hidden + "}", keeper));
			assertEquals(name, "{\"" + name + "\":" + kept + "}", ClinicalJson.filter("{\"" + name + "\":" + kept + "}", keeper));
		}
	}

	@Test public void aNameThatIsAPathThroughARecordIsLeftOut() {
		ClinicalJson.Keeper everything = (kind, uuid, form, type) -> true;
		for (String name : new String[] { "nonVoidedEncounters[0].diagnoses", "nonVoidedEncounters[1].encounterType.name",
		        "visit.encounters", "order.encounter", "encounters[0]", "obsGroup.valueText", "previousVersion.valueNumeric" }) {
			String body = "{\"uuid\":\"v\",\"" + name + "\":[{\"display\":\"a\"}]}";
			assertEquals(name, "{\"uuid\":\"v\"}", ClinicalJson.filter(body, everything));
			assertEquals(name, "{\"uuid\":\"v\"}", nested(body, true));
			assertEquals(name, "{\"uuid\":\"v\"}", new String(ClinicalJson.filterViews(body.getBytes(),
			    Collections.singleton("t"), uuids -> Collections.<String, Boolean> emptyMap(), true, false)));
		}
		String settings = "{\"concept.weight\":1,\"emr.admissionEncounterType\":\"a\",\"display\":\"b\"}";
		assertEquals(settings, ClinicalJson.filter(settings, everything));
	}

	@Test public void aDiagnosticReportIsDecided() {
		String body = "{\"resourceType\":\"Bundle\",\"entry\":[{\"resource\":{\"resourceType\":\"DiagnosticReport\",\"id\":\"r\"}}]}";
		assertFalse(ClinicalJson.filter(body, (kind, uuid, form, type) -> !"DiagnosticReport".equals(kind)).contains("DiagnosticReport"));
		assertEquals(body, ClinicalJson.filter(body, (kind, uuid, form, type) -> true));
	}
}
