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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import javax.servlet.Filter;
import javax.servlet.FilterChain;
import javax.servlet.FilterConfig;
import javax.servlet.ServletException;
import javax.servlet.ServletOutputStream;
import javax.servlet.ServletRequest;
import javax.servlet.ServletResponse;
import javax.servlet.WriteListener;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletResponseWrapper;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.api.context.Context;
import org.openmrs.api.context.ContextAuthenticationException;
import org.openmrs.module.liberiaemr.moduleaccess.ClientSearches;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterViewPrivilege;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessGuard;
import org.openmrs.module.liberiaemr.moduleaccess.ModuleAccessInstaller;
import org.openmrs.module.liberiaemr.moduleaccess.ModulePrivileges;
import org.openmrs.module.liberiaemr.moduleaccess.NestedRecords;
import org.openmrs.util.PrivilegeConstants;

/**
 * Visit representations, records nested in an encounter, and FHIR reads do not enter the encounter,
 * observation, or order service advice. This filter applies that same decision to those paths, and
 * only for a matrix role. Any other REST resource can hold such records inside its own: they are decided by
 * {@link NestedRecords}. The encounter type's view privilege is applied to both, for every user.
 * Triage and Vitals stay because their ownership is excluded. Other URLs are not read.
 */
public class ClinicalResponseFilter implements Filter {
	private static final Log log = LogFactory.getLog(ClinicalResponseFilter.class);
	private static final Pattern FHIR = Pattern.compile("/(?:" + NoStoreFilter.FHIR_PATH + ")(?:[/;]|$)");
	/** The encounter resource and its subresources, not encountertype or encounterrole. */
	private static final Pattern ENCOUNTER = Pattern.compile("/ws/rest/v1/encounter(/|$)");
	/**
	 * The obs list and one obs, not subresources such as {@code /obs/{uuid}/value}. REST drops a
	 * result whose resource privilege (Get Observations) is missing while it renders, after the
	 * service call has released its proxy, so the read is held until rendering finishes.
	 */
	private static final Pattern OBSERVATION = Pattern.compile("/ws/rest/v1/obs(/[^/]+)?/?$");
	/** The orders and one order, not subresources such as {@code /order/{uuid}/fulfillerdetails}. */
	private static final Pattern ORDER = Pattern.compile("/ws/rest/v1/order(/[^/]+)?/?$");
	/** Diagnoses on their own, and the emrapi visits that carry them. Get Diagnoses is checked again while these render. */
	private static final Pattern DIAGNOSIS = Pattern
	        .compile("/ws/rest/.*/(patientdiagnoses|patientuniquediagnoses|emrapi/patient/[^/]+/visit)([/.]|$)");
	private static final Pattern FILE = Pattern.compile("/ws/rest/v1/(attachment/[^/]+/bytes|obs/[^/]+/value)$");
	/** The two resources whose nested encounters, observations, and orders are all decided here. */
	private static final Pattern ANSWERS = Pattern.compile("/ws/rest/v1/(encounter|visit)(/|$)");
	/** The service decides this resource's observations. Their representation has no uuid. */
	private static final Pattern OBS_TREE = Pattern.compile("/ws/rest/v1/obstree([/.]|$)");
	private static final Pattern FHIR_RESOURCE = Pattern.compile("/(Encounter|Observation|DiagnosticReport)(?:[/;$]|$)");
	private static final Pattern CAPABILITIES = Pattern.compile("/(?:" + NoStoreFilter.FHIR_PATH + ")(?:/R[34])?/metadata");
	/** Not served, see {@link RestAddresses}. The records there would not be recognised here. */
	private static final Pattern BELOW_A_VALUE = Pattern.compile("/rest/v1/form/[^/]+/resource/[^/]+/value/+[^/]");
	private static final Pattern SVG = Pattern.compile("(?i)\\s*image/svg\\+xml\\s*(;.*)?");
	private static final String CUSTOM = "custom:";
	private static final String PATH_REFUSED = "{\"error\":{\"message\":\"[A custom representation names one property at a "
	        + "time. a.b and a[0] are not supported]\",\"code\":\"\",\"detail\":\"\"}}";
	/** The allergies of an encounter, and whether a patient has any. REST shows either only when it is asked by name. */
	private static final Pattern ALLERGIES = Pattern.compile("\\b(allergies|allergyStatus)\\b", Pattern.CASE_INSENSITIVE);
	private static final String ALLERGIES_REFUSED = "{\"error\":{\"message\":\"[Privileges required: "
	        + PrivilegeConstants.GET_ALLERGIES + "]\",\"code\":\"\",\"detail\":\"\"}}";
	private static final String TOO_MANY = "{\"error\":{\"message\":\"[The search finds too many encounters. Name a patient.]\","
	        + "\"code\":\"\",\"detail\":\"\"}}";
	private static final String NO_PATIENT = "{\"resourceType\":\"OperationOutcome\",\"issue\":[{\"severity\":\"error\",\"code\":\"forbidden\","
	        + "\"diagnostics\":\"" + ClientSearches.MESSAGE + "\"}]}";
	private final ModuleAccessGuard guard = new ModuleAccessGuard();

