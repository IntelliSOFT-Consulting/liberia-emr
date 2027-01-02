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
import static org.junit.Assume.assumeNotNull;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletContext;
import javax.servlet.ServletException;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.openmrs.module.Module;
import org.openmrs.module.ModuleClassLoader;
import org.openmrs.module.ModuleFactory;
import org.openmrs.module.web.WebModuleUtil;
import org.openmrs.module.web.filter.ModuleFilterChain;
import org.openmrs.module.web.filter.ModuleFilterMapping;
import org.openmrs.module.liberiaemr.web.controller.ModuleHealthController;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockServletContext;
import org.w3c.dom.Document;

/**
 * The order of the response filters, worked out by the classes of OpenMRS from this module's config.xml and
 * from the modules that the distribution runs (module-start-order.csv).
 */
public class FilterOrderTest {
	private static final String US = "org.openmrs.module.liberiaemr";
	private static final String REST = "org.openmrs.module.webservices.rest";
	private static final String FHIR2 = "org.openmrs.module.fhir2";
	private static final List<String> OURS = Arrays.asList("noStoreFilter", "passwordChangeFilter", "secondStepFilter", "viewLogFilter",
	    "sensitiveValueFilter", "clinicalResponseFilter", "orderCareSettingFilter", "billingVisitFilter");
	private static final List<String> THEIRS = Arrays.asList("shallowEtagHeaderFilter", "REST Web Service Content-Type",
	    "REST Web Service Authorization", "compressionFilter", "fhir2AuthenticationFilter", "fhir2ForwardingFilter");

	private final ServletContext context = new MockServletContext();
	private final Map<String, Module> before = new HashMap<>();
	private final List<Module> filtered = new ArrayList<>();

	@Before public void noModules() {
		before.putAll(ModuleFactory.getLoadedModulesMap());
		ModuleFactory.getLoadedModulesMap().clear();
	}

	@After public void putBack() {
		unload();
		ModuleFactory.getLoadedModulesMap().putAll(before);
	}

	// --- start-up ---------------------------------------------------------------------------------

	/** OpenMRS keeps modules in sets that follow their ids, so other ids give other start orders. */
	@Test public void ourFiltersAreOutsideInEveryStartOrder() throws Exception {
		Set<List<String>> orders = new HashSet<>();
		Random random = new Random(670);
		for (int run = 0; run < 300; run++) {
			List<Module> modules = modules(random, config());
			List<Module> order = start(modules);
			assertEquals(modules.size(), order.size());
			orders.add(packages(order));
			assertInOrder();
			unload();
		}
		assertTrue("start orders tried: " + orders.size(), orders.size() > 100);
	}

	/** No other module may be the reason that the order is right. */
	@Test public void theOrderDoesNotDependOnAnotherModule() throws Exception {
		for (Module left : modules(null, config())) {
			if (Arrays.asList(US, REST, FHIR2).contains(left.getPackageName())) { continue; }
			for (int seed = 0; seed < 10; seed++) {
				List<Module> modules = modules(new Random(seed), config());
				modules.removeIf(module -> module.getPackageName().equals(left.getPackageName()));
				start(modules);
				assertInOrder();
				unload();
			}
		}
		for (int seed = 0; seed < 100; seed++) {
			List<Module> modules = modules(new Random(seed), config());
			modules.removeIf(module -> !Arrays.asList(US, REST, FHIR2).contains(module.getPackageName()));
			start(modules);
			assertInOrder();
			unload();
		}
	}

	/** Without what config.xml declares, some start orders are wrong, so the tests above would notice. */
	@Test public void theDeclarationIsWhatSettlesIt() throws Exception {
		String without = config().replace("<aware_of_module>" + FHIR2 + "</aware_of_module>", "");
		int wrong = 0;
		for (int seed = 0; seed < 100; seed++) {
			List<Module> modules = modules(new Random(seed), without);
			modules.removeIf(module -> !Arrays.asList(US, REST, FHIR2).contains(module.getPackageName()));
			start(modules);
			if (FilterOrder.before(WebModuleUtil.getFilterMappings()) != null) { wrong++; }
			unload();
		}
		assertTrue("wrong orders: " + wrong, wrong > 0 && wrong < 100);
	}

