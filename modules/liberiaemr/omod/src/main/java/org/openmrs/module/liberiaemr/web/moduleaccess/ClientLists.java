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

import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.servlet.http.HttpServletRequest;
import org.apache.commons.lang3.StringUtils;
import org.openmrs.OrderType;
import org.openmrs.TestOrder;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.moduleaccess.ClientSearches;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.util.PrivilegeConstants;

/**
 * Lists of clinical records over REST name one patient (LE-699). See {@link ClientSearches} for FHIR.
 *
 * <p>The pages that list records of all patients keep their own list, described below as the page asks for it: the
 * laboratory work list, the queues, the active visits, and the wards. A page that asks for something else after an
 * upgrade is answered with 403. Then compare its request with the one here.
 */
final class ClientLists {
	/** The resources that list records, also through {@code /{resource}/search/{handler}}. */
	private static final Pattern RECORDS = Pattern.compile("/rest/v1/(obs|encounter|order)(/search/[^/]*)?", Pattern.CASE_INSENSITIVE);
	private static final Pattern EMRAPI = Pattern.compile("/rest/.*/?emrapi/(patientdiagnoses|patientuniquediagnoses|encounter|encounter/active)");
	private static final Pattern WARD = Pattern.compile("/rest/.*/?emrapi/inpatient/(request|admission)");
	/** These return records of the patient that they are asked for, and of nobody else. */
	private static final Pattern BY_PATIENT = Pattern.compile("/rest/v1/(obs|encounter|order|visit|obstree|procedure|medicationdispense|"
	        + "queue-entry|visit-queue-entry|attachment)(/search/[^/]*)?", Pattern.CASE_INSENSITIVE);
	private static final Pattern BY_PATIENT_UUID = Pattern.compile("/rest/v1/(patientdiagnoses|condition)", Pattern.CASE_INSENSITIVE);
	/** One record, or what belongs to one patient. */
	private static final Pattern ONE = Pattern.compile("\\{(uuid|patientUuid)(:[^/]*)?}(\\.\\*)?/?$|/\\{patientUuid}/");

	/** What the laboratory app sends with its work list, and the two that page through any list. */
	private static final Set<String> LABORATORY = new HashSet<>(Arrays.asList("orderTypes", "v", "fulfillerStatus", "excludeCanceledAndExpired",
	    "excludeDiscontinueOrders", "activatedOnOrAfterDate", "activatedOnOrBeforeDate", "limit", "startIndex", "totalCount"));

	private static final Pattern PROPERTY = Pattern.compile("(\\w+)(?:\\s*:\\s*(\\(|\\w*))?");
	private static final Pattern RECORD_PROPERTY = Pattern.compile("obs\\w*|\\w*(obs|observations|encounters|orders|diagnoses)", Pattern.CASE_INSENSITIVE);
	/** An encounter with all it holds. */
	private static final String WHOLE = "a whole encounter";

	private ClientLists() { }

	/**
	 * Whether this request lists clinical records without naming one patient, and is not the list of a page.
	 *
	 * @param address the address as Spring read it
	 * @param pattern the pattern that it matched
	 */
	static boolean refused(HttpServletRequest request, String address, String pattern) {
		boolean search = address.toLowerCase().matches("/rest/v1/[^/]+/search/[^/]+") && pattern.contains("/search/{");
		if (!search && !Arrays.asList("GET", "HEAD").contains(request.getMethod())) { return false; }
		if (!search && ONE.matcher(pattern).find()) { return false; }
		return lists(request, address, pattern) && !ModulePrivileges.own(ClientSearches.ALL_PATIENTS);
	}

