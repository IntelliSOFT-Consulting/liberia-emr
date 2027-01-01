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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.TreeMap;
import java.util.regex.Pattern;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.Form;
import org.openmrs.FormResource;
import org.openmrs.GlobalProperty;
import org.openmrs.Person;
import org.openmrs.PersonName;
import org.openmrs.Privilege;
import org.openmrs.ProviderAttributeType;
import org.openmrs.Role;
import org.openmrs.User;
import org.openmrs.api.DatatypeService;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.ClobDatatypeStorage;
import org.openmrs.customdatatype.datatype.FreeTextDatatype;
import org.openmrs.module.Module;
import org.openmrs.module.ModuleFactory;
import org.openmrs.module.liberiaemr.web.controller.ModuleHealthController;
import org.openmrs.module.liberiaemr.web.resource.SettingResource;
import org.openmrs.module.webservices.rest.web.api.RestService;
import org.openmrs.module.webservices.rest.web.filter.AuthorizationFilter;
import org.openmrs.test.BaseModuleContextSensitiveTest;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.BeanFactoryUtils;
import org.springframework.context.ApplicationContext;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockFilterConfig;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletConfig;
import org.springframework.mock.web.MockServletContext;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.multipart.commons.CommonsMultipartResolver;
import org.springframework.web.multipart.support.DefaultMultipartHttpServletRequest;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.mvc.SimpleControllerHandlerAdapter;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.ExceptionHandlerExceptionResolver;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.mvc.support.DefaultHandlerExceptionResolver;

/**
 * Who may use REST addresses. Each request goes through the sign-in filter of the REST module and Spring's own
 * dispatcher to the controllers, with the beans of webModuleApplicationContext.xml.
 */
@ContextConfiguration(locations = "classpath:anc-lookup-test-context.xml")
public class RestAddressesTest extends BaseModuleContextSensitiveTest {
	private static final String PASSWORD = "Rest-addresses-1";
	private static final String SCHEMA = "{\"name\":\"a form\"}";
	private static final String SETTING = "liberiaemr.email.password";
	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static final Pattern BELOW_A_VALUE = Pattern.compile("/rest/v1/form/\\{\\w+}/resource/\\{\\w+}/value/\\{resource}.*");
	private DispatcherServlet dispatcher;
	private String clob;
	private Form form;
	private FormResource resource;
	private ProviderAttributeType type;

	/** Spring's own dispatcher, with the controllers and the checks of this application context. */
	static DispatcherServlet dispatcher(ApplicationContext parent) throws ServletException {
		GenericWebApplicationContext web = new GenericWebApplicationContext(new MockServletContext());
		web.setParent(parent);
		// The same beans as in openmrs-servlet.xml. The controllers and the check are in the parent.
		web.registerBean(RequestMappingHandlerMapping.class, () -> {
			RequestMappingHandlerMapping mapping = new RequestMappingHandlerMapping();
			mapping.setDetectHandlerMethodsInAncestorContexts(true);
			mapping.setOrder(98);
			return mapping;
		});
		List<HttpMessageConverter<?>> converters = Arrays.asList(new StringHttpMessageConverter(), new MappingJackson2HttpMessageConverter());
		web.registerBean(RequestMappingHandlerAdapter.class, () -> {
			RequestMappingHandlerAdapter adapter = new RequestMappingHandlerAdapter();
			adapter.setMessageConverters(converters);
			return adapter;
		});
		web.registerBean(ExceptionHandlerExceptionResolver.class, () -> {
			ExceptionHandlerExceptionResolver resolver = new ExceptionHandlerExceptionResolver();
			resolver.setMessageConverters(converters);
			return resolver;
		});
		web.registerBean(DefaultHandlerExceptionResolver.class);
		web.registerBean(SimpleControllerHandlerAdapter.class);
		web.refresh();
		DispatcherServlet dispatcher = new DispatcherServlet(web);
		dispatcher.init(new MockServletConfig(web.getServletContext(), "openmrs"));
		return dispatcher;
	}