	/** A module added to the distribution has to be added to the list of this test. */
	@Test public void theListHasTheModulesOfTheDistribution() throws Exception {
		File distro = distro();
		assumeNotNull(distro);
		Properties pins = new Properties();
		try (InputStream in = Files.newInputStream(distro.toPath())) { pins.load(in); }
		Set<String> run = new HashSet<>(Arrays.asList("liberiaemr", "liberiaemrreports", "mamba-etl-liberiaemr"));
		for (String name : pins.stringPropertyNames()) {
			if (name.startsWith("omod.") && !name.endsWith(".groupId") && !name.endsWith(".type")) { run.add(name.substring(5)); }
			if (name.startsWith("source.") && name.endsWith(".commit")) { run.add(name.substring(7, name.length() - 7)); }
		}
		assertEquals(run, modules(null, config()).stream().map(Module::getModuleId).collect(Collectors.toSet()));
	}

	// --- while the server runs --------------------------------------------------------------------

	/** An administrator stops the FHIR module and starts it again. OpenMRS then puts its filters outside. */
	@Test public void aModuleStartedAgainIsPutBackInside() throws Exception {
		List<Module> order = start(modules(null, config()));
		Module fhir = named(order, FHIR2);
		WebModuleUtil.unloadFilters(fhir);
		WebModuleUtil.loadFilters(fhir, context);
		assertEquals("fhir2AuthenticationFilter", FilterOrder.before(WebModuleUtil.getFilterMappings()));

		// Any request will do: the health check of the server sends one every few seconds.
		assertEquals(200, send("/health/started").getStatus());
		assertInOrder();
		assertTrue(FilterOrder.note(), FilterOrder.note().contains("fhir2AuthenticationFilter") && FilterOrder.note().contains("corrected"));
		int filters = WebModuleUtil.getFilterMappings().size();
		assertEquals("no-store", send("/ws/fhir2/R4/Patient").getHeader("Cache-Control"));
		assertEquals("each filter is there once", filters, WebModuleUtil.getFilterMappings().size());
	}

	/** Records are refused, and signing in and the administration of the server go on. */
	@Test public void anOrderThatCannotBeCorrectedRefusesRecords() throws Exception {
		List<Module> order = start(modules(null, config()));
		Module rest = named(order, REST);
		WebModuleUtil.unloadFilters(rest);
		WebModuleUtil.loadFilters(rest, context);
		ModuleFactory.getModuleClassLoaderMap().remove(named(order, US));

		for (int request = 0; request < 2; request++) {
			MockHttpServletResponse visit = send("/ws/rest/v1/visit/x");
			assertEquals(503, visit.getStatus());
			assertTrue(visit.getContentAsString().contains(FilterOrder.MESSAGE));
			assertEquals("no-store", visit.getHeader("Cache-Control"));
		}
		for (String path : new String[] { "/ws/rest/v1/session", "/ws/rest/v1/module", "/health/started" }) {
			assertEquals(path, 200, send(path).getStatus());
		}
		assertTrue(FilterOrder.note(), FilterOrder.note().contains("restarted"));
	}

	// --- the health check --------------------------------------------------------------------------

	/** config.xml, the list of the health check and the mark that each filter makes have to agree. */
	@Test public void theHealthCheckNeedsEveryFilter() throws Exception {
		List<Module> order = start(modules(null, config()));
		assertEquals(all(config(), "filter-class"), FilterMarks.FILTERS.stream().map(Class::getName).collect(Collectors.toList()));

		assertFalse("the module is not started", healthy(null));
		ModuleFactory.getStartedModulesMap().put("liberiaemr", named(order, US));
		try {
			assertTrue(healthy(null));
			for (Class<? extends Filter> left : FilterMarks.FILTERS) { assertFalse(left.getName(), healthy(left)); }

			// The module alone is not enough.
			WebModuleUtil.unloadFilters(named(order, US));
			assertFalse(healthy(null));
		}
		finally { ModuleFactory.getStartedModulesMap().remove("liberiaemr"); }
	}

	/** Filters that could not be put in their place do not count, although each of them runs. */
	@Test public void theHealthCheckNeedsTheRightOrder() throws Exception {
		List<Module> order = start(modules(null, config()));
		ModuleFactory.getStartedModulesMap().put("liberiaemr", named(order, US));
		try {
			WebModuleUtil.unloadFilters(named(order, REST));
			WebModuleUtil.loadFilters(named(order, REST), context);
			ModuleFactory.getModuleClassLoaderMap().remove(named(order, US));
			assertFalse(healthy(null));
		}
		finally { ModuleFactory.getStartedModulesMap().remove("liberiaemr"); }
	}

