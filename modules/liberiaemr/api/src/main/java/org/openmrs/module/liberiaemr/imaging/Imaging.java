/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.imaging;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import org.apache.commons.lang3.StringUtils;
import org.hibernate.SessionFactory;
import org.openmrs.Concept;
import org.openmrs.ConceptAnswer;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.Obs;
import org.openmrs.Patient;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.imaging.ImagingRefused.Kind;
import org.openmrs.module.liberiaemr.moduleaccess.DoseWrites;
import org.openmrs.module.liberiaemr.moduleaccess.EncounterListAccess;
import org.openmrs.module.liberiaemr.sensitive.SensitiveRules;
import org.openmrs.module.liberiaemr.sensitive.SensitiveSettings;
import org.openmrs.util.PrivilegeConstants;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;

/**
 * X-ray and ultrasound (LE-716, docs/metadata-specs/radiology.md): requests, what became of each, and the reports.
 *
 * <p>A request is one encounter. Its result is one group of observations in the same encounter, so a report cannot belong
 * to another request. A change voids the group with the reason and adds a new one, so the first version stays. Nothing
 * here reads meaning into a report or an answer.
 */
@Component("liberiaemr.Imaging")
public class Imaging {
	private static final int LONGEST_TEXT = 5000;
	private static final String DONE = "imaging.done";
	private static final String NOT_DONE = "imaging.not-done";
	private static final String CANCELLED = "imaging.cancelled";
	private static final String EMERGENCY = "ciel.queue-emergency";
	/** Off only in tests, which run inside a transaction of their own. */
	private static boolean ownTransaction = true;

	@Autowired
	private SessionFactory sessionFactory;

	// --- reading ----------------------------------------------------------------------------------

	/**
	 * Every request for one client, newest first.
	 *
	 * @param shown whether this user has chosen to show the client's sensitive values (ADR 0016)
	 * @param writes false where nothing is recorded, as at central
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> ofClient(String patientUuid, boolean shown, boolean writes) {
		requireReader();
		Patient patient = patient(patientUuid);
		SensitiveRules hidden = hidden(shown);
		Collection<Concept> xrays = members("x-ray-set");
		Collection<Concept> sided = members("sided-set");
		List<Map<String, Object>> requests = new ArrayList<>();
		for (Encounter request : requests(patient)) { requests.add(request(request, hidden, xrays)); }
		Map<String, Object> page = new LinkedHashMap<>();
		page.put("now", iso(new Date()));
		page.put("mayRequest", writes && EncounterListAccess.requestsImaging());
		page.put("mayReport", writes && EncounterListAccess.reportsImaging());
		page.put("hasVisit", visit(patient) != null);
		page.put("asksPregnancy", asksPregnancy(patient));
		List<Map<String, Object>> examinations = new ArrayList<>();
		for (Concept one : answers("imaging.examination")) {
			Map<String, Object> examination = ref(one);
			examination.put("xray", xrays.contains(one));
			examination.put("sided", sided.contains(one));
			examinations.add(examination);
		}
		page.put("examinations", examinations);
		for (String question : new String[] { "side", "urgency", "pregnancy" }) {
			List<Map<String, Object>> answers = new ArrayList<>();
			for (Concept answer : answers("imaging." + question)) { answers.add(ref(answer)); }
			page.put(question, answers);
		}
		page.put("requests", requests);
		return page;
	}

	/**
	 * Every request that still waits for an examination or a report, emergencies first and then the oldest. It has no
	 * pages, so none can be missed on a later one.
	 *
	 * @param shown whether this user has chosen to show the sensitive values of the client with this uuid
	 */
	@Transactional(readOnly = true)
	public List<Map<String, Object>> open(Predicate<String> shown) {
		requireReader();
		SensitiveRules hidden = hidden(false);
		Collection<Concept> xrays = members("x-ray-set");
		List<Map<String, Object>> rows = new ArrayList<>();
		// Two questions: in one, the join to the coded answer would leave out the findings, which have none.
		String none = " and not exists (select o.obsId from Obs o where o.encounter = e and o.voided = false and o.";
		for (Encounter request : sessionFactory.getCurrentSession().createQuery("select e from Encounter e where e.voided = false"
		        + " and e.patient.voided = false and e.encounterType.uuid = :type" + none + "concept.uuid = :findings)"
		        + none + "concept.uuid = :outcome and o.valueCoded.uuid in (:over)) order by e.encounterDatetime, e.encounterId",
		    Encounter.class).setParameter("type", type()).setParameter("findings", uuid("imaging.findings"))
		        .setParameter("outcome", uuid("imaging.outcome")).setParameterList("over", Arrays.asList(uuid(NOT_DONE), uuid(CANCELLED))).list()) {
			Patient patient = request.getPatient();
			Map<String, Object> row = request(request, hidden == null || shown.test(patient.getUuid()) ? null : hidden, xrays);
			// The clinical question and the result are read in the chart.
			row.keySet().removeAll(Arrays.asList("question", "result", "earlier"));
			row.put("patientUuid", patient.getUuid());
			row.put("name", patient.getPersonName() == null ? null : patient.getPersonName().getFullName());
			row.put("identifier", patient.getPatientIdentifier() == null ? null : patient.getPatientIdentifier().getIdentifier());
			row.put("deceased", Boolean.TRUE.equals(patient.getDead()));
			rows.add(row);
		}
		rows.sort(Comparator.comparing(row -> "ROUTINE".equals(row.get("urgency"))));
		return rows;
	}

