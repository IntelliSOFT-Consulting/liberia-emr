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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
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
import javax.servlet.http.HttpServletResponse;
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
	private static final String PLANNING = "{\"additionalObs\":[{\"uuid\":\"seen\"}]}";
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
						// The short form of an encounter that the role may not read has nothing of its visit but the dates.
						String type = record.getKey().substring(record.getKey().indexOf(" of ") + 4);
						boolean read = expected.contains("obs " + type) || expected.contains("diagnosis " + type);
						assertEquals(label, read ? expected.toString() : "[]", found.toString());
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

	private interface Answer { void write(HttpServletResponse response) throws Exception; }

	/** What the server would answer at this address, through the filter. */
	private static MockHttpServletResponse answer(String address, String written, Answer answer) throws Exception {
		return answer("GET", address, written, answer);
	}

	private static MockHttpServletResponse answer(String method, String address, String written, Answer answer) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(method, "/openmrs/ws/rest/v1/" + written);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/rest/v1/" + address);
		MockHttpServletResponse response = new MockHttpServletResponse();
		new ClinicalResponseFilter().doFilter(request, response, (req, res) -> {
			try { answer.write((HttpServletResponse) res); }
			catch (Exception e) { throw new IllegalStateException(e); }
		});
		return response;
	}

	private void midwifeWithoutPlanning() throws Exception {
		Set<String> midwife = new HashSet<>(ShippedRoles.all().get("Midwife"));
		midwife.remove("Manage Family Planning");
		ShippedRoles.signIn("Midwife", midwife);
	}

	/** One observation that the midwife may read, and one that they may not. */
	private String planning() { return PLANNING.replace("]", ",{\"uuid\":\"" + observations.get("mch-family-planning") + "\"}]").replace("seen", observations.get("vitals")); }

	private String decided() { return PLANNING.replace("seen", observations.get("vitals")); }

	/** Emrapi answers below the name of any other resource. */
	@Test public void emrapiIsDecidedBelowAnyOtherName() throws Exception {
		midwifeWithoutPlanning();
		for (String prefix : new String[] { "", "form/a/b/c/", "session/", "location/x/", "liberiaemr/", "obstree/", "encounter/x/", "visit/", "obs/",
		        "attachment/x/" }) {
			for (String address : new String[] { "emrapi/inpatient/request", "emrapi/inpatient/admission", "emrapi/patient/uuid/visit" }) {
				// As it was written: an encoded letter, a path parameter, an empty step. The container has read each of them.
				for (String written : new String[] { address, address.replace("emrapi", "%65mrapi"), address.replace("emrapi", "emrapi;a=b"),
				        address.replace("emrapi/", "emrapi//") }) {
					String body = answer(prefix + address, prefix + written, res -> res.getOutputStream().write(planning().getBytes())).getContentAsString();
					assertEquals(prefix + written, decided(), body);
				}
			}
		}
	}

	/** A JPEG holds any bytes, the word obs among them. */
	@Test public void aFileIsSentAsItIsAndWhileItIsWritten() throws Exception {
		midwifeWithoutPlanning();
		byte[] jpeg = new byte[4000];
		new java.util.Random(7).nextBytes(jpeg);
		System.arraycopy(new byte[] { (byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0 }, 0, jpeg, 0, 4);
		System.arraycopy("obs order encounter".getBytes(), 0, jpeg, 100, 19);
		for (String address : new String[] { "personimage/uuid", "obs/uuid/value", "attachment/uuid/bytes", "billing/receipt" }) {
			MockHttpServletResponse response = answer(address, address, res -> {
				res.setContentType("image/jpeg");
				res.setContentLength(jpeg.length);
				res.getOutputStream().write(jpeg, 0, 1);
				res.getOutputStream().write(jpeg, 1, 1999);
				res.flushBuffer();
				// The caller has the first part already, so it is not held here.
				assertTrue(address, res.isCommitted());
				res.getOutputStream().write(jpeg, 2000, 2000);
			});
			assertArrayEquals(address, jpeg, response.getContentAsByteArray());
			assertEquals(address, jpeg.length, response.getContentLength());
			assertEquals("image/jpeg", response.getContentType());
		}
		java.util.Random random = new java.util.Random(11);
		for (int first = 0; first < 256; first++) {
			byte[] file = new byte[600];
			random.nextBytes(file);
			file[0] = (byte) first;
			System.arraycopy("obs".getBytes(), 0, file, 300, 3);
			for (String type : new String[] { "image/png", "application/pdf", "application/force-download" }) {
				assertArrayEquals(type + " " + first, file, answer("personimage/uuid", "personimage/uuid", res -> {
					res.setContentType(type);
					res.getOutputStream().write(file);
				}).getContentAsByteArray());
			}
		}
	}

	/** Neither a content type that is wrong, nor none, nor another charset lets a record through. */
	@Test public void recordsAreDecidedWhateverTheContentTypeSays() throws Exception {
		midwifeWithoutPlanning();
		String hidden = observations.get("mch-family-planning");
		for (String type : new String[] { null, "application/json", "text/plain", "image/jpeg", "application/pdf", "application/octet-stream", "text/csv" }) {
			for (String charset : new String[] { "UTF-8", "UTF-16", "UTF-16BE", "UTF-16LE", "UTF-32BE" }) {
				for (String start : new String[] { "", " \n" }) {
					MockHttpServletResponse response = answer("condition/uuid", "condition/uuid", res -> {
						if (type != null) { res.setContentType(type); }
						for (byte b : (start + planning()).getBytes(charset)) { res.getOutputStream().write(b); }
					});
					String label = type + " " + charset;
					assertEquals(label, decided(), new String(response.getContentAsByteArray(), StandardCharsets.UTF_8));
				}
				MockHttpServletResponse xml = answer("condition/uuid", "condition/uuid", res -> {
					if (type != null) { res.setContentType(type); }
					res.getOutputStream().write(("<encounter><obs>" + hidden + "</obs></encounter>").getBytes(charset));
				});
				assertEquals("{\"results\":[]}", new String(xml.getContentAsByteArray(), StandardCharsets.UTF_8));
			}
			MockHttpServletResponse zipped = answer("condition/uuid", "condition/uuid", res -> {
				if (type != null) { res.setContentType(type); }
				res.getOutputStream().write(ClinicalResponseFilter.gzip(planning().getBytes()));
			});
			assertEquals(decided(), new String(ClinicalResponseFilter.gunzip(zipped.getContentAsByteArray())));
			MockHttpServletResponse text = answer("condition/uuid", "condition/uuid", res -> {
				if (type != null) { res.setContentType(type); }
				res.getWriter().print(planning());
			});
			assertEquals(decided(), text.getContentAsString());
		}
	}

	/** An answer is one document. What follows it was not decided, so nothing of the answer is sent. */
	@Test public void whatFollowsADocumentIsNotSent() throws Exception {
		midwifeWithoutPlanning();
		for (String type : new String[] { null, "application/json", "image/jpeg", "application/octet-stream" }) {
			for (String first : new String[] { "{}", "[]", decided(), planning() }) {
				for (String next : new String[] { planning(), " \n" + planning(), "," + planning(), "\u0007obs", "}" }) {
					if ((first + next).indexOf("bs") < 0) { continue; }
					MockHttpServletResponse response = answer("condition/uuid", "condition/uuid", res -> {
						if (type != null) { res.setContentType(type); }
						res.getOutputStream().write((first + next).getBytes(StandardCharsets.UTF_8));
					});
					assertEquals(type + " " + first + next, "{\"results\":[]}", response.getContentAsString());
				}
			}
			assertEquals(decided() + " \n", answer("condition/uuid", "condition/uuid", res -> {
				if (type != null) { res.setContentType(type); }
				res.getOutputStream().write((decided() + " \n").getBytes(StandardCharsets.UTF_8));
			}).getContentAsString());
		}
	}

	/** A handler that starts a file, fails, and starts again answers with what it wrote last. */
	@Test public void anAnswerThatStartsAgainIsDecidedAgain() throws Exception {
		midwifeWithoutPlanning();
		byte[] jpeg = { (byte) 0xff, (byte) 0xd8, (byte) 0xff, (byte) 0xe0, 1, 2, 3 };
		for (boolean all : new boolean[] { true, false }) {
			for (boolean text : new boolean[] { true, false }) {
				MockHttpServletResponse response = answer("personimage/uuid", "personimage/uuid", res -> {
					res.setContentType("image/jpeg");
					res.setContentLength(jpeg.length);
					res.getOutputStream().write(jpeg);
					if (all) { res.reset(); }
					else { res.resetBuffer(); }
					if (text) { res.getWriter().print(planning()); }
					else { res.getOutputStream().write(planning().getBytes()); }
				});
				assertEquals(all + " " + text, decided(), response.getContentAsString());
				assertEquals(decided().length(), response.getContentLength());
			}
			// Text that was held is dropped, also when the writer had not passed it on yet. The writer stays usable.
			for (String address : new String[] { "condition/uuid", "visit/uuid" }) {
				String kept = answer(address, address, res -> {
					java.io.PrintWriter writer = res.getWriter();
					writer.print("{\"first\":1}");
					if (all) { res.reset(); }
					else { res.resetBuffer(); }
					writer.print("{\"second\":2}");
				}).getContentAsString();
				assertEquals(address, "{\"second\":2}", kept);
			}
			// And a file after an answer that was held is a file.
			assertArrayEquals(jpeg, answer("personimage/uuid", "personimage/uuid", res -> {
				res.getOutputStream().write("{\"obs\":".getBytes());
				if (all) { res.reset(); }
				else { res.resetBuffer(); }
				res.setContentType("image/jpeg");
				res.getOutputStream().write(jpeg);
				res.flushBuffer();
				assertTrue(res.isCommitted());
			}).getContentAsByteArray());
			// The caller has the first part, so there is no starting again.
			assertArrayEquals(jpeg, answer("personimage/uuid", "personimage/uuid", res -> {
				res.setContentType("image/jpeg");
				res.getOutputStream().write(jpeg, 0, 4);
				res.flushBuffer();
				try {
					if (all) { res.reset(); }
					else { res.resetBuffer(); }
					fail("the response is committed");
				}
				catch (IllegalStateException expected) { }
				res.getOutputStream().write(jpeg, 4, 3);
			}).getContentAsByteArray());
		}
	}

	/** Blanks before a byte order mark do not hide what follows it. */
	@Test public void aByteOrderMarkAfterABlankIsSeen() throws Exception {
		midwifeWithoutPlanning();
		for (String type : new String[] { null, "application/json", "application/octet-stream" }) {
			for (String charset : new String[] { "UTF-8", "UTF-16BE", "UTF-16LE" }) {
				for (String blanks : new String[] { " ", "\n", "     " }) {
					MockHttpServletResponse response = answer("condition/uuid", "condition/uuid", res -> {
						if (type != null) { res.setContentType(type); }
						res.getOutputStream().write(blanks.getBytes(StandardCharsets.US_ASCII));
						res.getOutputStream().write(("\ufeff" + planning()).getBytes(charset));
					});
					assertEquals(type + " " + charset + blanks.length(), "{\"results\":[]}",
					    new String(response.getContentAsByteArray(), StandardCharsets.UTF_8));
				}
			}
		}
	}

	/** A drawing is a file when its root element says so as well. Any other XML or HTML with such a word is not sent. */
	@Test public void aDrawingIsSentAsItIs() throws Exception {
		midwifeWithoutPlanning();
		String svg = "<svg xmlns=\"http://www.w3.org/2000/svg\"><path style=\"border:0\"/></svg>";
		String type = "<!DOCTYPE svg PUBLIC \"-//W3C//DTD SVG 1.1//EN\" \"http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd\">";
		for (String drawing : new String[] { svg, "<?xml version=\"1.0\"?>\n<!-- a border -->\n" + type + svg + "\n" }) {
			for (String name : new String[] { "image/svg+xml", "image/svg+xml;charset=UTF-8" }) { assertEquals(drawing, drawing(name, drawing)); }
			assertEquals("{\"results\":[]}", drawing("application/xml", drawing));
			assertEquals("{\"results\":[]}", drawing(null, drawing));
		}
		for (String other : new String[] { "<encounter><obs/></encounter>", "<svg><obs/></svg>", svg + planning(), svg + svg, svg.replace("</svg>", ""),
		        "<list>" + svg + "<obs/></list>", "<html><body style=\"border:0\"/></html>", planning().replace("}]}", "}]} ") + svg }) {
			assertEquals(other, "{\"results\":[]}", drawing("image/svg+xml", other));
		}
		assertEquals("{\"results\":[]}", drawing("text/html", "<html><body style=\"border:0\"/></html>"));
	}

	private static String drawing(String type, String body) throws Exception {
		return answer("personimage/uuid", "personimage/uuid", res -> {
			if (type != null) { res.setContentType(type); }
			res.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
		}).getContentAsString();
	}

	/** HEAD has no body, so the length is the one that the handler gave. That of an answer with records is not told. */
	@Test public void headTellsTheLengthOfAFile() throws Exception {
		midwifeWithoutPlanning();
		assertEquals("4000", head("image/jpeg", res -> res.setContentLength(4000)).getHeader("Content-Length"));
		assertEquals("4000", head("image/jpeg", res -> res.setHeader("Content-Length", "4000")).getHeader("Content-Length"));
		assertEquals(null, head("image/jpeg", res -> { }).getHeader("Content-Length"));
		assertEquals("0", head("application/json", res -> res.setContentLength(4000)).getHeader("Content-Length"));
		assertEquals("0", head(null, res -> res.setContentLength(4000)).getHeader("Content-Length"));
	}

	private static MockHttpServletResponse head(String type, Answer answer) throws Exception {
		return answer("HEAD", "personimage/uuid", "personimage/uuid", res -> {
			if (type != null) { res.setContentType(type); }
			answer.write(res);
		});
	}

	/** An answer is held until it is complete, so it cannot be written later on. */
	@Test public void writingLaterIsRefused() throws Exception {
		for (String address : new String[] { "personimage/uuid", "visit/uuid" }) {
			answer(address, address, res -> {
				try {
					res.getOutputStream().setWriteListener(null);
					fail(address);
				}
				catch (IllegalStateException expected) { }
			});
		}
	}

	/** REST builds the display of an encounter from its type, and that of a visit from its type and location. */
	@Test public void theShortFormDoesNotNameTheService() throws Exception {
		Set<String> midwife = new HashSet<>(ShippedRoles.all().get("Midwife"));
		midwife.add(PrivilegeConstants.GET_CONDITIONS);
		midwife.remove("Manage Family Planning");
		ShippedRoles.signIn("Midwife", midwife);
		String[] planning = outside.get("condition of mch-family-planning");
		for (String encounter : new String[] { "ref", "(uuid,display)", "(uuid,display,location,visit,encounterType)", "full" }) {
			com.fasterxml.jackson.databind.JsonNode shown = MAPPER.readTree(get(planning[0], planning[1], "custom:(uuid,encounter:" + encounter + ")")
			        .getContentAsString()).get("encounter");
			assertEquals(encounter, Context.getDateFormat().format(new Date()), shown.get("display").asText());
			assertTrue(encounter, !shown.toString().contains("nested mch-family-planning") && !shown.has("location") && !shown.path("visit").has("display"));
		}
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