	private static boolean lists(HttpServletRequest request, String address, String pattern) {
		if (RECORDS.matcher(address).matches()) { return !named(request, address) && !laboratory(request, address); }
		if (EMRAPI.matcher(pattern).matches()) { return !one(request, pattern.contains("diagnoses") ? "patient" : "patientUuid"); }
		if (WARD.matcher(pattern).matches()) { return !one(request, "patients") && !ward(request, pattern); }
		Set<String> opened = opened(request);
		boolean visits = address.equalsIgnoreCase("/rest/v1/visit");
		boolean queue = address.equalsIgnoreCase("/rest/v1/queue-entry");
		boolean entries = queue || address.equalsIgnoreCase("/rest/v1/visit-queue-entry");
		// Only these show a visit with its encounters when they are asked for everything.
		if ((visits || entries) && "full".equalsIgnoreCase(request.getParameter("v"))) { opened.add(WHOLE); }
		if (opened.isEmpty() || named(request, address)) { return false; }
		if (visits) { return !only(request, "includeInactive") || !within(opened, "encounters", "obs"); }
		if (entries) {
			// The older address lists those who wait unless it is told otherwise.
			boolean waiting = only(request, "isEnded") || (!queue && request.getParameterValues("isEnded") == null);
			return !waiting || !within(opened, "encounters", "obs", "diagnoses");
		}
		return true;
	}

	private static boolean named(HttpServletRequest request, String address) {
		if (BY_PATIENT_UUID.matcher(address).matches()) { return one(request, "patientUuid"); }
		if (!BY_PATIENT.matcher(address).matches()) { return false; }
		if (request.getParameterValues("patient") != null) { return one(request, "patient"); }
		// An encounter has one patient. Only these two read it.
		return address.toLowerCase().matches("/rest/v1/(obs|medicationdispense)") && one(request, "encounter");
	}

	/** Tests ordered for all patients since a day. The laboratory app shows them to those who hold Manage Laboratory. */
	private static boolean laboratory(HttpServletRequest request, String address) {
		if (!address.equalsIgnoreCase("/rest/v1/order") || !ModulePrivileges.own("Manage Laboratory")
		        || !LABORATORY.containsAll(request.getParameterMap().keySet()) || !one(request, "orderTypes")
		        || !one(request, "activatedOnOrAfterDate") || !opened(request).isEmpty()) {
			return false;
		}
		try {
			OrderType type = Context.getOrderService().getOrderTypeByUuid(request.getParameter("orderTypes"));
			return type != null && TestOrder.class.isAssignableFrom(type.getJavaClass());
		}
		catch (RuntimeException e) { return false; }
	}

	/** Who is admitted now, or waits for a bed, for those who may open the page of the wards. */
	private static boolean ward(HttpServletRequest request, String pattern) {
		String[] discharged = request.getParameterValues("includeDischarged");
		return (ModulePrivileges.own("Get Admission Locations") || ModulePrivileges.own("Get Beds"))
		        && (discharged == null || only(request, "includeDischarged"))
		        // A request for a bed is shown with the encounter that asks for it.
		        && (pattern.endsWith("request") ? within(opened(request), WHOLE) : opened(request).isEmpty());
	}

	/** Exactly one value, which is not blank and not a list. */
	private static boolean one(HttpServletRequest request, String name) {
		String[] values = request.getParameterValues(name);
		return values != null && values.length == 1 && StringUtils.isNotBlank(values[0]) && values[0].indexOf(',') < 0;
	}

	private static boolean only(HttpServletRequest request, String name) {
		return one(request, name) && "false".equalsIgnoreCase(request.getParameter(name));
	}

	private static boolean within(Set<String> opened, String... allowed) { return Arrays.asList(allowed).containsAll(opened); }

	/**
	 * The properties of a custom representation that hold clinical records, in lower case. An encounter that is named with
	 * a few of its own properties is not one of them.
	 */
	static Set<String> opened(HttpServletRequest request) {
		Set<String> opened = new TreeSet<>();
		String representation = request.getParameter("v");
		if (representation == null || !representation.startsWith("custom:")) { return opened; }
		// REST takes every one of these out, not only the first.
		Matcher property = PROPERTY.matcher(representation.replace("custom:", ""));
		while (property.find()) {
			String name = property.group(1).toLowerCase();
			String as = property.group(2) == null ? "" : property.group(2).toLowerCase();
			if (RECORD_PROPERTY.matcher(name).matches()) { opened.add(name); }
			boolean whole = name.matches("\\w*encounters?") ? !"(".equals(as) && !"ref".equals(as) : "visit".equals(name) && "full".equals(as);
			if (whole) { opened.add(WHOLE); }
		}
		return opened;
	}
}