	private static Map<String, Object> request(Encounter request, SensitiveRules hidden, Collection<Concept> xrays) {
		Obs live = result(request);
		String outcome = live == null ? null : code(live);
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("uuid", request.getUuid());
		row.put("requestedAt", iso(request.getEncounterDatetime()));
		row.put("requestedBy", person(request.getCreator()));
		row.put("status", outcome == null ? "REQUESTED" : "DONE".equals(outcome) && words(live, "findings") != null ? "REPORTED" : outcome);
		Collection<Obs> asked = request.getObsAtTopLevel(false);
		Concept urgency = coded(asked, "urgency");
		row.put("urgency", urgency != null && uuid("national.queue-routine").equals(urgency.getUuid()) ? "ROUTINE" : "EMERGENCY");
		if (hides(request, hidden)) {
			row.put("hidden", true);
			return row;
		}
		Concept examination = coded(asked, "examination");
		row.put("examination", ref(examination));
		row.put("xray", xrays.contains(examination));
		row.put("side", ref(coded(asked, "side")));
		row.put("pregnancy", ref(coded(asked, "pregnancy")));
		row.put("question", words(asked, "clinical-question"));
		row.put("result", live == null ? null : result(live, null));
		List<Map<String, Object>> earlier = new ArrayList<>();
		// Newest first.
		for (Obs later = asWritten(live); later != null && later.getPreviousVersion() != null; later = asWritten(later.getPreviousVersion())) {
			earlier.add(result(later.getPreviousVersion(), later));
		}
		row.put("earlier", earlier);
		return row;
	}

	/**
	 * Merging two records of a client voids a group and puts a copy in its place, made by whoever merged. This gives the one that the copies
	 * started from. A change here voids a group for the reason that the next one holds.
	 */
	private static Obs asWritten(Obs group) {
		while (group != null && group.getPreviousVersion() != null
		        && !String.valueOf(group.getComment()).equals(group.getPreviousVersion().getVoidReason())) {
			group = group.getPreviousVersion();
		}
		return group;
	}