	@Override
	public void init(FilterConfig filterConfig) { }

	@Override
	public void destroy() { }

	@Override
	public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		HttpServletRequest http = (HttpServletRequest) request;
		FilterMarks.ran(request, ClinicalResponseFilter.class);
		if (namesAPath(http)) {
			refuse((HttpServletResponse) response, HttpServletResponse.SC_BAD_REQUEST, PATH_REFUSED);
			return;
		}
		boolean allergies = namesAllergies(http);
		boolean signedIn = allergies && Context.isAuthenticated();
		if (signedIn && !readsAllergies()) {
			refuse((HttpServletResponse) response, HttpServletResponse.SC_FORBIDDEN, ALLERGIES_REFUSED);
			return;
		}
		if (BELOW_A_VALUE.matcher(String.valueOf(resolved(http))).find()) {
			RestAddresses.refuse((HttpServletResponse) response, HttpServletResponse.SC_NOT_FOUND, "Not found");
			return;
		}
		if (describesTheServer(http)) {
			chain.doFilter(request, response);
			return;
		}
		if (isFhir(http.getRequestURI()) || isFhir(resolved(http))) {
			// FHIR reads the address as it was written.
			String written = String.valueOf(http.getRequestURI()).substring(http.getContextPath() == null ? 0 : http.getContextPath().length());
			if (closed(http, resolved(http)) || closed(http, written)) {
				noPatient((HttpServletResponse) response, false);
				return;
			}
		}
		RequestUserContext own = RequestUserContext.begin();
		try {
			// REST signs a caller in further inside, from the header of the request, so that one is asked afterwards.
			if (allergies && !signedIn) { filterAllergies(http, (HttpServletResponse) response, chain); }
			else { filter(http, response, chain); }
		}
		finally { RequestUserContext.end(own); }
	}

	private void filterAllergies(HttpServletRequest http, HttpServletResponse response, FilterChain chain)
	        throws IOException, ServletException {
		Buffer buffer = new Buffer(response);
		filter(http, buffer, chain);
		byte[] rendered = buffer.bytes();
		if (response.getStatus() < HttpServletResponse.SC_BAD_REQUEST && !readsAllergies()) {
			response.setStatus(HttpServletResponse.SC_FORBIDDEN);
			byte[] message = ALLERGIES_REFUSED.getBytes(StandardCharsets.UTF_8);
			write(response, isGzip(rendered) ? gzip(message) : message);
		}
		else { write(response, rendered); }
	}

	/**
	 * A custom representation names one property at a time, with its own properties in brackets. REST would also
	 * accept {@code a.b} and {@code a[0]}. No app of the distribution asks for that, so it is refused for everyone.
	 */
	static boolean namesAPath(HttpServletRequest request) {
		return customRepresentation(request, custom -> custom.indexOf('.') >= 0 || custom.indexOf('[') >= 0);
	}

	/** Allergies, or the allergy status, inside another record. They need Get Allergies as the allergies themselves do. */
	static boolean namesAllergies(HttpServletRequest request) {
		return customRepresentation(request, custom -> ALLERGIES.matcher(custom).find());
	}

	private static boolean customRepresentation(HttpServletRequest request, Predicate<String> asks) {
		if (!isRest(request.getRequestURI()) && !isRest(resolved(request))) { return false; }
		String[] representations = request.getParameterValues("v");
		if (representations == null) { return false; }
		for (String representation : representations) {
			if (representation.startsWith(CUSTOM) && asks.test(asRestReads(representation))) { return true; }
		}
		return false;
	}

	/**
	 * A representation, or a query that holds one, as REST reads it: {@code RestServiceImpl.getRepresentation} takes out
	 * the prefix wherever it stands, once and in this case only. Search a representation only after this.
	 */
	static String asRestReads(String representation) { return representation.replace(CUSTOM, ""); }

	private static boolean readsAllergies() {
		boolean opened = false;
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			return Context.hasPrivilege(PrivilegeConstants.GET_ALLERGIES);
		}
		catch (RuntimeException e) {
			return false;
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	private static void refuse(HttpServletResponse response, int status, String body) throws IOException {
		response.setStatus(status);
		response.setContentType("application/json;charset=UTF-8");
		write(response, body.getBytes(StandardCharsets.UTF_8));
	}

	private void filter(HttpServletRequest http, ServletResponse response, FilterChain chain) throws IOException, ServletException {
		// Emrapi answers below any other resource. What it is asked for is then not that resource.
		boolean emrapi = SensitiveValueFilter.emrapi(resolved(http));
		boolean clinical = !emrapi && (interesting(http.getRequestURI()) || interesting(resolved(http)));
		boolean diagnosis = !clinical && (isDiagnosis(http.getRequestURI()) || isDiagnosis(resolved(http)));
		boolean hold = clinical || diagnosis;
		// Any other REST resource can reach an encounter or a visit, by its representation or as it is.
		boolean nested = !clinical && (nests(http.getRequestURI()) || nests(resolved(http)));
		if (hasAnswers(resolved(http))) { ModuleAccessGuard.holdReadsWithAnswers(); }
		else if (hold) { ModuleAccessGuard.holdReads(); }
		boolean orders = showsOrders(http);
		if (orders) { ModuleAccessGuard.allowOrders(isOrder(resolved(http))); }
		boolean fhir = isFhir(http.getRequestURI()) || isFhir(resolved(http));
		if (fhir) { ClientSearches.begin(); }
		try {
		if (!clinical && !nested) {
			chain.doFilter(http, response);
			return;
		}
		Buffer buffer = clinical ? new Buffer((HttpServletResponse) response) : new FileOrRecords((HttpServletResponse) response);
		chain.doFilter(http, buffer);
		byte[] rendered = buffer.bytes();
		if (buffer.sent()) { return; }
		boolean file = FileOrRecords.declared(buffer.getContentType());
		byte[] decided = RequestUserContext.readerLeft() ? null : decide(http, rendered, clinical, file, drawing(buffer.getContentType()));
		HttpServletResponse answer = (HttpServletResponse) response;
		// Asked again, because every decision above was made for the user of the session at that moment.
		if (decided == null || RequestUserContext.readerLeft()) { RequestUserContext.refuse(answer, isGzip(rendered)); }
		else if (ModuleAccessGuard.foundTooMany()) { instead(answer, HttpServletResponse.SC_BAD_REQUEST, TOO_MANY, isGzip(rendered)); }
		else if (ClientSearches.refused()) { noPatient(answer, isGzip(rendered)); }
		else if (nested && file && rendered.length == 0 && "HEAD".equals(http.getMethod())) { ((FileOrRecords) buffer).tellLength(); }
		else {
			// The decision is written in UTF-8, whatever the caller asked for.
			if (decided != rendered && ClinicalJson.wide(isGzip(rendered) ? gunzip(rendered) : rendered)) {
				answer.setContentType("application/json;charset=UTF-8");
			}
			write(answer, decided);
		}
		}
		finally {
			if (fhir) { ClientSearches.end(); }
			if (hold || orders) { ModuleAccessGuard.releaseHeld(); }
		}
	}

	private static boolean closed(HttpServletRequest request, String path) {
		// The parameters are not touched otherwise: that would read a form body before FHIR does.
		return ClientSearches.closed(request.getMethod(), path, () -> request.getParameterMap().keySet());
	}

	private static void noPatient(HttpServletResponse answer, boolean compressed) throws IOException {
		answer.setContentType("application/fhir+json;charset=UTF-8");
		instead(answer, HttpServletResponse.SC_FORBIDDEN, NO_PATIENT, compressed);
	}

	/** A message in place of the answer that was rendered. */
	private static void instead(HttpServletResponse answer, int status, String text, boolean compressed) throws IOException {
		answer.setStatus(status);
		byte[] message = text.getBytes(StandardCharsets.UTF_8);
		write(answer, compressed ? gzip(message) : message);
	}

	private static boolean drawing(String contentType) { return contentType != null && SVG.matcher(contentType).matches(); }

	private byte[] decide(HttpServletRequest http, byte[] rendered, boolean clinical, boolean file, boolean drawing) {
		boolean compressed = isGzip(rendered);
		if (!clinical) {
			byte[] text = compressed ? gunzip(rendered) : rendered;
			if (!ClinicalJson.mayNest(text) || (file && !ClinicalJson.document(text))) { return rendered; }
			if (drawing && ClinicalJson.drawing(text)) { return rendered; }
		}
		byte[] body = applyViewPrivilege(http, rendered);
		if (!matrix()) { return body; }
		byte[] plain = compressed ? gunzip(body) : body;
		if ((hasAnswers(resolved(http)) || showsOrders(http)) && !ModulePrivileges.own(PrivilegeConstants.GET_PROVIDERS)) {
			byte[] named = ClinicalJson.nameProviders(plain);
			if (named != plain) {
				plain = named;
				body = compressed ? gzip(named) : named;
			}
		}
		if (!clinical && !ModuleAccessGuard.showsOrders()) {
			byte[] filtered = authorizeNested(plain);
			return filtered == plain ? body : compressed ? gzip(filtered) : filtered;
		}
		if (undecided(http)) { plain = ClinicalJson.empty(plain); }
		byte[] filtered = authorize(plain, clinical ? this::keep : this::keepWithOrder);
		return compressed ? gzip(filtered) : filtered;
	}

	/** What a resource outside this filter's own list renders inside its records. */
	private byte[] authorizeNested(byte[] plain) {
		boolean opened = false;
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			NestedRecords records = new NestedRecords(guard);
			return ClinicalJson.filterNested(plain, new ClinicalJson.NestedRule() {
				@Override
				public Set<String> readable(ClinicalJson.Nested kind, Set<String> uuids) {
					switch (kind) {
						case ENCOUNTER: return records.encounters(uuids);
						case OBSERVATION: return records.observations(uuids);
						case ORDER: return records.orders(uuids);
						case DIAGNOSIS: return records.diagnoses(uuids);
						case PREVIOUS_VERSION: return records.previousVersions(uuids);
						default: return Collections.emptySet();
					}
				}

				@Override
				public String date(String uuid) { return records.date(uuid); }
			}, !withoutEncounters());
		}
		catch (RuntimeException e) {
			log.warn("Nested record filter failed closed", e);
			return ClinicalJson.empty(plain);
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	/**
	 * Visit embeds encounters directly. An encounter embeds observations and orders that the service
	 * guard does not decide one by one. FHIR DAOs query Hibernate and skip the service guard. An obs
	 * read needs its proxy through rendering, and its group members are decided here.
	 */
	static boolean interesting(String uri) {
		if (uri == null) { return false; }
		return isFhir(uri) || uri.contains("/ws/rest/v1/visit")
		        || ENCOUNTER.matcher(uri).find()
		        || OBSERVATION.matcher(uri).find();
	}

	private static boolean isFhir(String uri) { return uri != null && FHIR.matcher(uri).find(); }

	/** A FHIR search that could not be decided before it was counted gives a role without Get Encounters nothing. */
	private static boolean undecided(HttpServletRequest request) {
		String uri = resolved(request);
		Matcher resource = uri == null ? null : FHIR_RESOURCE.matcher(uri);
		return resource != null && resource.find() && ModuleAccessInstaller.undecided(resource.group(1)) && withoutEncounters();
	}

	private static boolean withoutEncounters() { return !ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS); }

	/** Only for the path that the container dispatches on, because the renderer is given privileges for it. */
	static boolean hasAnswers(String uri) { return uri != null && ANSWERS.matcher(uri).find() && !SensitiveValueFilter.emrapi(uri); }

	/**
	 * Every REST address that can answer with a patient's records, except the observation tree, whose service decides
	 * it, and the content of a file.
	 */
	static boolean nests(String uri) {
		if (uri == null || !isRest(uri) || !SensitiveValueFilter.covers(uri)) { return false; }
		return SensitiveValueFilter.emrapi(uri) || (!OBS_TREE.matcher(uri).find() && !FILE.matcher(uri).find());
	}

	static boolean isDiagnosis(String uri) { return uri != null && DIAGNOSIS.matcher(uri).find(); }

	/**
	 * Reads that may show orders to a role with Read Module Orders: one order, the orders of one patient, and
	 * observations with the order they answer. A list over all patients is a work list, which is not included.
	 */
	static boolean showsOrders(HttpServletRequest request) {
		String uri = resolved(request);
		if (uri == null || !"GET".equals(request.getMethod())) { return false; }
		if (OBSERVATION.matcher(uri).find()) { return true; }
		Matcher order = ORDER.matcher(uri);
		// Blank by the same rule as in the order search, which then lists all patients.
		String patient = request.getParameter("patient");
		return order.find() && (order.group(1) != null || StringUtils.isNotBlank(patient));
	}

	private static boolean isOrder(String uri) { return uri != null && ORDER.matcher(uri).find(); }

	private static boolean isRest(String uri) { return uri != null && uri.contains("/ws/rest/"); }

	/** The path the container dispatches on, decoded and normalized. The raw URI may be written differently. */
	static String resolved(HttpServletRequest request) {
		String servlet = request.getServletPath();
		String info = request.getPathInfo();
		return servlet == null && info == null ? null : (servlet == null ? "" : servlet) + (info == null ? "" : info);
	}

	/**
	 * What the FHIR server supports, which holds no record and which a visitor may read, in any format. FHIR reads the
	 * path as it was written and the container as it resolved it, so both must be exactly this one. A request that
	 * names a page of a search is not a question about the server.
	 */
	static boolean describesTheServer(HttpServletRequest request) {
		String path = resolved(request);
		return path != null && CAPABILITIES.matcher(path).matches()
		        && ((request.getContextPath() == null ? "" : request.getContextPath()) + path).equals(request.getRequestURI())
		        && request.getParameter("_getpages") == null;
	}

	private byte[] authorize(byte[] plain, ClinicalJson.Keeper keeper) {
		boolean opened = false;
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			return ClinicalJson.filter(plain, keeper);
		}
		catch (RuntimeException e) {
			log.warn("Clinical response filter failed closed", e);
			ClinicalJson.Keeper none = (kind, uuid, formUuid, typeUuid) -> false;
			return ClinicalJson.filter(plain, none);
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	/** The body as it is, unless it holds a record of an encounter type the caller may not view. */
	private static byte[] applyViewPrivilege(HttpServletRequest request, byte[] body) {
		// Only the path the container dispatched on may relax this.
		String uri = resolved(request);
		boolean emrapi = SensitiveValueFilter.emrapi(uri);
		if (body.length == 0 || (uri != null && !emrapi && OBS_TREE.matcher(uri).find())) { return body; }
		boolean opened = false;
		boolean compressed = isGzip(body);
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			Set<String> refusedTypes = EncounterViewPrivilege.refusedTypes();
			if (refusedTypes.isEmpty()) { return body; }
			byte[] plain = compressed ? gunzip(body) : body;
			// The encounter and obs resources return what their service decided.
			byte[] filtered = ClinicalJson.filterViews(plain, refusedTypes, EncounterViewPrivilege::viewable,
			    uri != null && !emrapi && (ENCOUNTER.matcher(uri).find() || OBSERVATION.matcher(uri).find()),
			    !ModuleAccessInstaller.anyUndecided());
			if (filtered == plain) { return body; }
			return compressed ? gzip(filtered) : filtered;
		}
		catch (RuntimeException e) {
			log.warn("Encounter view filter failed closed", e);
			byte[] empty = ClinicalJson.empty(compressed ? gunzip(body) : body);
			return compressed ? gzip(empty) : empty;
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	private boolean matrix() {
		boolean opened = false;
		try {
			if (!Context.isSessionOpen()) {
				Context.openSession();
				opened = true;
			}
			return ModulePrivileges.matrixRole();
		}
		catch (RuntimeException e) {
			// Unknown caller: filter, so a protected payload is not returned unread.
			return true;
		}
		finally {
			if (opened) {
				try { Context.closeSession(); }
				catch (RuntimeException ignored) { }
			}
		}
	}

	/** An order of a readable module keeps the uuid and the visit of its encounter, which the order list needs. */
	private boolean keepWithOrder(String kind, String uuid, String formUuid, String typeUuid) {
		return ClinicalJson.VISIT_ONLY.equals(kind) || keep(kind, uuid, formUuid, typeUuid);
	}

	private boolean keep(String kind, String uuid, String formUuid, String typeUuid) {
		if (ClinicalJson.VISIT_ONLY.equals(kind)) { return false; }
		try {
			boolean hadEncounters = ModulePrivileges.own(PrivilegeConstants.GET_ENCOUNTERS);
			boolean hadObservations = ModulePrivileges.own(PrivilegeConstants.GET_OBS);
			boolean hadOrders = ModulePrivileges.own(PrivilegeConstants.GET_ORDERS);
			if (("Encounter".equals(kind) || "Observation".equals(kind) || "DiagnosticReport".equals(kind)) && !hadEncounters
			        && ModuleAccessInstaller.undecided(kind)) {
				return false;
			}
			if ("DiagnosticReport".equals(kind)) { return uuid != null && guard.keepStoredReport(uuid, ModulePrivileges.current()); }
			// Two kinds that matter only to a role without Get Encounters of its own. It may read the record around
			// this one and not the encounter that this one names or was recorded in.
			if ("encounterReference".equals(kind) || "looseObs".equals(kind)) {
				if (hadEncounters) { return true; }
				return uuid != null && keep("looseObs".equals(kind) ? "obs" : "encounter", uuid, null, null);
			}
			if ("encounter".equals(kind) || "Encounter".equals(kind)) {
				// The payload may leave out the form, and then its type alone does not say which module it is.
				if ((formUuid != null || typeUuid != null) && (hadEncounters || uuid == null)) {
					Encounter probe = new Encounter();
					if (formUuid != null) {
						org.openmrs.Form form = new org.openmrs.Form();
						form.setUuid(formUuid);
						probe.setForm(form);
					}
					if (typeUuid != null) {
						org.openmrs.EncounterType type = new org.openmrs.EncounterType();
						type.setUuid(typeUuid);
						probe.setEncounterType(type);
					}
					return guard.keepEncounter(probe, ModulePrivileges.current(), hadEncounters);
				}
				Encounter encounter = uuid == null ? null : Context.getEncounterService().getEncounterByUuid(uuid);
				return encounter != null && guard.keepEncounter(encounter, ModulePrivileges.current(), hadEncounters);
			}
			if ("obs".equals(kind) || "Observation".equals(kind) || "Immunization".equals(kind)) {
				if ("Immunization".equals(kind)) {
					Encounter encounter = uuid == null ? null : Context.getEncounterService().getEncounterByUuid(uuid);
					if (encounter != null) {
						return guard.keepEncounter(encounter, ModulePrivileges.current(), hadEncounters);
					}
				}
				Obs obs = uuid == null ? null : Context.getObsService().getObsByUuid(uuid);
				return obs != null && guard.keepObservation(obs, ModulePrivileges.current(), hadObservations);
			}
			if ("order".equals(kind) || "MedicationRequest".equals(kind) || "ServiceRequest".equals(kind)
			        || "ProcedureRequest".equals(kind)) {
				Order order = uuid == null ? null : Context.getOrderService().getOrderByUuid(uuid);
				return order != null && guard.keepOrder(order, ModulePrivileges.current(), hadOrders);
			}
			if ("diagnosis".equals(kind) || "Condition".equals(kind)) {
				Boolean kept = uuid == null ? null : guard.keepStoredDiagnosis(uuid, ModulePrivileges.current(),
				    ModulePrivileges.own(PrivilegeConstants.GET_DIAGNOSES));
				// A Condition that is not an encounter diagnosis is a problem-list entry, outside the modules.
				return kept == null ? uuid != null && "Condition".equals(kind) : kept;
			}
			if ("MedicationDispense".equals(kind)) {
				return org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.PHARMACY
				        .allows(ModulePrivileges.current(), org.openmrs.module.liberiaemr.moduleaccess.ModuleAccess.Access.READ);
			}
		}
		catch (RuntimeException e) {
			return false;
		}
		return true;
	}

	static void write(HttpServletResponse response, byte[] body) throws IOException {
		response.setContentLength(body.length);
		response.getOutputStream().write(body);
	}

	static boolean isGzip(byte[] body) {
		return body != null && body.length > 2 && (body[0] & 0xff) == 0x1f && (body[1] & 0xff) == 0x8b;
	}

	static byte[] gunzip(byte[] body) {
		try (GZIPInputStream in = new GZIPInputStream(new ByteArrayInputStream(body));
		        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
			byte[] chunk = new byte[4096];
			int read;
			while ((read = in.read(chunk)) >= 0) { out.write(chunk, 0, read); }
			return out.toByteArray();
		}
		catch (IOException e) {
			return "{\"results\":[]}".getBytes(StandardCharsets.UTF_8);
		}
	}

	static byte[] gzip(byte[] body) {
		try (ByteArrayOutputStream out = new ByteArrayOutputStream(); GZIPOutputStream zip = new GZIPOutputStream(out)) {
			zip.write(body);
			zip.finish();
			return out.toByteArray();
		}
		catch (IOException e) {
			return body;
		}
	}

	static class Buffer extends HttpServletResponseWrapper {
		private final ByteArrayOutputStream body = new ByteArrayOutputStream();
		private PrintWriter writer;

		Buffer(HttpServletResponse response) { super(response); }

		@Override
		public ServletOutputStream getOutputStream() {
			return new ServletOutputStream() {
				@Override
				public void write(int b) { body.write(b); }
				@Override
				public void write(byte[] bytes, int from, int length) { body.write(bytes, from, length); }
				public boolean isReady() { return true; }
				public void setWriteListener(WriteListener writeListener) { throw notLater(); }
			};
		}

		/** An answer is decided when the chain returns, so nothing can be written after that. */
		static IllegalStateException notLater() { return new IllegalStateException("This response cannot be written asynchronously"); }

		/** Starts again, as the response itself does. That one refuses when the caller has a part of the answer already. */
		@Override
		public void reset() {
			super.reset();
			clear();
		}

		@Override
		public void resetBuffer() {
			super.resetBuffer();
			clear();
		}

		/** The writer stays in use, so what it has not passed on yet is taken out of it first. */
		void clear() {
			if (writer != null) { writer.flush(); }
			body.reset();
		}

		@Override
		public PrintWriter getWriter() {
			if (writer == null) { writer = new PrintWriter(new OutputStreamWriter(body, StandardCharsets.UTF_8), false); }
			return writer;
		}

		@Override
		public void flushBuffer() throws IOException { }

		@Override
		public void setContentLength(int len) { }

		public void setContentLengthLong(long len) { }

		byte[] bytes() {
			if (writer != null) { writer.flush(); }
			return body.toByteArray();
		}

		/** Whether the answer went to the caller while it was written. */
		boolean sent() { return false; }
	}

	/**
	 * Holds an answer that can hold records, and sends a file on while it is written. An answer is a file when its content
	 * type says so and its first byte agrees: JSON and XML are held whatever the content type is, or when there is none.
	 */
	static final class FileOrRecords extends Buffer {
		private static final Pattern FILE_TYPE = Pattern.compile("(?i)\\s*(image|audio|video|font)/.*|\\s*application/(pdf|octet-stream|"
		        + "force-download|zip|gzip|x-gzip|msword|rtf|vnd\\.(ms-|openxmlformats-|oasis\\.)).*|\\s*text/csv.*");
		private PrintWriter text;
		private ServletOutputStream caller;
		private boolean held;
		/** While a writer gives up the text of an answer that starts again. */
		private boolean dropped;
		private long length = -1;

		FileOrRecords(HttpServletResponse response) { super(response); }

		static boolean declared(String contentType) { return contentType != null && FILE_TYPE.matcher(contentType).matches(); }

		@Override
		public ServletOutputStream getOutputStream() {
			ServletOutputStream holding = super.getOutputStream();
			return new ServletOutputStream() {
				@Override
				public void write(int b) throws IOException { write(new byte[] { (byte) b }, 0, 1); }

				@Override
				public void write(byte[] bytes, int from, int count) throws IOException {
					if (dropped) { return; }
					if (caller == null && !held) { decide(bytes, from, count); }
					if (caller != null) { caller.write(bytes, from, count); }
					else { holding.write(bytes, from, count); }
				}

				@Override
				public void flush() throws IOException { if (caller != null && !dropped) { caller.flush(); } }

				public boolean isReady() { return true; }
				public void setWriteListener(WriteListener writeListener) { throw notLater(); }
			};
		}

		@Override
		public PrintWriter getWriter() {
			if (text == null) { text = new PrintWriter(new OutputStreamWriter(getOutputStream(), StandardCharsets.UTF_8), false); }
			return text;
		}

		/** At the first byte that is not a blank. Three bytes tell a byte order mark from a file that begins like one. */
		private void decide(byte[] bytes, int from, int count) throws IOException {
			ByteArrayOutputStream start = new ByteArrayOutputStream();
			start.write(super.bytes());
			byte[] before = start.toByteArray();
			start.write(bytes, from, Math.min(count, 64));
			Boolean text = ClinicalJson.startsText(start.toByteArray());
			if (text == null) { return; }
			held = text || !declared(getContentType()) || RequestUserContext.readerLeft();
			if (held) { return; }
			caller = ((HttpServletResponse) getResponse()).getOutputStream();
			tellLength();
			caller.write(before, 0, before.length);
		}

		@Override
		public void reset() {
			super.reset();
			length = -1;
		}

		/** What is written next can be a file or records again. */
		@Override
		void clear() {
			if (text != null) {
				dropped = true;
				text.flush();
				dropped = false;
			}
			super.clear();
			caller = null;
			held = false;
		}

		/** A file that was asked for with HEAD has no body to take the length from. */
		void tellLength() { if (length >= 0) { getResponse().setContentLengthLong(length); } }

		@Override
		public void setContentLength(int len) { length = len; }

		@Override
		public void setContentLengthLong(long len) { length = len; }

		@Override
		public void flushBuffer() throws IOException { if (caller != null) { getResponse().flushBuffer(); } }

		@Override
		byte[] bytes() {
			if (text != null) { text.flush(); }
			return super.bytes();
		}

		@Override
		boolean sent() { return caller != null; }
	}
}