	/** What the endpoint says after a request has passed the filters that are registered, without one of them. */
	private boolean healthy(Class<? extends Filter> left) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(context, "GET", "/openmrs/ws/liberiaemr/health");
		request.setContextPath("/openmrs");
		request.setServletPath("/ws");
		request.setPathInfo("/liberiaemr/health");
		List<Filter> filters = WebModuleUtil.getFiltersForRequest(request).stream()
		        .filter(filter -> !filter.getClass().equals(left)).collect(Collectors.toList());
		List<ResponseEntity<String>> answers = new ArrayList<>();
		ModuleFilterChain.getInstance(filters, (req, res) -> {
			// Spring's part, without which the answer is that the module is down.
			ResponseEntity<String> before = new ModuleHealthController().health((HttpServletRequest) req);
			assertEquals(503, before.getStatusCodeValue());
			assertTrue(new RestAddresses().preHandle((HttpServletRequest) req, (HttpServletResponse) res, null));
			answers.add(new ModuleHealthController().health((HttpServletRequest) req));
		}).doFilter(request, new MockHttpServletResponse());
		ResponseEntity<String> answer = answers.get(0);
		boolean up = answer.getStatusCodeValue() == 200;
		assertEquals(up ? "{\"status\":\"UP\"}" : "{\"status\":\"DOWN\"}", answer.getBody());
		assertEquals("no-store", answer.getHeaders().getCacheControl());
		if (!up) { assertEquals(503, answer.getStatusCodeValue()); }
		return up;
	}

	/** The gateway adds this header to every request, so nobody outside the server gets an answer. */
	@Test public void theHealthCheckDoesNotAnswerThroughTheGateway() {
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/openmrs/ws/liberiaemr/health");
		request.addHeader("X-Forwarded-For", "192.0.2.1");
		ResponseEntity<String> answer = new ModuleHealthController().health(request);
		assertEquals(404, answer.getStatusCodeValue());
		assertNull(answer.getBody());
	}

	// --- helpers ----------------------------------------------------------------------------------

	/** Ours first and in the order of config.xml, then theirs. */
	private static void assertInOrder() {
		List<String> names = new ArrayList<>();
		for (ModuleFilterMapping mapping : WebModuleUtil.getFilterMappings()) { names.add(mapping.getFilterName()); }
		int first = names.indexOf(OURS.get(0));
		assertTrue(names.toString(), first >= 0);
		assertEquals(OURS, names.subList(first, first + OURS.size()));
		for (String name : THEIRS) { assertTrue(name + " in " + names, names.indexOf(name) > first + OURS.size() - 1); }
		assertNull(FilterOrder.before(WebModuleUtil.getFilterMappings()));
	}

	/** Starts the modules as OpenMRS does: sorted by what they declare, then their filters in that order. */
	private List<Module> start(List<Module> modules) throws Exception {
		for (Module module : modules) { ModuleFactory.getLoadedModulesMap().put(module.getModuleId(), module); }
		List<Module> order = ModuleFactory.getModulesInStartupOrder(modules);
		for (Module module : order) {
			ModuleFactory.getModuleClassLoaderMap().put(module, new Loader(module));
			WebModuleUtil.loadFilters(module, context);
			filtered.add(module);
		}
		return order;
	}

	private void unload() {
		for (Module module : filtered) {
			WebModuleUtil.unloadFilters(module);
			ModuleFactory.getModuleClassLoaderMap().remove(module);
		}
		filtered.clear();
		ModuleFactory.getLoadedModulesMap().clear();
	}

	private MockHttpServletResponse send(String path) throws Exception {
		MockHttpServletRequest request = new MockHttpServletRequest(context, "GET", "/openmrs" + path);
		request.setContextPath("/openmrs");
		request.setServletPath(path);
		MockHttpServletResponse response = new MockHttpServletResponse();
		// Only the first of ours: the others need a database.
		List<Filter> filters = WebModuleUtil.getFiltersForRequest(request).stream()
		        .filter(filter -> filter instanceof NoStoreFilter || filter instanceof Passes).collect(Collectors.toList());
		ModuleFilterChain.getInstance(filters, (req, res) -> res.getOutputStream().write('x')).doFilter(request, response);
		return response;
	}

	private static List<Module> modules(Random ids, String ours) throws Exception {
		List<Module> modules = new ArrayList<>();
		modules.add(module("liberiaemr", US, all(ours, "require_module"), all(ours, "aware_of_module"), ours, ids));
		for (String line : lines("/module-start-order.csv")) {
			if (line.startsWith("#") || line.startsWith("id,")) { continue; }
			String[] cells = line.split(",", -1);
			StringBuilder config = new StringBuilder("<module>");
			for (String filter : cells[4].isEmpty() ? new String[0] : cells[4].split(";")) {
				String name = filter.substring(0, filter.indexOf('@'));
				if (config.indexOf("<filter><filter-name>" + name + "<") < 0) {
					config.append("<filter><filter-name>").append(name).append("</filter-name><filter-class>")
					        .append(Passes.class.getName()).append("</filter-class></filter>");
				}
				config.append("<filter-mapping><filter-name>").append(name).append("</filter-name>");
				for (String pattern : filter.substring(filter.indexOf('@') + 1).split("\\+")) {
					config.append("<url-pattern>").append(pattern).append("</url-pattern>");
				}
				config.append("</filter-mapping>");
			}
			modules.add(module(cells[0], cells[1], words(cells[2]), words(cells[3]), config.append("</module>").toString(), ids));
		}
		if (ids != null) { Collections.shuffle(modules, ids); }
		return modules;
	}

	private static Module module(String id, String name, Collection<String> requires, Collection<String> aware, String config, Random ids)
	        throws Exception {
		// The longer constructor differs between the OpenMRS we compile against and the one we run.
		Module module = new Module(name);
		module.setModuleId(ids == null ? id : id + "-" + ids.nextInt());
		module.setPackageName(name);
		module.setVersion("1");
		module.setRequiredModulesMap(map(requires));
		module.setAwareOfModulesMap(map(aware));
		DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
		Document document = factory.newDocumentBuilder().parse(new ByteArrayInputStream(config.getBytes(StandardCharsets.UTF_8)));
		module.setConfig(document);
		return module;
	}

	private static Map<String, String> map(Collection<String> names) {
		Map<String, String> map = new LinkedHashMap<>();
		for (String name : names) { map.put(name, null); }
		return map;
	}

	private static List<String> words(String cell) {
		return cell.isEmpty() ? Collections.<String> emptyList() : Arrays.asList(cell.split(" "));
	}

	private static List<String> all(String config, String element) {
		List<String> all = new ArrayList<>();
		Matcher matcher = Pattern.compile("<" + element + "(?: [^>]*)?>\\s*([^<]+?)\\s*</").matcher(config.replaceAll("(?s)<!--.*?-->", ""));
		while (matcher.find()) { all.add(matcher.group(1)); }
		return all;
	}

	/** This module's config.xml. Other modules on the class path have one too. */
	private static String config() throws IOException {
		for (URL url : Collections.list(FilterOrderTest.class.getClassLoader().getResources("config.xml"))) {
			String text = String.join("\n", lines(url));
			if (text.contains("<package>" + US + "</package>")) { return text; }
		}
		throw new IllegalStateException("config.xml");
	}

	private static List<String> lines(String resource) throws IOException {
		assertNotNull(resource, FilterOrderTest.class.getResource(resource));
		return lines(FilterOrderTest.class.getResource(resource));
	}

	private static List<String> lines(URL url) throws IOException {
		try (java.io.BufferedReader in = new java.io.BufferedReader(new java.io.InputStreamReader(url.openStream(), StandardCharsets.UTF_8))) {
			return in.lines().collect(Collectors.toList());
		}
	}

	private static File distro() {
		for (File at = new File("").getAbsoluteFile(); at != null; at = at.getParentFile()) {
			File distro = new File(at, "distribution/distro.properties");
			if (distro.isFile()) { return distro; }
		}
		return null;
	}

	private static Module named(List<Module> modules, String name) {
		return modules.stream().filter(module -> name.equals(module.getPackageName())).findFirst().get();
	}

	private static List<String> packages(List<Module> modules) {
		return modules.stream().map(Module::getPackageName).collect(Collectors.toList());
	}

	/** Finds the classes of this test run, as a module's own loader finds those in its file. */
	private static final class Loader extends ModuleClassLoader {
		Loader(Module module) { super(module, Collections.<URL> emptyList(), FilterOrderTest.class.getClassLoader()); }

		@Override
		public Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
			return FilterOrderTest.class.getClassLoader().loadClass(name);
		}
	}

	/** Stands for the filters of other modules. Only their place matters here. */
	public static final class Passes implements Filter {
		@Override
		public void init(FilterConfig config) { }

		@Override
		public void destroy() { }

		@Override
		public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
			chain.doFilter(request, response);
		}
	}
}