	@Before public void serverWithAForm() throws Exception {
		dispatcher = dispatcher(applicationContext);
		ClobDatatypeStorage stored = new ClobDatatypeStorage();
		stored.setValue(SCHEMA);
		clob = Context.getDatatypeService().saveClobDatatypeStorage(stored).getUuid();
		form = Context.getFormService().getForm(1);
		resource = new FormResource();
		resource.setForm(form);
		resource.setName("JSON schema");
		resource.setDatatypeClassname("AmpathJsonSchema");
		resource.setValueReferenceInternal(clob);
		Context.getFormService().saveFormResource(resource);
		type = new ProviderAttributeType();
		type.setName("a type");
		type.setDatatypeClassname(FreeTextDatatype.class.getName());
		Context.getProviderService().saveProviderAttributeType(type);
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty(SETTING, "a value"));
		Context.getAdministrationService().saveGlobalProperty(new GlobalProperty("implementation_id", "a value"));
		Context.flushSession();
	}

	@After public void signOut() { Context.logout(); }

	@Test public void aVisitorSignsInAndOut() throws Exception {
		Context.logout();
		MockHttpServletResponse session = send("GET", "session");
		assertEquals(200, session.getStatus());
		assertFalse(MAPPER.readTree(session.getContentAsString()).get("authenticated").asBoolean());
		assertEquals(200, send("HEAD", "session").getStatus());
		assertEquals(204, send("DELETE", "session").getStatus());
	}

	@Test public void everyOtherAddressNeedsASignedInUser() throws Exception {
		Context.logout();
		for (String address : new String[] { "GET clobdata/" + clob, "DELETE clobdata/" + clob, "GET " + schema(), "POST " + schema(),
		        "DELETE " + schema(), "DELETE " + schema() + "?purge=true", "GET " + schema() + "/value", "GET form", "POST session",
		        "POST password", "POST passwordreset", "POST passwordreset/a", "POST cleardbcache", "POST searchindexupdate",
		        "GET providerattributetype", "POST providerattributetype", "GET providerattributetype/" + type.getUuid(),
		        "DELETE providerattributetype/" + type.getUuid(), "GET databasechange", "GET systemsetting", "GET taskdefinition",
		        "POST taskaction", "GET localeandthemeconfiguration", "GET addresstemplate", "GET implementationid", "GET location", "GET module",
		        "GET patient", "GET liberiaemr/syncstatus", "GET session/other" }) {
			MockHttpServletResponse answer = send(address.substring(0, address.indexOf(' ')), address.substring(address.indexOf(' ') + 1));
			assertEquals(address, 401, answer.getStatus());
			assertNotNull(address, MAPPER.readTree(answer.getContentAsString()).get("error").get("message"));
		}
		assertEquals(401, upload("clobdata", "file").getStatus());
		assertEquals(401, upload(schema() + "/value", "value").getStatus());
		unchanged();
	}

	@Test public void anApplicationCanAskForAnAnswerWithoutTheSignInHeader() throws Exception {
		Context.logout();
		assertNotNull(send("GET", "patient").getHeader("WWW-Authenticate"));
		assertNull(send(request("GET", "patient"), "Disable-WWW-Authenticate", "true").getHeader("WWW-Authenticate"));
	}

	/** Every role of the content packages, with exactly its privileges. */
	@Test public void whoeverIsSignedInReadsAFormAndOnlyAFormManagerWritesIt() throws Exception {
		TreeMap<String, List<String>> roles = roles();
		for (String role : new String[] { "Nurse", "Midwife", "Clinician", "Physician Assistant", "Facility in-charge" }) {
			assertTrue(role, roles.get(role).contains(PrivilegeConstants.GET_FORMS));
		}
		for (String role : roles.keySet()) {
			if (roles.get(role).contains(PrivilegeConstants.MANAGE_FORMS)) { continue; }
			signIn(roles.get(role));
			MockHttpServletResponse schema = send("GET", "clobdata/" + clob);
			assertEquals(role, 200, schema.getStatus());
			assertEquals(role, SCHEMA, schema.getContentAsString());
			assertEquals(role, SCHEMA, send("GET", schema() + "/value").getContentAsString());
			if (roles.get(role).contains(PrivilegeConstants.GET_FORMS)) {
				JsonNode read = json(send("GET", "form/" + form.getUuid() + "?v=full"));
				assertEquals(role, clob, read.get("resources").get(0).get("valueReference").asText());
				assertEquals(role, 1, json(send("GET", "form/" + form.getUuid() + "/resource")).get("results").size());
			}
			formWritesAreRefused(role);
		}
		unchanged();
	}

	private void formWritesAreRefused(String role) throws Exception {
		assertEquals(role, 403, upload("clobdata", "file").getStatus());
		assertEquals(role, 403, upload(schema() + "/value", "value").getStatus());
		assertEquals(role, 403, send("DELETE", "clobdata/" + clob).getStatus());
		assertEquals(role, 403, send(json("POST", "form/" + form.getUuid() + "/resource", "{\"name\":\"another\"}")).getStatus());
		assertEquals(role, 403, send(json("POST", schema(), "{\"name\":\"another\"}")).getStatus());
		assertEquals(role, 403, send(json("PUT", "form/" + form.getUuid() + "/resource", "{}")).getStatus());
		for (String query : new String[] { "", "?purge", "?purge=true", "?reason=a" }) {
			assertEquals(role + query, 403, send("DELETE", schema() + query).getStatus());
		}
	}

	/** The calls of the form builder, in its order, by a user who may manage forms and nothing else. */
	@Test public void aFormManagerSavesASchemaAndRemovesTheOldOne() throws Exception {
		signIn(Arrays.asList(PrivilegeConstants.MANAGE_FORMS, PrivilegeConstants.GET_FORMS));
		assertEquals(204, send("DELETE", schema()).getStatus());
		assertEquals(200, send("DELETE", "clobdata/" + clob).getStatus());
		MockHttpServletResponse uploaded = upload("clobdata", "file");
		assertEquals(201, uploaded.getStatus());
		MockHttpServletResponse created = send(json("POST", "form/" + form.getUuid() + "/resource",
		    "{\"name\":\"JSON schema\",\"dataType\":\"AmpathJsonSchema\",\"valueReference\":\"" + uploaded.getContentAsString() + "\"}"));
		assertEquals(created.getContentAsString(), 201, created.getStatus());
		assertEquals("new", send("GET", "clobdata/" + uploaded.getContentAsString()).getContentAsString());
		Context.flushSession();
		assertNull(Context.getService(DatatypeService.class).getClobDatatypeStorageByUuid(clob));
		assertEquals(1, Context.getFormService().getFormResourcesForForm(form).size());
	}

	/** The same upload through the filters of this module, and the XSSFilter of Legacy UI, which runs inside them. */
	@Test public void aFileReachesTheControllerThroughEveryFilter() throws Exception {
		List<Filter> filters = new ArrayList<>();
		for (Class<? extends Filter> ours : FilterMarks.FILTERS) { filters.add(ours.getDeclaredConstructor().newInstance()); }
		filters.add(new UploadCast());
		filters.add(new AuthorizationFilter());
		for (Filter filter : filters) { filter.init(new MockFilterConfig(dispatcher.getServletContext())); }
		// OpenMRS reads the parts of an upload before it calls the filters of modules.
		HttpServletRequest upload = new CommonsMultipartResolver().resolveMultipart(uploadRequest("clobdata", "file"));
		MockHttpServletResponse answer = new MockHttpServletResponse();
		new MockFilterChain(dispatcher, filters.toArray(new Filter[0])).doFilter(upload, answer);
		assertEquals(201, answer.getStatus());
		assertEquals("no-store", answer.getHeader("Cache-Control"));
		assertEquals("new", Context.getDatatypeService().getClobDatatypeStorageByUuid(answer.getContentAsString()).getValue());
	}

	/** What Legacy UI 2.1.0 does with every upload: it casts the request to Spring's class. */
	public static final class UploadCast implements Filter {
		@Override public void init(FilterConfig config) { }

		@Override public void destroy() { }

		@Override public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
			chain.doFilter((DefaultMultipartHttpServletRequest) request, response);
		}
	}

	/** Each module's controllers are found by this test if they are ever on its class path. */
	@Test public void theGeneralResourcesAreServedAtOneAddress() throws Exception {
		List<String> elsewhere = new ArrayList<>();
		for (RequestMappingHandlerMapping mapping : BeanFactoryUtils.beansOfTypeIncludingAncestors(
		    dispatcher.getWebApplicationContext(), RequestMappingHandlerMapping.class).values()) {
			for (RequestMappingInfo info : mapping.getHandlerMethods().keySet()) {
				for (String pattern : info.getPatternValues()) {
					if (pattern.contains("{resource}") && !pattern.startsWith("/rest/v1/{resource}")) { elsewhere.add(pattern); }
				}
			}
		}
		assertFalse("REST has them below a form resource's value", elsewhere.isEmpty());
		for (String pattern : elsewhere) { assertTrue(pattern, BELOW_A_VALUE.matcher(pattern).matches()); }

		String user = Context.getAuthenticatedUser().getUuid();
		String[] below = { "obs", "encounter", "patient", "taskdefinition", "providerattributetype", "session", "systemsetting", "user",
		        "user/" + user, "taskdefinition/", "TASKDEFINITION", "taskdefinition;a=b", "%74askdefinition", "/taskdefinition",
		        "user/" + user + "/", "providerattributetype/" + type.getUuid(), "providerattributetype/" + type.getUuid() + "?purge=true",
		        "user/" + user + "/property", "taskdefinition?v=full&limit=1" };
		for (boolean visitor : new boolean[] { false, true }) {
			for (String value : new String[] { schema() + "/value/", "form/x/resource/y/value/", "form/x;a=b/resource/y/%76alue;c/" }) {
				for (String address : below) {
					for (String method : new String[] { "GET", "HEAD", "DELETE" }) {
						if (visitor) { Context.logout(); }
						else { Context.authenticate("admin", "test"); }
						int status = send(method, value + address).getStatus();
						// 405 comes from Spring, before any controller is chosen.
						assertTrue(method + " " + value + address + " " + status, status == 404 || status == 405);
					}
				}
				assertEquals(404, send("GET", value + "patient").getStatus());
				assertEquals(404, send(json("POST", value + "providerattributetype", "{}")).getStatus());
			}
		}
		unchanged();
		Context.authenticate("admin", "test");
		assertEquals(SCHEMA, send("GET", schema() + "/value").getContentAsString());
		assertEquals(SCHEMA, send("GET", schema() + "/value/").getContentAsString());
	}

	@Test public void theResponseFilterDoesNotPassThemOnEither() throws Exception {
		for (String address : new String[] { schema() + "/value/patient", "form/x/resource/y/value//obs/z" }) {
			MockHttpServletResponse response = new MockHttpServletResponse();
			new ClinicalResponseFilter().doFilter(request("GET", address), response, (req, res) -> fail("passed on"));
			assertEquals(404, response.getStatus());
		}
		List<Object> passed = new ArrayList<>();
		for (String address : new String[] { schema() + "/value", schema() + "/value/", "form/x/resource/y" }) {
			new ClinicalResponseFilter().doFilter(request("GET", address), new MockHttpServletResponse(), (req, res) -> passed.add(req));
		}
		assertEquals(3, passed.size());
	}

	/** Outside /ws/rest, open to the check that has no account, and only UP when this class was called. */
	@Test public void theHealthCheckIsOpenAndKnowsThatThisRan() throws Exception {
		assertEquals(1, applicationContext.getBeansOfType(ModuleHealthController.class).size());
		Context.logout();
		Module module = new Module("liberiaemr");
		module.setModuleId("liberiaemr");
		ModuleFactory.getStartedModulesMap().put("liberiaemr", module);
		try {
			MockHttpServletRequest request = new MockHttpServletRequest(dispatcher.getServletContext(), "GET", "/openmrs/ws/liberiaemr/health");
			request.setContextPath("/openmrs");
			request.setServletPath("/ws");
			request.setPathInfo("/liberiaemr/health");
			for (Class<?> filter : FilterMarks.FILTERS) { FilterMarks.ran(request, filter); }
			assertFalse(FilterMarks.complete(request));
			assertEquals("{\"status\":\"UP\"}", send(request).getContentAsString());
			assertTrue(FilterMarks.complete(request));
		}
		finally { ModuleFactory.getStartedModulesMap().remove("liberiaemr"); }
	}

	@Test public void onlyPurgingACohortNeedsMoreThanBefore() throws Exception {
		signIn(Arrays.asList(PrivilegeConstants.GET_PATIENT_COHORTS, PrivilegeConstants.ADD_COHORTS, PrivilegeConstants.EDIT_COHORTS,
		    PrivilegeConstants.DELETE_COHORTS, PrivilegeConstants.GET_PATIENTS));
		MockHttpServletResponse created = send(json("POST", "cohort", "{\"name\":\"a cohort\",\"description\":\"d\",\"memberIds\":[2]}"));
		assertEquals(created.getContentAsString(), 201, created.getStatus());
		String cohort = "cohort/" + MAPPER.readTree(created.getContentAsString()).get("uuid").asText();
		MockHttpServletResponse edited = send(json("POST", cohort, "{\"name\":\"another name\"}"));
		assertEquals(edited.getContentAsString(), 200, edited.getStatus());
		assertEquals(403, send("DELETE", cohort + "?purge=true").getStatus());
		assertEquals(403, send("DELETE", cohort + "/?purge=true").getStatus());
		assertEquals(200, send("GET", cohort).getStatus());
		assertEquals("another resource", 404, send("DELETE", "cohortm/cohort/x?purge=true").getStatus());
		signIn(Arrays.asList(PrivilegeConstants.GET_PATIENT_COHORTS));
		assertEquals("OpenMRS makes this check", 403, send("DELETE", cohort).getStatus());
		Context.clearSession();
		signIn(Arrays.asList(PrivilegeConstants.GET_PATIENT_COHORTS, PrivilegeConstants.EDIT_COHORTS, PrivilegeConstants.DELETE_COHORTS));
		assertEquals(204, send("DELETE", cohort + "?reason=a").getStatus());
		signIn(Arrays.asList(PrivilegeConstants.GET_PATIENT_COHORTS, PrivilegeConstants.PURGE_COHORTS));
		assertEquals(204, send("DELETE", cohort + "?purge=true").getStatus());
		assertEquals(404, send("GET", cohort).getStatus());
	}

	/** The address as the container hands it on: decoded, without parameters in the path or double slashes. */
	@Test public void theWayAnAddressIsWrittenDoesNotMatter() throws Exception {
		List<String> written = new ArrayList<>();
		for (String address : new String[] { "clobdata/" + clob, schema(), "providerattributetype/" + type.getUuid() }) {
			String name = address.substring(0, address.indexOf('/'));
			String rest = address.substring(name.length());
			written.addAll(Arrays.asList(address + "/", address + ";jsessionid=1", name + ";a=b" + rest, name + "/" + rest, "/" + address,
			    "%" + Integer.toHexString(name.charAt(0)) + name.substring(1) + rest, name.toUpperCase() + rest, address + ".json", address + "%0a",
			    address + "?_method=GET", "x/../" + address, "./" + address));
		}
		for (boolean visitor : new boolean[] { true, false }) {
			if (visitor) { Context.logout(); }
			else { signIn(Arrays.asList(PrivilegeConstants.GET_FORMS)); }
			for (String address : written) {
				int status = send(request("DELETE", address), "X-HTTP-Method-Override", "GET").getStatus();
				assertTrue(address + " " + status, status == (visitor ? 401 : 403) || status == 404 || status == 405);
			}
			assertEquals(visitor ? 401 : 403, send("DELETE", "clobdata/" + clob + ";jsessionid=1").getStatus());
			assertEquals(visitor ? 401 : 403, send("DELETE", "%63lobdata//" + clob).getStatus());
			MockHttpServletRequest elsewhere = new MockHttpServletRequest(dispatcher.getServletContext(), "DELETE", "/openmrs/rest/v1/clobdata/" + clob);
			elsewhere.setContextPath("/openmrs");
			elsewhere.setServletPath("/rest/v1/clobdata/" + clob);
			assertEquals("another servlet path", visitor ? 401 : 403, send(elsewhere).getStatus());
			unchanged();
		}
	}

	@Test public void aRequestThatSignsInIsCheckedAsThatUser() throws Exception {
		User reader = user(new ArrayList<>());
		User manager = user(Arrays.asList(PrivilegeConstants.MANAGE_FORMS));
		Context.logout();
		assertEquals(200, send(request("GET", "clobdata/" + clob), "Authorization", basic(reader, PASSWORD)).getStatus());
		Context.logout();
		assertEquals(403, send(request("DELETE", "clobdata/" + clob), "Authorization", basic(reader, PASSWORD)).getStatus());
		Context.logout();
		assertEquals(401, send(request("DELETE", "clobdata/" + clob), "Authorization", basic(manager, "another")).getStatus());
		unchanged();
		Context.logout();
		assertEquals(200, send(request("DELETE", "clobdata/" + clob), "Authorization", basic(manager, PASSWORD)).getStatus());
	}

	@Test public void theCacheAndTheSearchIndexAreForWhoeverManagesTheIndex() throws Exception {
		signIn(Arrays.asList(PrivilegeConstants.VIEW_ADMIN_FUNCTIONS));
		assertEquals(403, send("POST", "cleardbcache").getStatus());
		assertEquals(403, send("POST", "searchindexupdate").getStatus());
		// The service account of the sync receiver, with the role as it is shipped and the calls it makes.
		signIn(roles().get("Sync Receiver"));
		String name = "{\"resource\":\"person\",\"subResource\":\"name\",\"uuid\":\""
		        + Context.getAuthenticatedUser().getPersonName().getUuid() + "\"}";
		assertEmpty(send(json("POST", "cleardbcache", name)));
		assertEmpty(send(json("POST", "searchindexupdate", name)));
	}

	@Test public void providerAttributeTypesAreReadByAUserAndWrittenByWhoeverManagesProviders() throws Exception {
		String one = "providerattributetype/" + type.getUuid();
		String another = "{\"name\":\"another\",\"datatypeClassname\":\"" + FreeTextDatatype.class.getName() + "\"}";
		signIn(new ArrayList<>());
		assertEquals(200, send("GET", "providerattributetype").getStatus());
		assertEquals(200, send("GET", one).getStatus());
		assertEquals(403, send(json("POST", "providerattributetype", another)).getStatus());
		assertEquals(403, send(json("POST", one, another)).getStatus());
		assertEquals(403, send("DELETE", one).getStatus());
		assertEquals(403, send("DELETE", one + "?purge=true").getStatus());
		unchanged();
		// OpenMRS looks for another type of the same name, with a privilege of its own.
		signIn(Arrays.asList(PrivilegeConstants.MANAGE_PROVIDERS, PrivilegeConstants.GET_PROVIDER_ATTRIBUTE_TYPES));
		assertEquals(201, send(json("POST", "providerattributetype", another)).getStatus());
		assertEquals(204, send("DELETE", one + "?purge=true").getStatus());
	}

	@Test public void scheduledTasksAndDatabaseChangesAreForAnAdministrator() throws Exception {
		List<String> reports = roles().get("Inventory Reporting");
		assertTrue(reports.contains(PrivilegeConstants.MANAGE_SCHEDULER));
		signIn(reports);
		assertEquals(403, send("GET", "taskdefinition").getStatus());
		assertEquals(403, send(json("POST", "taskdefinition", "{}")).getStatus());
		assertEquals(403, send(json("POST", "taskaction", "{\"action\":\"reschedulealltasks\"}")).getStatus());
		assertEquals(403, send("GET", "databasechange").getStatus());
		// What the stock reports use the privilege for.
		assertNotNull(Context.getSchedulerService().getRegisteredTasks());
		signIn(Arrays.asList(PrivilegeConstants.MANAGE_SCHEDULER, PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES));
		assertEquals(200, send("GET", "taskdefinition").getStatus());
		signIn(Arrays.asList(PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES));
		assertEquals("Manage Scheduler is still needed", 403, send("GET", "taskdefinition").getStatus());
	}

	@Test public void aCredentialInTheSettingsIsForWhoeverManagesThem() throws Exception {
		assertEquals(SettingResource.class, Context.getService(RestService.class).getResourceByName("v1/systemsetting").getClass());
		String uuid = Context.getAdministrationService().getGlobalPropertyObject(SETTING).getUuid();
		signIn(Arrays.asList(PrivilegeConstants.GET_GLOBAL_PROPERTIES));
		for (String address : new String[] { SETTING, uuid }) {
			assertEquals(404, send("GET", "systemsetting/" + address + "?v=full").getStatus());
		}
		for (String query : new String[] { "?v=full&limit=100", "?q=liberiaemr&v=full", "?q=" + SETTING + "&v=full" }) {
			assertFalse(query, send("GET", "systemsetting" + query).getContentAsString().contains(SETTING));
		}
		assertEquals(404, send("GET", "systemsetting/implementation_id").getStatus());
		assertFalse(send("GET", "systemsetting?q=implementation&v=full").getContentAsString().contains("implementation_id"));
		assertEquals(200, send("GET", "systemsetting/locale.allowed.list").getStatus());
		assertTrue(json(send("GET", "systemsetting?q=locale&v=full")).get("results").size() > 0);
		assertEquals("the server's own code", "a value", Context.getAdministrationService().getGlobalProperty(SETTING));
		signIn(Arrays.asList(PrivilegeConstants.GET_GLOBAL_PROPERTIES, PrivilegeConstants.MANAGE_GLOBAL_PROPERTIES));
		assertEquals("a value", json(send("GET", "systemsetting/" + SETTING)).get("value").asText());
		assertEquals(200, send("GET", "systemsetting/implementation_id").getStatus());
		assertEquals(1, json(send("GET", "systemsetting?q=" + SETTING + "&v=full")).get("results").size());
	}

	// --- helpers ----------------------------------------------------------------------------------

	private String schema() { return "form/" + form.getUuid() + "/resource/" + resource.getUuid(); }

	/** What the database holds, whatever a request left in the session. */
	private void unchanged() {
		Context.clearSession();
		ClobDatatypeStorage stored = Context.getDatatypeService().getClobDatatypeStorageByUuid(clob);
		assertEquals(SCHEMA, stored.getValue());
		FormResource read = Context.getFormService().getFormResourceByUuid(resource.getUuid());
		assertEquals("JSON schema", read.getName());
		assertEquals(clob, read.getValueReference());
		assertEquals(1, Context.getFormService().getFormResourcesForForm(read.getForm()).size());
		assertFalse(Context.getProviderService().getProviderAttributeTypeByUuid(type.getUuid()).getRetired());
	}

	private MockHttpServletRequest request(String method, String written) throws Exception {
		String path = written.replaceAll("\\?.*", "");
		String resolved = URLDecoder.decode("/rest/v1/" + path.replaceAll(";[^/]*", ""), "UTF-8").replaceAll("//+", "/")
		        .replaceAll("/x/\\.\\./|/\\./", "/");
		MockHttpServletRequest request = new MockHttpServletRequest(dispatcher.getServletContext(), method, "/openmrs/ws/rest/v1/" + path);
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo(resolved);
		if (written.contains("?")) {
			request.setQueryString(written.substring(written.indexOf('?') + 1));
			for (String parameter : request.getQueryString().split("&")) {
				request.addParameter(parameter.replaceAll("=.*", ""), parameter.contains("=") ? parameter.replaceAll("^[^=]*=", "") : "");
			}
		}
		return request;
	}

	private MockHttpServletRequest json(String method, String address, String body) throws Exception {
		MockHttpServletRequest request = request(method, address);
		request.setContentType("application/json");
		request.setContent(body.getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private MockHttpServletResponse upload(String address, String part) throws Exception { return send(uploadRequest(address, part)); }

	private MockHttpServletRequest uploadRequest(String address, String part) throws Exception {
		MockHttpServletRequest request = request("POST", address);
		request.setContentType("multipart/form-data; boundary=b");
		request.setContent(("--b\r\nContent-Disposition: form-data; name=\"" + part + "\"; filename=\"blob\"\r\n"
		        + "Content-Type: application/json\r\n\r\nnew\r\n--b--\r\n").getBytes(StandardCharsets.UTF_8));
		return request;
	}

	private MockHttpServletResponse send(String method, String address) throws Exception { return send(request(method, address)); }

	private MockHttpServletResponse send(MockHttpServletRequest request, String... header) throws Exception {
		if (header.length > 0) { request.addHeader(header[0], header[1]); }
		MockHttpServletResponse response = new MockHttpServletResponse();
		try { new AuthorizationFilter().doFilter(request, response, (req, res) -> dispatcher.service(req, res)); }
		catch (ServletException e) {
			// The REST module maps any unknown address to a controller that Spring cannot call.
			if (!e.getMessage().startsWith("No adapter for handler")) { throw e; }
			response.setStatus(404);
		}
		return response;
	}

	private static JsonNode json(MockHttpServletResponse response) throws Exception {
		assertEquals(response.getContentAsString(), 200, response.getStatus());
		return MAPPER.readTree(response.getContentAsString());
	}

	private static void assertEmpty(MockHttpServletResponse response) throws Exception {
		assertEquals(response.getContentAsString(), 204, response.getStatus());
	}

	private static String basic(User user, String password) {
		return "Basic " + Base64.getEncoder().encodeToString((user.getUsername() + ":" + password).getBytes(StandardCharsets.UTF_8));
	}

	private void signIn(List<String> privileges) throws Exception { Context.authenticate(user(privileges).getUsername(), PASSWORD); }

	private static User user(List<String> privileges) throws Exception {
		Context.authenticate("admin", "test");
		String name = "rest-" + System.nanoTime();
		Role role = new Role(name, name);
		for (String privilege : privileges) {
			Privilege stored = Context.getUserService().getPrivilege(privilege);
			role.addPrivilege(stored != null ? stored : Context.getUserService().savePrivilege(new Privilege(privilege, privilege)));
		}
		Context.getUserService().saveRole(role);
		User user = new User(new Person());
		user.getPerson().addName(new PersonName("Rest", null, "Addresses"));
		user.getPerson().setGender("F");
		user.setUsername(name);
		user.addRole(role);
		Context.getUserService().createUser(user, PASSWORD);
		Context.flushSession();
		return user;
	}

	/** The privileges that the role rows of the content packages name themselves, by role. */
	private static TreeMap<String, List<String>> roles() throws IOException {
		Path root = Paths.get("").toAbsolutePath();
		while (!Files.isDirectory(root.resolve("content-packages"))) { root = root.getParent(); }
		TreeMap<String, List<String>> roles = new TreeMap<>();
		for (String file : new String[] { "content-common/configuration/backend_configuration/roles/roles-common.csv",
		        "content-common/configuration/backend_configuration/roles/roles_stockmanagement-common.csv",
		        "content-liberia-national/configuration/backend_configuration/roles/roles-national.csv" }) {
			List<String> rows = Files.readAllLines(root.resolve("content-packages").resolve(file), StandardCharsets.UTF_8);
			List<String> columns = Arrays.asList(rows.get(0).split(","));
			for (String row : rows.subList(1, rows.size())) {
				String[] cells = row.split(",", -1);
				List<String> privileges = new ArrayList<>();
				for (String privilege : cells[columns.indexOf("Privileges")].split(";")) {
					if (!privilege.trim().isEmpty()) { privileges.add(privilege.trim()); }
				}
				roles.put(cells[columns.indexOf("Role name")], privileges);
			}
		}
		return roles;
	}
}