	/** One version of a result. {@code later} is the one that took its place. */
	private static Map<String, Object> result(Obs group, Obs later) {
		Collection<Obs> said = group.getGroupMembers(true);
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("uuid", group.getUuid());
		row.put("outcome", code(group));
		row.put("time", iso(group.getObsDatetime()));
		row.put("recordedBy", person(asWritten(group).getCreator()));
		row.put("recordedAt", iso(asWritten(group).getDateCreated()));
		for (String text : new String[] { "reason", "findings", "conclusion", "limits", "reporter" }) { row.put(text, words(said, text)); }
		row.put("filmPlace", words(said, "film-place"));
		Obs findings = find(said, "findings");
		row.put("reportedAt", findings == null ? null : iso(findings.getObsDatetime()));
		if (later != null) {
			row.put("why", later.getComment());
			row.put("changedBy", person(later.getCreator()));
			row.put("changedAt", iso(later.getDateCreated()));
		}
		return row;
	}

	// --- writing ----------------------------------------------------------------------------------

	/** Nothing may be read on this connection before {@link #lock}: see there. */
	@Transactional
	public Map<String, Object> request(String patientUuid, Map<String, Object> body, boolean shown) {
		lock(patientUuid);
		require(EncounterListAccess.requestsImaging(), Kind.FORBIDDEN, "You may not request imaging");
		Patient patient = patient(patientUuid);
		Visit visit = visit(patient);
		require(visit != null, Kind.CLOSED, "Start a visit for this client first");
		SensitiveRules hidden = hidden(shown);
		Concept examination = chosen(body, "examination", "Choose the examination");
		List<Obs> asked = new ArrayList<>(Arrays.asList(coded("examination", examination),
		    worded("clinical-question", text(body, "question", "the clinical question", true)),
		    coded("urgency", chosen(body, "urgency", "Choose how urgent it is"))));
		if (members("sided-set").contains(examination)) {
			asked.add(coded("side", chosen(body, "side", "Choose the side")));
		}
		Collection<Concept> xrays = members("x-ray-set");
		if (xrays.contains(examination) && asksPregnancy(patient)) {
			asked.add(coded("pregnancy", chosen(body, "pregnancy", "Answer the question about pregnancy")));
		}
		for (Encounter other : requests(patient)) {
			if (result(other) != null || !isSame(asked, other.getObsAtTopLevel(false))) { continue; }
			throw new ImagingRefused(Kind.CLOSED, hides(other, hidden)
			        ? "An open request of this client is hidden and stands in the way. Show the hidden values first"
			        : "This examination is already requested. Look at the open request, or cancel it first");
		}
		Encounter request = new Encounter();
		request.setEncounterType(one(EncounterType.class, type()));
		request.setPatient(patient);
		request.setVisit(visit);
		request.setLocation(visit.getLocation());
		request.setEncounterDatetime(whole(new Date()));
		for (Obs answer : asked) { request.addObs(answer); }
		save(request, null, null);
		return request(request, hidden, xrays);
	}

	/**
	 * Whether two requests are for the same examination. Both sides include each one. "Another part" is named in the clinical
	 * question only, so there the words decide.
	 */
	private static boolean isSame(Collection<Obs> asked, Collection<Obs> other) {
		Concept examination = coded(asked, "examination");
		if (!examination.equals(coded(other, "examination"))) { return false; }
		if (Arrays.asList(uuid("imaging.x-ray-other"), uuid("imaging.ultrasound-other")).contains(examination.getUuid())
		        && !words(asked, "clinical-question").equals(StringUtils.trim(words(other, "clinical-question")))) { return false; }
		Concept side = coded(asked, "side");
		Concept there = coded(other, "side");
		String both = uuid("imaging.both-sides");
		return side == null || there == null || side.equals(there) || both.equals(side.getUuid()) || both.equals(there.getUuid());
	}

