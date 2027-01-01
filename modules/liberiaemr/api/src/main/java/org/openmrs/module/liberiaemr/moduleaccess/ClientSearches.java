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

import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.aopalliance.intercept.MethodInterceptor;
import org.aopalliance.intercept.MethodInvocation;
import org.apache.commons.lang3.StringUtils;
import org.openmrs.api.context.ContextAuthenticationException;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.DefaultPointcutAdvisor;

/**
 * A search over clinical records names a client (LE-699). This decides the searches of FHIR, where every way to ask
 * ends in a DAO: GET, POST, an operation, a page of an earlier search, and records that are included in others. The
 * addresses of REST are decided in RestAddresses.
 *
 * <p>Only a request from outside is decided, from {@link #begin} to {@link #end}. The server's own reads are not. One
 * search of the client is enough: the records that are included in its answer are of the same client.
 *
 * <p>The FHIR module is not a dependency of this one, so the parameters are read by the names of their methods.
 */
public final class ClientSearches implements MethodInterceptor {
	/** Lists the records of all patients. No role of the distribution holds it. */
	public static final String ALL_PATIENTS = "List Records of All Patients";
	public static final String MESSAGE = "This search has to name one patient";
	/** The DAOs whose records belong to a client. */
	static final List<String> RECORDS = Collections.unmodifiableList(Arrays.asList("Encounter", "Visit", "Observation",
	    "DiagnosticReport", "Diagnosis", "Condition", "MedicationRequest", "ServiceRequest", "MedicationDispense", "AllergyIntolerance"));
	/** Not limited, but a search for patients can include their records. */
	static final String PATIENT = "Patient";

	private static final String PATIENT_KEY = "patient.reference.search.handler";
	private static final String ENCOUNTER_KEY = "encounter.reference.search.handler";
	private static final String COMMON_KEY = "common.search.handler";
	private static final String ID = "_id.property";
	private static final String REVERSE_INCLUDE_KEY = "_revinclude.search.handler";
	/**
	 * What the work list of the dispensing app sends, as patch-dispensing-pharmacy.cjs builds it. {@link PageLists} names
	 * the records that it includes and the properties of a patient that it searches by.
	 */
	private static final Set<String> PHARMACY_KEYS = new HashSet<>(Arrays.asList(PATIENT_KEY, COMMON_KEY, REVERSE_INCLUDE_KEY,
	    "_include.search.handler", "_exactTotal"));
	/** The kind of record, and then nothing, {@code _search}, or a uuid. */
	private static final Pattern ADDRESS = Pattern.compile("/(?:ws/fhir2/R[34]|(?:ms|moduleServlet)/fhir2(?:R3)?Servlet)/([A-Za-z]+)(?:/(?:(_search)|([^/;$_][^/;]*)))?/?");
	/** The DAOs that could not be advised. */
	private static final Set<String> open = ConcurrentHashMap.newKeySet();
	private static final ThreadLocal<Request> current = new ThreadLocal<>();
	private final String resource;

	private ClientSearches(String resource) { this.resource = resource; }

	private static final class Request {
		/** Set by the first search that may be answered. */
		private boolean allowed;
		/** A search for patients came first, and it did not name one. */
		private boolean anyPatient;
		private boolean refused;
	}

	public static void begin() { current.set(new Request()); }

	public static void end() { current.remove(); }

	/** Whether a search of this request was refused. FHIR would answer that as a server error. */
	public static boolean refused() { return current.get() != null && current.get().refused; }

	/** Whether the searches of this DAO are decided here. */
	static void decided(String resource, boolean advised) {
		if (advised) { open.remove(resource); }
		else { open.add(resource); }
	}

	/**
	 * While a DAO could not be advised, its searches are refused, with every search that could reach them: one that
	 * includes other records, and a page of an earlier search. One record by its uuid, a change, and a search for other
	 * records are answered. Only an address that is understood is.
	 */
	public static boolean closed(String method, String path, Supplier<Set<String>> parameters) {
		if (open.isEmpty() || ModulePrivileges.own(ALL_PATIENTS)) { return false; }
		Matcher address = ADDRESS.matcher(String.valueOf(path));
		if (!address.matches()) { return true; }
		for (String parameter : parameters.get()) { if (parameter.matches("(_include|_revinclude|_getpages).*")) { return true; } }
		boolean search = address.group(2) != null || (address.group(3) == null && !"POST".equals(method));
		return search && reaches(address.group(1));
	}

	private static boolean reaches(String kind) {
		switch (kind) {
			case "Encounter": return open.contains(kind) || open.contains("Visit");
			case "Condition": return open.contains(kind) || open.contains("Diagnosis");
			case "Immunization": return open.contains("Observation");
			case "ProcedureRequest": return open.contains("ServiceRequest");
			default: return open.contains(kind) && !PATIENT.equals(kind);
		}
	}

	/** False unless every bean is advised. */
	static boolean advise(List<?> beans, String resource) {
		if (beans == null || beans.isEmpty()) { return false; }
		boolean all = true;
		for (Object bean : beans) {
			if (bean instanceof Advised) { ((Advised) bean).addAdvisor(0, new DefaultPointcutAdvisor(new ClientSearches(resource))); }
			else { all = false; }
		}
		return all;
	}

