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
import static org.junit.Assert.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.hibernate.SessionFactory;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.CodedOrFreeText;
import org.openmrs.Condition;
import org.openmrs.ConditionClinicalStatus;
import org.openmrs.ConditionVerificationStatus;
import org.openmrs.Diagnosis;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.TestOrder;
import org.openmrs.Visit;
import org.openmrs.api.APIAuthenticationException;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessGuard;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.liberiaemr.moduleaccess.NestedRecords;
import org.openmrs.module.webservices.rest.web.ConversionUtil;
import org.openmrs.module.webservices.rest.web.v1_0.controller.MainResourceController;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.ContextConfiguration;

/**
 * Observations, orders, and diagnoses that a resource of another kind shows through an encounter or a visit. Each
 * shipped role sees there what it may read on its own, and nothing else (LE-702).
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class NestedRecordsTest extends BaseModuleContextSensitiveTest {
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final String[] TYPES = { "anc-initial", "mch-family-planning", "mch-pnc", "vitals", "ward" };
	private static final String RECORDS = "obs:(uuid,value),allObs:(uuid,value),orders:(uuid,display),diagnoses:(uuid,display)";
	private static final String[] REPRESENTATIONS = {
	        "custom:(uuid,encounter:(uuid,encounterDatetime," + RECORDS + "))",
	        "custom:(uuid,encoucustom:nter:(uuid,obcustom:s:(uuid,value),ordcustom:ers:(uuid),diagcustom:noses:(uuid)))",
	        "custom:(uuid,encounter:full)",
	        "custom:(uuid,encounter:(uuid,visit:(uuid,encounters:(uuid," + RECORDS + "))))",
	        "custom:(uuid,encounter:(uuid,visit:(uuid,nonVoidedEncounters:full)))",
	        "custom:(uuid,encounter:(uuid,visit:full))" };
	private static final boolean REST_ASKS = Arrays.stream(ConversionUtil.class.getFields())
	        .anyMatch(field -> "PRIVILEGE_DENIED".equals(field.getName()));
	/** What is stored, by name. */
	private final Map<String, String> observations = new LinkedHashMap<>();
	private final Map<String, String> orders = new LinkedHashMap<>();
	private final Map<String, String> diagnoses = new LinkedHashMap<>();
	/** Records of resources outside the filter's own list, by what they are: a resource and a uuid. */
	private final Map<String, String[]> outside = new LinkedHashMap<>();
	private Patient patient;

	@Before public void records() {
		ModuleAccessInstaller.install();
		ShippedRoles.seedAuthenticated();
		patient = Context.getPatientService().getPatient(8);
		Visit visit = new Visit(patient, Context.getVisitService().getVisitType(1), new Date(System.currentTimeMillis() - 60000));
		visit.setLocation(Context.getLocationService().getLocation(1));
		visit = Context.getVisitService().saveVisit(visit);
		int concept = 0;
		for (String name : TYPES) {
			EncounterType type = new EncounterType("nested " + name, name);
			if (!"ward".equals(name)) { type.setUuid(ContentUuids.get("var.encountertype." + name + ".uuid")); }
			Encounter encounter = new Encounter();
			encounter.setPatient(patient);
			encounter.setEncounterType(Context.getEncounterService().saveEncounterType(type));
			encounter.setEncounterDatetime(new Date());
			encounter.setLocation(Context.getLocationService().getLocation(1));
			encounter.setVisit(visit);
			Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
			obs.setValueNumeric(50.0);
			encounter.addObs(obs);
			Diagnosis diagnosis = new Diagnosis(encounter, new CodedOrFreeText(null, null, "finding " + name),
			        ConditionVerificationStatus.CONFIRMED, 1, patient);
			encounter.setDiagnoses(new HashSet<>(Collections.singleton(diagnosis)));
			encounter = Context.getEncounterService().saveEncounter(encounter);
			visit.addEncounter(encounter);
			observations.put(name, obs.getUuid());
			diagnoses.put(name, diagnosis.getUuid());
			if (concept < 2) { orders.put(name, order(encounter, new int[] { 5497, 5089 }[concept++])); }

			Condition condition = new Condition();
			condition.setPatient(patient);
			condition.setCondition(new CodedOrFreeText(null, null, "problem " + name));
			condition.setClinicalStatus(ConditionClinicalStatus.ACTIVE);
			condition.setEncounter(encounter);
			outside.put("condition of " + name, new String[] { "condition", Context.getConditionService().saveCondition(condition).getUuid() });
			outside.put("diagnosis of " + name, new String[] { "patientdiagnoses", diagnosis.getUuid() });
		}
		outside.put("order", new String[] { "order", orders.get(TYPES[0]) });
		Context.flushSession();
		for (String name : orders.keySet()) {
			sessionFactory().getCurrentSession().refresh(Context.getOrderService().getOrderByUuid(orders.get(name)).getEncounter());
		}
	}

	private static String order(Encounter encounter, int concept) {
		TestOrder order = new TestOrder();
		order.setPatient(encounter.getPatient());
		order.setConcept(Context.getConceptService().getConcept(concept));
		order.setOrderType(Context.getOrderService().getOrderType(2));
		order.setCareSetting(Context.getOrderService().getCareSetting(1));
		order.setOrderer(Context.getProviderService().getProvider(1));
		order.setEncounter(encounter);
		order.setDateActivated(new Date());
		return Context.getOrderService().saveOrder(order, null).getUuid();
	}

	@Test public void eachShippedRoleSeesNestedWhatItReadsOnItsOwn() throws Exception {
		Set<String> shown = new TreeSet<>();
		for (Map.Entry<String, Set<String>> role : ShippedRoles.all().entrySet()) {
			Set<String> privileges = new HashSet<>(role.getValue());
			// Hardly any shipped role reads these two. A site can add either to one.
			privileges.add(PrivilegeConstants.GET_CONDITIONS);
			privileges.add(PrivilegeConstants.GET_PATIENTS);
			ShippedRoles.signIn(role.getKey(), privileges);
			// Outside the matrix it is REST that decides. Before 3.5.0 it did not ask for the privilege of a nested record.
			if (!ModulePrivileges.matrixRole() && !REST_ASKS) { continue; }
			Set<String> expected = readable(true);
			Set<String> allowed = readable(false);
			for (Map.Entry<String, String[]> record : outside.entrySet()) {
				Context.clearSession();
				for (String representation : REPRESENTATIONS) {
					MockHttpServletResponse response = get(record.getValue()[0], record.getValue()[1], representation);
					String label = role.getKey() + ", " + record.getKey() + ", " + representation;
					// The role may not read the record itself.
					if (response.getStatus() != 200) { continue; }
					String whole = response.getContentAsString();
					// The record that was asked for is not nested.
					String body = whole.replaceFirst("\"uuid\":\"" + record.getValue()[1] + "\"", "");
					Set<String> found = present(body);
					shown.addAll(found);
					Set<String> beyond = new TreeSet<>(found);
					beyond.removeAll(allowed);
					assertEquals(label, "[]", beyond.toString());
					// An order is rendered with the records around it for a role with Read Module Orders.
					if (REST_ASKS && representation.contains("encounters:(") && !"order".equals(record.getKey())) {
						assertEquals(label, expected.toString(), found.toString());
					}
				}
			}
		}
		assertEquals("every record was seen by some role", observations.size() + orders.size() + diagnoses.size(), shown.size());
	}

	/** Without this the test above could pass on empty answers. */
	@Test public void aMidwifeSeesTheirModulesAndNotTheOthers() throws Exception {
		Set<String> midwife = new HashSet<>(ShippedRoles.all().get("Midwife"));
		midwife.add(PrivilegeConstants.GET_CONDITIONS);
		midwife.remove("Manage Family Planning");
		midwife.remove("Manage Laboratory");
		ShippedRoles.signIn("Midwife", midwife);
		String[] condition = outside.get("condition of anc-initial");
		assertEquals("[diagnosis anc-initial, diagnosis mch-pnc, diagnosis vitals, diagnosis ward, obs anc-initial, obs mch-pnc, obs vitals, obs ward]",
		    present(get(condition[0], condition[1], REPRESENTATIONS[3]).getContentAsString()).toString());
		String[] planning = outside.get("condition of mch-family-planning");
		String header = get(planning[0], planning[1], REPRESENTATIONS[0]).getContentAsString();
		assertEquals("[]", present(header).toString());
		assertTrue("the encounter itself stays as a reference", header.contains("encounterDatetime"));
	}

	/** A list of a hundred records costs a few queries, not one for each. */
	@Test public void aLongListIsDecidedTogether() throws Exception {
		Encounter encounter = Context.getObsService().getObsByUuid(observations.get("anc-initial")).getEncounter();
		Set<String> uuids = new HashSet<>();
		for (int i = 0; i < 100; i++) {
			Obs obs = new Obs(patient, Context.getConceptService().getConcept(5089), new Date(), encounter.getLocation());
			obs.setValueNumeric(40.0);
			obs.setEncounter(encounter);
			uuids.add(Context.getObsService().saveObs(obs, null).getUuid());
		}
		Context.flushSession();
		ShippedRoles.signIn("Nurse", ShippedRoles.all().get("Nurse"));
		Context.flushSession();
		Context.clearSession();
		ModulePrivileges.current();
		org.hibernate.stat.Statistics statistics = sessionFactory().getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			assertEquals(uuids, new NestedRecords(new ModuleAccessGuard()).observations(uuids));
			assertTrue("statements: " + statistics.getPrepareStatementCount(), statistics.getPrepareStatementCount() < 25);
		}
		finally { statistics.setStatisticsEnabled(false); }
	}

	private interface Read { Object run(); }

	private static boolean reads(Read read) {
		try { return read.run() != null; }
		catch (APIAuthenticationException | ContextAuthenticationException refused) { return false; }
	}

	/**
	 * What the user reads one by one.
	 *
	 * @param rendered only what REST also renders inside another record: it asks for the privilege of the resource
	 */
	private Set<String> readable(boolean rendered) {
		Set<String> found = new TreeSet<>();
		if (rendered && !(Context.hasPrivilege(PrivilegeConstants.GET_ENCOUNTERS) && Context.hasPrivilege(PrivilegeConstants.GET_VISITS))) {
			return found;
		}
		for (String name : TYPES) {
			if (rendered && !reads(() -> encounterOf(name))) { continue; }
			if ((!rendered || Context.hasPrivilege(PrivilegeConstants.GET_OBS))
			        && reads(() -> Context.getObsService().getObsByUuid(observations.get(name)))) { found.add("obs " + name); }
			if ((!rendered || Context.hasPrivilege(PrivilegeConstants.GET_DIAGNOSES))
			        && reads(() -> Context.getDiagnosisService().getDiagnosisByUuid(diagnoses.get(name)))) { found.add("diagnosis " + name); }
			if (orders.containsKey(name) && (!rendered || Context.hasPrivilege(PrivilegeConstants.GET_ORDERS))
			        && reads(() -> Context.getOrderService().getOrderByUuid(orders.get(name)))) { found.add("order " + name); }
		}
		return found;
	}

	private Encounter encounterOf(String name) {
		String uuid = (String) sessionFactory().getCurrentSession()
		        .createQuery("select o.encounter.uuid from org.openmrs.Obs o where o.uuid = :uuid")
		        .setParameter("uuid", observations.get(name)).uniqueResult();
		return Context.getEncounterService().getEncounterByUuid(uuid);
	}

	private Set<String> present(String body) {
		Set<String> found = new TreeSet<>();
		for (Map.Entry<String, String> record : observations.entrySet()) { if (body.contains("\"uuid\":\"" + record.getValue())) { found.add("obs " + record.getKey()); } }
		for (Map.Entry<String, String> record : orders.entrySet()) { if (body.contains("\"uuid\":\"" + record.getValue())) { found.add("order " + record.getKey()); } }
		for (Map.Entry<String, String> record : diagnoses.entrySet()) { if (body.contains("\"uuid\":\"" + record.getValue())) { found.add("diagnosis " + record.getKey()); } }
		return found;
	}

	private static MockHttpServletResponse get(String resource, String uuid, String representation) throws Exception {
		String path = "/rest/v1/" + resource + "/" + uuid;
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(path);
		request.addParameter("v", representation);
		MockHttpServletResponse response = new MockHttpServletResponse();
		MainResourceController rest = Context.getRegisteredComponents(MainResourceController.class).get(0);
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			Object rendered;
			try { rendered = rest.retrieve(resource, uuid, request, response); }
			catch (Exception e) {
				try { rendered = rest.handleException(e, request, response); }
				catch (Exception unexpected) { throw new IllegalStateException(unexpected); }
			}
			res.getOutputStream().write(MAPPER.writeValueAsString(rendered).getBytes(StandardCharsets.UTF_8));
		});
		return response;
	}

	private static SessionFactory sessionFactory() { return Context.getRegisteredComponents(SessionFactory.class).get(0); }
}