	/**
	 * Records that an examination was done or not done, writes its report, or cancels the request. {@code seen} is the
	 * result that the page showed, so that two people do not replace each other's without knowing.
	 */
	@Transactional
	public Map<String, Object> result(String patientUuid, String requestUuid, Map<String, Object> body, boolean shown) {
		lock(patientUuid);
		String outcome = String.valueOf(body.get("outcome"));
		boolean cancels = "CANCELLED".equals(outcome);
		require(cancels ? EncounterListAccess.requestsImaging() : EncounterListAccess.reportsImaging(), Kind.FORBIDDEN,
		    cancels ? "You may not cancel an imaging request" : "You may not record or report an examination");
		require(cancels || "DONE".equals(outcome) || "NOT_DONE".equals(outcome), Kind.INVALID, "Choose done or not done");
		Encounter request = null;
		for (Encounter one : requests(patient(patientUuid))) { if (one.getUuid().equals(requestUuid)) { request = one; } }
		require(request != null, Kind.UNKNOWN, "No such request for this client");
		SensitiveRules hidden = hidden(shown);
		require(!hides(request, hidden), Kind.FORBIDDEN, "This request is hidden from you");
		Obs old = result(request);
		require(old == null ? body.get("seen") == null : old.getUuid().equals(body.get("seen")), Kind.CLOSED,
		    "Somebody else changed this request. Look at it again");
		require(old == null || !(cancels || "CANCELLED".equals(code(old))), Kind.CLOSED,
		    cancels ? "Only a request that nobody has worked on can be cancelled" : "This request was cancelled");

		Date now = new Date();
		Obs group = obs("result");
		List<Obs> said = new ArrayList<>();
		said.add(coded("outcome", one(Concept.class, uuid(cancels ? CANCELLED : "DONE".equals(outcome) ? DONE : NOT_DONE))));
		Date time = now;
		Date reportedAt = null;
		if ("DONE".equals(outcome)) {
			time = time(body, "time", "the examination", request.getVisit() == null ? null : request.getVisit().getStartDatetime(), now);
			boolean reports = false;
			for (String part : new String[] { "findings", "conclusion", "limits", "reporter", "reportedAt" }) {
				reports |= StringUtils.isNotBlank((String) body.get(part));
			}
			if (reports) {
				said.add(worded("findings", text(body, "findings", "the findings", true)));
				said.add(worded("conclusion", text(body, "conclusion", "the conclusion", true)));
				add(said, "limits", text(body, "limits", "the limits", false));
				said.add(worded("reporter", text(body, "reporter", "who reported it", true)));
				reportedAt = time(body, "reportedAt", "the report", time, now);
			}
			add(said, "film-place", text(body, "filmPlace", "the place of the film", false));
		} else {
			said.add(worded("reason", text(body, "reason", "the reason", true)));
		}
		// The page sends whole minutes. Another time of the examination is a change, also when it comes with the report.
		boolean addsReport = old != null && "DONE".equals(code(old)) && words(old, "findings") == null && reportedAt != null
		        && time.getTime() / 60000 == old.getObsDatetime().getTime() / 60000;
		String why = text(body, "why", "why the record is changed", old != null && !addsReport);
		require(why == null || why.length() <= 255, Kind.INVALID, "Use at most 255 characters for why the record is changed");
		group.setObsDatetime(whole(time));
		for (Obs part : said) {
			// The report has the time it was made, the rest that of the examination.
			boolean ofReport = reportedAt != null && part.getValueCoded() == null && part != find(said, "film-place");
			part.setObsDatetime(whole(ofReport ? reportedAt : time));
			group.addGroupMember(part);
		}
		if (old != null) {
			group.setPreviousVersion(old);
			group.setComment(why == null ? "The report was added" : why);
		}
		request.addObs(group);
		save(request, old, group.getComment());
		return request(request, hidden, members("x-ray-set"));
	}

	private static void save(Encounter request, Obs old, String why) {
		DoseWrites.allow(() -> {
			// Core asks for these when it changes an encounter that has answers, and not every role holds them. Who may write was decided above.
			Context.addProxyPrivilege(PrivilegeConstants.ADD_OBS);
			Context.addProxyPrivilege(PrivilegeConstants.EDIT_OBS);
			try {
				if (old != null) { Context.getObsService().voidObs(old, why); }
				Context.getEncounterService().saveEncounter(request);
				Context.flushSession();
			}
			finally {
				Context.removeProxyPrivilege(PrivilegeConstants.EDIT_OBS);
				Context.removeProxyPrivilege(PrivilegeConstants.ADD_OBS);
			}
			return null;
		});
	}