	@Override
	public Object invoke(MethodInvocation invocation) throws Throwable {
		Request request = current.get();
		if (request != null && !request.allowed) { decide(request, invocation.getMethod().getName(), invocation.getArguments()); }
		return invocation.proceed();
	}

	private void decide(Request request, String method, Object[] args) {
		Object asked = args.length == 0 ? null : args[0];
		if (method.startsWith("getSearchResult")) {
			if (PATIENT.equals(resource)) {
				request.anyPatient = !namesRecord(asked);
				return;
			}
			if (ModulePrivileges.own(ALL_PATIENTS) || (!request.anyPatient && namesClient(asked))
			        || ("MedicationRequest".equals(resource) && pharmacyList(asked))) {
				request.allowed = true;
				return;
			}
		}
		// Records that another one names, such as the encounters of a list of tasks. One is read as by its own address.
		else if (PATIENT.equals(resource) || !"get".equals(method) || !(asked instanceof Collection)
		        || ((Collection<?>) asked).size() < 2 || ModulePrivileges.own(ALL_PATIENTS)) {
			return;
		}
		request.refused = true;
		throw new ContextAuthenticationException(MESSAGE);
	}

	// --- the parameters of a FHIR search ----------------------------------------------------------

	/** One patient, one encounter, or the record itself. Each belongs to one client. */
	private static boolean namesClient(Object search) {
		return names(search, PATIENT_KEY) || names(search, ENCOUNTER_KEY) || namesRecord(search);
	}

	private static boolean names(Object search, String key) {
		for (Object parameter : parameters(search, key)) { if (one(read(parameter, "getParam"), "getIdPart")) { return true; } }
		return false;
	}

	private static boolean namesRecord(Object search) {
		for (Object parameter : parameters(search, COMMON_KEY)) {
			if (ID.equals(read(parameter, "getPropertyName")) && one(read(parameter, "getParam"), "getValue")) { return true; }
		}
		return false;
	}

	/**
	 * Whether one of the conditions, all of which apply, is a single reference. A condition with several values, one that
	 * asks for a property of the patient, such as patient.identifier, and one with a modifier such as :missing are not.
	 */
	private static boolean one(Object conditions, String value) {
		for (Object condition : tokens(conditions)) {
			List<?> values = tokens(condition);
			if (values.size() != 1) { continue; }
			Object only = values.get(0);
			if (read(only, "getMissing") == null && plain(only, value) && StringUtils.isNotBlank((String) read(only, value))) { return true; }
		}
		return false;
	}

	private static boolean plain(Object only, String value) {
		return "getIdPart".equals(value) ? StringUtils.isEmpty((String) read(only, "getChain")) : read(only, "getModifier") == null;
	}

	/**
	 * The work list of the pharmacy: the prescriptions of all patients with what was dispensed, since a day, and for a
	 * part of a name or an identifier. Nothing else may be asked with it.
	 */
	private static boolean pharmacyList(Object search) {
		if (!ModulePrivileges.own("Manage Pharmacy") || parameters(search, REVERSE_INCLUDE_KEY).isEmpty()) { return false; }
		for (Object entry : (Collection<?>) read(search, "getParameters")) {
			String key = (String) ((Map.Entry<?, ?>) entry).getKey();
			if (!PHARMACY_KEYS.contains(key)) { return false; }
			for (Object parameter : (Collection<?>) ((Map.Entry<?, ?>) entry).getValue()) {
				Object asked = read(parameter, "getParam");
				if (COMMON_KEY.equals(key) && ID.equals(read(parameter, "getPropertyName"))) { return false; }
				if (PATIENT_KEY.equals(key) && !byNameOrIdentifier(asked)) { return false; }
				if (key.endsWith("include.search.handler")) {
					for (Object include : (Collection<?>) asked) {
						if (!key.equals(REVERSE_INCLUDE_KEY) || !PageLists.get("prescriptions.revinclude").equals(read(include, "getValue"))) { return false; }
					}
				}
			}
		}
		return true;
	}

	private static boolean byNameOrIdentifier(Object conditions) {
		List<String> searched = Arrays.asList(PageLists.get("prescriptions.patient").split(","));
		for (Object condition : tokens(conditions)) {
			for (Object value : tokens(condition)) {
				if (!searched.contains(read(value, "getChain"))) { return false; }
			}
		}
		return true;
	}

	private static Collection<?> parameters(Object search, String key) {
		for (Object entry : (Collection<?>) read(search, "getParameters")) {
			if (key.equals(((Map.Entry<?, ?>) entry).getKey())) { return (Collection<?>) ((Map.Entry<?, ?>) entry).getValue(); }
		}
		return Collections.emptyList();
	}

	private static List<?> tokens(Object conditions) { return (List<?>) read(conditions, "getValuesAsQueryTokens"); }

	/** Anything that cannot be read, for example after an upgrade of the FHIR module, ends the search. */
	private static Object read(Object from, String getter) {
		try { return from.getClass().getMethod(getter).invoke(from); }
		catch (ReflectiveOperationException | RuntimeException e) {
			throw new IllegalStateException("A FHIR search could not be read: " + getter, e);
		}
	}
}
