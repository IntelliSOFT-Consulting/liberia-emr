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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
	private static final Pattern VISIT = Pattern.compile("/rest/v1/visit(/search/[^/]*)?", Pattern.CASE_INSENSITIVE);
	private static final Pattern ENTRY = Pattern.compile("/rest/v1/(visit-)?queue-entry(/search/[^/]*)?", Pattern.CASE_INSENSITIVE);
	private static final Pattern ENTRY_OF_QUEUE = Pattern.compile("/rest/v1/queue/[^/]+/entry", Pattern.CASE_INSENSITIVE);
	/** One record, or what belongs to one patient. */
	private static final Pattern ONE = Pattern.compile("\\{(uuid|patientUuid)(:[^/]*)?}(\\.\\*)?/?$|/\\{patientUuid}/");

	/** What the laboratory app sends with its work list, and the two that page through any list. */
	private static final Set<String> LABORATORY = new HashSet<>(Arrays.asList("orderTypes", "v", "fulfillerStatus", "excludeCanceledAndExpired",
	    "excludeDiscontinueOrders", "activatedOnOrAfterDate", "activatedOnOrBeforeDate", "limit", "startIndex", "totalCount"));

	// What the pages ask for. A list over all patients holds no other property, at any level: see contains().
	private static final String VISITS = "uuid,patient:(uuid,identifiers:(identifier,uuid,identifierType:(name,uuid)),"
	        + "person:(age,display,gender,uuid,attributes:(value,attributeType:(uuid,display)))),visitType:(uuid,name,display),"
	        + "location:(uuid,name,display),startDatetime,stopDatetime";
	private static final String ACTIVE_VISITS = VISITS + ",encounters:(encounterDatetime,obs:(uuid,concept:(uuid,display),value))";
	private static final String PAST_ENTRIES = "uuid,display,queue,status,patient:(uuid,display,person,identifiers:(uuid,display,identifier,"
	        + "identifierType)),visit:(uuid,display,startDatetime,attributes:(uuid,display,value,attributeType)),priority,priorityComment,sortWeight,"
	        + "startedAt,endedAt,locationWaitingFor,queueComingFrom,providerWaitingFor";
	private static final String ENTRIES = PAST_ENTRIES.replace("visit:(", "previousQueueEntry,visit:(encounters:(uuid,display,diagnoses,"
	        + "encounterDatetime,encounterType,obs,encounterProviders,voided),");
	private static final String INPATIENT = "uuid,identifiers,voided,person:(uuid,display,gender,age,birthdate,birthtime,preferredName,"
	        + "preferredAddress,dead,deathDate)";
	private static final String BED_REQUESTS = "dispositionLocation,dispositionType,disposition,dispositionEncounter:full,patient:(" + INPATIENT
	        + "),dispositionObsGroup,visit";
	private static final String ADMISSIONS = "visit,patient:(" + INPATIENT.replace("identifiers", "identifiers:(uuid,display,identifier,identifierType)")
	        + "),encounterAssigningToCurrentInpatientLocation:(encounterDatetime),currentInpatientRequest:(dispositionLocation,dispositionType,"
	        + "disposition:(uuid,display),dispositionEncounter:(uuid,display),dispositionObsGroup:(uuid,display),visit:(uuid),patient:(uuid)),"
	        + "firstAdmissionOrTransferEncounter:(encounterDatetime),currentInpatientLocation";
	private static final String TESTS = "uuid,orderNumber,patient:(uuid,display,person:(uuid,display,age,birthdate,gender),identifiers),"
	        + "concept:(uuid,display),action,careSetting:(uuid,display,description,careSettingType),previousOrder,dateActivated,scheduledDate,"
	        + "dateStopped,autoExpireDate,encounter:(uuid,display),orderer:(uuid,display),orderReason,orderReasonNonCoded,"
	        + "orderType:(uuid,display,name,description,conceptClasses,parent),urgency,instructions,commentToFulfiller,display,fulfillerStatus,"
	        + "fulfillerComment,accessionNumber,specimenSource,laterality,clinicalHistory,frequency,numberOfRepeats";

	private static final Pattern PROPERTY = Pattern.compile("(\\w+)(?:\\s*:\\s*(\\(|\\w*))?");
	/** In any other list. The names that OpenMRS gives to what belongs to a visit, an encounter, or an observation. */
	private static final Pattern RECORD_PROPERTY = Pattern.compile("obs|obs(group|attoplevel)|\\w*(obs|observations?|encounters)|order|previousorder|"
	        + "\\w*(orders|ordergroups?)|diagnos[ei]s|\\w*(conditions?|allergies|procedures?|dispenses?)|groupmembers", Pattern.CASE_INSENSITIVE);

	private static final String CUSTOM = "custom:";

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
		boolean visits = VISIT.matcher(address).matches();
		boolean queue = ENTRY.matcher(address).matches();
		boolean below = ENTRY_OF_QUEUE.matcher(address).matches();
		if (!visits && !queue && !below) { return opens(request) && !named(request, address); }
		if (named(request, address)) { return false; }
		if (visits) { return !shows(request, only(request, "includeInactive") ? ACTIVE_VISITS : VISITS, true); }
		// Two of the three addresses list those who wait now: the one below a queue always, the older one unless it is told otherwise.
		boolean waiting = below || only(request, "isEnded")
		        || (address.toLowerCase().startsWith("/rest/v1/visit-") && request.getParameterValues("isEnded") == null);
		return !shows(request, waiting ? ENTRIES : PAST_ENTRIES, !below);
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
		        || !one(request, "activatedOnOrAfterDate") || !shows(request, TESTS, true)) {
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
		        && shows(request, pattern.endsWith("request") ? BED_REQUESTS : ADMISSIONS, false);
	}

	/** Exactly one value, which is not blank and not a list. */
	private static boolean one(HttpServletRequest request, String name) {
		String[] values = request.getParameterValues(name);
		return values != null && values.length == 1 && StringUtils.isNotBlank(values[0]) && values[0].indexOf(',') < 0;
	}

	private static boolean only(HttpServletRequest request, String name) {
		return one(request, name) && "false".equalsIgnoreCase(request.getParameter(name));
	}

	// --- representations --------------------------------------------------------------------------

	/** The prefix of a custom one is taken out wherever it stands, as RestServiceImpl.getRepresentation does. */
	private static String asRestReads(String representation) { return representation.replace(CUSTOM, ""); }

	/**
	 * Whether every representation of the request shows no more than a page does: a reference, or some of its properties.
	 *
	 * @param referenceByDefault whether this address shows references when it is not asked for a representation
	 */
	private static boolean shows(HttpServletRequest request, String page, boolean referenceByDefault) {
		String[] representations = request.getParameterValues("v");
		if (representations == null) { return referenceByDefault; }
		for (String representation : representations) {
			if (!"ref".equalsIgnoreCase(representation)
			        && !(representation.startsWith(CUSTOM) && contains(page, properties(asRestReads(representation))))) { return false; }
		}
		return true;
	}

	/** Each property that is asked for is one of the page, and shows no more than it does there. A reference always does. */
	private static boolean contains(String page, List<String> asked) {
		Map<String, String> sent = new HashMap<>();
		for (String property : properties(page)) { sent.put(name(property), shape(property)); }
		for (String property : asked) {
			if (property.isEmpty()) { continue; }
			String most = sent.get(name(property));
			String shape = shape(property);
			if (most == null) { return false; }
			if ("ref".equals(shape) || most.equals(shape)) { continue; }
			if (!most.startsWith("(") || !shape.startsWith("(") || !contains(most, properties(shape))) { return false; }
		}
		return true;
	}

	/** Split as ConversionUtil.getCustomRepresentationDescription does it. */
	private static List<String> properties(String representation) {
		String text = representation.startsWith("(") ? representation.substring(1) : representation;
		text = text.endsWith(")") ? text.substring(0, text.length() - 1) : text;
		List<String> properties = new ArrayList<>();
		int level = 0;
		int from = 0;
		for (int i = 0; i < text.length(); i++) {
			char c = text.charAt(i);
			if (c == '(') { level++; }
			else if (c == ')') { level--; }
			else if (c == ',' && level == 0) {
				properties.add(text.substring(from, i));
				from = i + 1;
			}
		}
		properties.add(text.substring(from));
		return properties;
	}

	private static String name(String property) { return property.split(":", 2)[0]; }

	/** The properties in brackets, or ref, full, or default, which is what REST makes of anything else. */
	private static String shape(String property) {
		String[] parts = property.split(":", 2);
		if (parts.length == 1) { return "default"; }
		if (parts[1].startsWith("(")) { return parts[1]; }
		return "ref".equalsIgnoreCase(parts[1]) || "full".equalsIgnoreCase(parts[1]) ? parts[1].toLowerCase() : "default";
	}

	/** Whether a custom representation of any other list names clinical records. */
	private static boolean opens(HttpServletRequest request) {
		String[] representations = request.getParameterValues("v");
		if (representations == null) { return false; }
		for (String representation : representations) {
			if (!representation.startsWith(CUSTOM)) { continue; }
			Matcher property = PROPERTY.matcher(asRestReads(representation));
			while (property.find()) {
				String name = property.group(1).toLowerCase();
				String as = property.group(2) == null ? "" : property.group(2).toLowerCase();
				if (RECORD_PROPERTY.matcher(name).matches()) { return true; }
				// An encounter or a visit that is not cut down to some of its properties.
				if ((name.endsWith("encounter") || name.equals("visit")) && !"(".equals(as) && !"ref".equals(as)) { return true; }
			}
		}
		return false;
	}
}