	private static Date time(Map<String, Object> body, String key, String what, Date earliest, Date now) {
		Date time;
		try { time = new Date(OffsetDateTime.parse(String.valueOf(body.get(key))).toEpochSecond() * 1000); }
		catch (DateTimeParseException e) { throw new ImagingRefused(Kind.INVALID, "Enter the date and time of " + what); }
		require(!time.after(now), Kind.INVALID, "The time of " + what + " cannot be later than now");
		// The page sends whole minutes.
		require(earliest == null || time.getTime() / 60000 >= earliest.getTime() / 60000, Kind.INVALID,
		    "The time of " + what + " is before the " + ("time".equals(key) ? "visit of the request" : "examination"));
		return time;
	}

	/**
	 * Comes before every other read of the transaction. In MariaDB the first plain read decides what the whole transaction
	 * sees, so what is read after this lock includes the request that held it. Do not call this inside another transaction.
	 */
	private void lock(String patientUuid) {
		if (ownTransaction && !TransactionAspectSupport.currentTransactionStatus().isNewTransaction()) {
			throw new IllegalStateException("Imaging is saved in a transaction of its own");
		}
		sessionFactory.getCurrentSession().createNativeQuery("select person_id from person where uuid = :uuid for update")
		        .setParameter("uuid", String.valueOf(patientUuid)).list();
	}

	// --- records ----------------------------------------------------------------------------------

	private List<Encounter> requests(Patient patient) {
		return sessionFactory.getCurrentSession().createQuery("from Encounter e where e.patient = :patient and e.voided = false"
		        + " and e.encounterType.uuid = :type order by e.encounterDatetime desc, e.encounterId desc", Encounter.class)
		        .setParameter("patient", patient).setParameter("type", type()).list();
	}

	private Visit visit(Patient patient) {
		List<Visit> open = sessionFactory.getCurrentSession().createQuery("from Visit v where v.patient = :patient and v.voided = false"
		        + " and v.stopDatetime is null and v.startDatetime <= :now order by v.startDatetime desc, v.visitId desc", Visit.class)
		        .setParameter("patient", patient).setParameter("now", new Date()).setMaxResults(1).list();
		return open.isEmpty() ? null : open.get(0);
	}

	private static Obs result(Encounter request) { return find(request.getObsAtTopLevel(false), "result"); }

	private static String code(Obs result) {
		String outcome = coded(result.getGroupMembers(true), "outcome").getUuid();
		return uuid(DONE).equals(outcome) ? "DONE" : uuid(NOT_DONE).equals(outcome) ? "NOT_DONE" : "CANCELLED";
	}

	private static Obs find(Collection<Obs> all, String question) {
		if (all != null) { for (Obs obs : all) { if (uuid("imaging." + question).equals(obs.getConcept().getUuid())) { return obs; } } }
		return null;
	}

	private static Concept coded(Collection<Obs> all, String question) {
		Obs obs = find(all, question);
		return obs == null ? null : obs.getValueCoded();
	}

	private static String words(Collection<Obs> all, String question) {
		Obs obs = find(all, question);
		return obs == null ? null : obs.getValueText();
	}

	private static String words(Obs group, String question) { return words(group.getGroupMembers(true), question); }

	/** For whoever is not recorded as male. No age is used: that is a question for the clinical lead. */
	private static boolean asksPregnancy(Patient patient) { return !"M".equals(patient.getGender()); }

	private static void requireReader() {
		require(EncounterListAccess.readsImaging() && Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS), Kind.FORBIDDEN,
		    "You may not read imaging requests");
	}

	private static void require(boolean holds, Kind kind, String message) { if (!holds) { throw new ImagingRefused(kind, message); } }

	// --- sensitive values (ADR 0016) --------------------------------------------------------------

	private static SensitiveRules hidden(boolean shown) {
		SensitiveSettings settings = SensitiveSettings.read();
		return settings.enabled() && !shown ? settings.rules() : null;
	}

	private static boolean hides(Encounter request, SensitiveRules hidden) {
		if (hidden == null) { return false; }
		if (hidden.hidesEverything() || hidden.lists(SensitiveRules.ENCOUNTER_TYPES, type())) { return true; }
		for (Obs obs : request.getAllObs(true)) {
			if (hidden.lists(SensitiveRules.QUESTIONS, obs.getConcept().getUuid())
			        || (obs.getValueCoded() != null && hidden.lists(SensitiveRules.ANSWERS, obs.getValueCoded().getUuid()))) { return true; }
		}
		return false;
	}

	// --- helpers ----------------------------------------------------------------------------------

	private Patient patient(String uuid) {
		Patient patient = one(Patient.class, uuid);
		require(patient != null && !Boolean.TRUE.equals(patient.getVoided()), Kind.UNKNOWN, "No such client");
		return patient;
	}

	private <T> T one(Class<T> type, String uuid) {
		return sessionFactory.getCurrentSession().createQuery("from " + type.getName() + " where uuid = :uuid", type)
		        .setParameter("uuid", uuid).uniqueResult();
	}

	private static String uuid(String name) { return ContentUuids.get("var.concept." + name + ".uuid"); }

	private static String type() { return ContentUuids.get("var.encountertype.imaging.uuid"); }

	private Concept known(String name) {
		Concept concept = one(Concept.class, uuid(name));
		if (concept == null) { throw new IllegalStateException("The concept " + name + " is not on this server"); }
		return concept;
	}

	private Collection<Concept> members(String set) { return known("imaging." + set).getSetMembers(); }

	/** In the order of the content package. */
	private List<Concept> answers(String question) {
		List<ConceptAnswer> sorted = new ArrayList<>(known(question).getAnswers(false));
		sorted.sort(Comparator.comparing(ConceptAnswer::getSortWeight, Comparator.nullsLast(Comparator.naturalOrder())));
		List<Concept> answers = new ArrayList<>();
		for (ConceptAnswer answer : sorted) { answers.add(answer.getAnswerConcept()); }
		return answers;
	}

	private Concept chosen(Map<String, Object> body, String question, String missing) {
		for (Concept answer : answers("imaging." + question)) { if (answer.getUuid().equals(body.get(question))) { return answer; } }
		throw new ImagingRefused(Kind.INVALID, missing);
	}

	private Obs obs(String question) {
		Obs obs = new Obs();
		obs.setConcept(known("imaging." + question));
		return obs;
	}

	private Obs coded(String question, Concept answer) {
		Obs obs = obs(question);
		obs.setValueCoded(answer);
		return obs;
	}

	private Obs worded(String question, String words) {
		Obs obs = obs(question);
		obs.setValueText(words);
		return obs;
	}

	private void add(List<Obs> said, String question, String words) { if (words != null) { said.add(worded(question, words)); } }

	private static String text(Map<String, Object> body, String key, String what, boolean required) {
		String text = StringUtils.trimToNull((String) body.get(key));
		require(text != null || !required, Kind.INVALID, "Enter " + what);
		require(text == null || text.length() <= LONGEST_TEXT, Kind.INVALID, "Use at most " + LONGEST_TEXT + " characters for " + what);
		return text;
	}

	private static String person(User user) {
		if (user == null) { return null; }
		return user.getPersonName() == null ? user.getUsername() : user.getPersonName().getFullName();
	}

	private static Map<String, Object> ref(Concept concept) {
		if (concept == null) { return null; }
		Map<String, Object> ref = new LinkedHashMap<>();
		ref.put("uuid", concept.getUuid());
		ref.put("display", concept.getName() == null ? concept.getUuid() : concept.getName().getName());
		return ref;
	}

	/** As the database keeps it. */
	private static Date whole(Date date) { return new Date(date.getTime() / 1000 * 1000); }

	private static String iso(Date date) { return date == null ? null : date.toInstant().toString(); }
}
