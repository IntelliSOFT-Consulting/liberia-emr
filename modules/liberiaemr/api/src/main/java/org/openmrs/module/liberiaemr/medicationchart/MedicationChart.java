/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.medicationchart;

import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TimeZone;
import org.apache.commons.lang3.StringUtils;
import org.hibernate.SessionFactory;
import org.openmrs.Concept;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.EncounterType;
import org.openmrs.FreeTextDosingInstructions;
import org.openmrs.Location;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.Patient;
import org.openmrs.User;
import org.openmrs.Visit;
import org.openmrs.api.context.Context;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.module.liberiaemr.medicationchart.DoseRefused.Kind;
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
 * The medication chart of an admitted client (LE-710, docs/metadata-specs/medication-chart.md): the medicines as they
 * were prescribed, and each dose that a nurse recorded as given or not given.
 *
 * <p>A dose is one encounter with a few observations, each linked to the prescription. A correction voids it, with the
 * reason, and saves a new one, so the first record stays. Nothing here changes a prescription, a dispense or stock, works
 * out a dose, or says that a dose is due or late.
 */
@Component("liberiaemr.MedicationChart")
public class MedicationChart {
	/** Minutes before and after a dose within which the same medicine has to be confirmed. */
	public static final String GP_ASK_AGAIN_MINUTES = "liberiaemr.medicationChart.askAgainMinutes";
	/** Not a clinical rule: the clinical lead is asked for the number. */
	static final int DEFAULT_ASK_AGAIN_MINUTES = 60;
	private static final int LONGEST_TEXT = 250;
	/** Off only in tests, which run inside a transaction of their own. */
	private static boolean ownTransaction = true;
	private static final String GIVEN = "ipd.dose-given";
	private static final String OTHER = "ciel.5622";
	static final List<String> REASONS = Collections.unmodifiableList(Arrays.asList("ciel.refused",
	    "ciel.medications-unavailable", "ciel.patient-unavailable", "ciel.on-hold", OTHER));

	@Autowired
	private SessionFactory sessionFactory;

	/** Where the client is in hospital. {@code until} is null while the client is on the ward. */
	private static final class Stay {
		private Visit visit;
		private Date since;
		private Date until;
		/** The admission and the transfers, oldest first. */
		private final List<Encounter> moves = new ArrayList<>();

		private Location ward(Date time) {
			Location ward = moves.get(0).getLocation();
			for (Encounter move : moves) { if (!move.getEncounterDatetime().after(time)) { ward = move.getLocation(); } }
			return ward;
		}

		private boolean holds(Date time) { return !time.before(whole(since)) && (until == null || !time.after(until)); }
	}

	// --- reading ----------------------------------------------------------------------------------

	/**
	 * @param shown whether this user has chosen to show the client's sensitive values (ADR 0016)
	 * @param records false where doses are never recorded, as at central
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> chart(String patientUuid, boolean shown, boolean records) {
		if (!EncounterListAccess.readsDoses() || !Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS)) {
			throw new DoseRefused(Kind.FORBIDDEN, "You may not read the medication chart");
		}
		Patient patient = patient(patientUuid);
		Date now = new Date();
		Stay stay = stay(patient);
		Map<Integer, DrugOrder> orders = orders(patient);
		SensitiveRules hidden = hidden(shown);
		boolean mayRecord = records && EncounterListAccess.recordsDoses();
		List<Map<String, Object>> doses = new ArrayList<>();
		for (Obs dose : given(patient, stay == null ? new Date(0) : stay.since, true)) { doses.add(dose(dose, orders, hidden)); }
		List<Obs> given = given(patient, new Date(0), false);
		List<Map<String, Object>> medicines = new ArrayList<>();
		for (DrugOrder order : orders.values()) {
			String state = state(order, now, given, orders);
			Date over = "FINISHED".equals(state) ? lastGiven(order, given, orders) : "STOPPED".equals(state) || "ENDED".equals(state) ? end(order) : null;
			if (Boolean.TRUE.equals(order.getVoided()) || (over != null && (stay == null || over.before(stay.since)))) { continue; }
			Map<String, Object> medicine = medicine(order, state, hidden, mayRecord && stay != null && stay.until == null);
			medicine.put("beforeAdmission", stay != null && order.getEffectiveStartDate().before(stay.since));
			medicines.add(medicine);
		}
		Map<String, Object> chart = new LinkedHashMap<>();
		chart.put("now", iso(now));
		chart.put("utcOffset", TimeZone.getDefault().getOffset(now.getTime()) / 60000);
		chart.put("admitted", stay != null && stay.until == null);
		chart.put("admittedSince", stay == null ? null : iso(stay.since));
		chart.put("leftAt", stay == null ? null : iso(stay.until));
		chart.put("mayRecord", mayRecord);
		chart.put("medicines", medicines);
		chart.put("doses", doses);
		List<Map<String, Object>> reasons = new ArrayList<>();
		for (String reason : REASONS) { reasons.add(ref(concept(reason))); }
		chart.put("reasons", reasons);
		chart.put("otherReason", uuid(OTHER));
		List<Map<String, Object>> routes = new ArrayList<>();
		for (Concept route : routes()) { routes.add(ref(route)); }
		chart.put("routes", routes);
		return chart;
	}

	// --- writing ----------------------------------------------------------------------------------

	/**
	 * Saves one dose. A second request for the same client waits at the lock, and then sees the first one's dose.
	 *
	 * <p>Nothing may be read on this connection, in this transaction, before {@link #lock}: see there. So do not put a
	 * check, a lookup or an advice that reads before it, and do not call this from inside another transaction.
	 */
	@Transactional
	public Map<String, Object> record(String patientUuid, DoseEntry entry, boolean shown) {
		lock(patientUuid, entry.order);
		requireRecord();
		Patient patient = patient(patientUuid);
		Date now = new Date();
		Stay stay = stay(patient);
		if (stay == null || stay.until != null) {
			throw new DoseRefused(Kind.CLOSED, "The client is not admitted on the Wards page, so no dose can be recorded");
		}
		Map<Integer, DrugOrder> orders = orders(patient);
		DrugOrder order = order(orders, entry.order);
		List<Obs> earlier = given(patient, new Date(0), false);
		if (!"ACTIVE".equals(state(order, now, earlier, orders))) {
			throw new DoseRefused(Kind.CLOSED, "This prescription has stopped, ended, or not started, so no dose can be recorded");
		}
		return save(patient, stay, order, entry, null, earlier, orders, hidden(shown), now);
	}

	/** Voids a dose with the reason and, unless it is only removed, saves the corrected one in its place. */
	@Transactional
	public Map<String, Object> correct(String patientUuid, String doseUuid, DoseEntry entry, boolean shown) {
		lock(patientUuid, null);
		requireRecord();
		Patient patient = patient(patientUuid);
		String why = text(entry.why, "why the record is corrected");
		if (why == null) { throw new DoseRefused(Kind.INVALID, "Enter why the record is corrected"); }
		List<Obs> earlier = given(patient, new Date(0), false);
		Obs old = null;
		for (Obs dose : earlier) { if (dose.getEncounter().getUuid().equals(doseUuid)) { old = dose; } }
		if (old == null) {
			throw new DoseRefused(Kind.CLOSED, "This record was corrected or removed already. Look at the chart again");
		}
		Map<Integer, DrugOrder> orders = orders(patient);
		DrugOrder order = orders.get(old.getOrder().getOrderId());
		SensitiveRules hidden = hidden(shown);
		requireShown(order, hidden);
		if (entry.remove) {
			voidDose(old, why);
			return Collections.<String, Object> singletonMap("removed", doseUuid);
		}
		if (entry.order != null && !entry.order.equals(order.getUuid())) {
			throw new DoseRefused(Kind.INVALID, "A correction is for the same prescription. Remove this record and record the other");
		}
		Stay stay = null;
		for (Stay one : stays(patient)) {
			if (one.visit.equals(old.getEncounter().getVisit()) && one.holds(old.getObsDatetime())) { stay = one; }
		}
		if (stay == null) {
			throw new DoseRefused(Kind.CLOSED, "The admission of this record is no longer there, so the record can only be removed");
		}
		earlier.remove(old);
		entry.why = why;
		return save(patient, stay, order, entry, old, earlier, orders, hidden, new Date());
	}

	private Map<String, Object> save(Patient patient, Stay stay, DrugOrder order, DoseEntry entry, Obs old, List<Obs> earlier,
	        Map<Integer, DrugOrder> orders, SensitiveRules hidden, Date now) {
		requireShown(order, hidden);
		if (entry.given == null) { throw new DoseRefused(Kind.INVALID, "Choose given or not given"); }
		Date time = time(entry, stay, order, now);
		List<Obs> answers = answers(entry, order);
		requireSeen(entry, order, time, stay, earlier, orders, hidden);

		Encounter dose = new Encounter();
		dose.setEncounterType(one(EncounterType.class, ContentUuids.get("var.encountertype.medication-dose.uuid")));
		dose.setPatient(patient);
		dose.setVisit(stay.visit);
		dose.setLocation(stay.ward(time));
		dose.setEncounterDatetime(time);
		for (Obs answer : answers) {
			answer.setPerson(patient);
			answer.setOrder(order);
			answer.setObsDatetime(time);
			answer.setLocation(stay.ward(time));
			dose.addObs(answer);
		}
		if (old != null) {
			voidDose(old, entry.why);
			answers.get(0).setPreviousVersion(old);
		}
		DoseWrites.allow(() -> {
			Context.getEncounterService().saveEncounter(dose);
			Context.flushSession();
			return null;
		});
		return dose(answers.get(0), orders, hidden);
	}

	private static void voidDose(Obs old, String why) {
		DoseWrites.allow(() -> {
			Context.getEncounterService().voidEncounter(old.getEncounter(), why);
			Context.flushSession();
			return null;
		});
	}

	/** The first answer says whether the dose was given. */
	private List<Obs> answers(DoseEntry entry, DrugOrder order) {
		List<Obs> answers = new ArrayList<>();
		answers.add(coded(GIVEN, concept(entry.given ? "ciel.yes" : "ciel.no")));
		if (!entry.given) {
			Concept reason = null;
			for (String known : REASONS) { if (uuid(known).equals(entry.reason)) { reason = concept(known); } }
			if (reason == null) { throw new DoseRefused(Kind.INVALID, "Choose why the dose was not given"); }
			answers.add(coded("ipd.dose-not-given-reason", reason));
			String words = text(entry.reasonText, "the reason");
			if (uuid(OTHER).equals(entry.reason)) {
				if (words == null) { throw new DoseRefused(Kind.INVALID, "Enter the other reason"); }
				answers.add(worded("ipd.dose-not-given-text", words));
			}
			return answers;
		}
		if (order.getDoseUnits() != null) {
			if (entry.amount == null || entry.amount.isNaN() || entry.amount.isInfinite() || entry.amount <= 0) {
				throw new DoseRefused(Kind.INVALID, "Enter the amount given, more than 0");
			}
			Obs amount = obs("ipd.dose-amount");
			amount.setValueNumeric(entry.amount);
			answers.add(amount);
			answers.add(coded("ipd.dose-unit", order.getDoseUnits()));
		} else {
			String words = text(entry.amountText, "the amount");
			if (words == null) { throw new DoseRefused(Kind.INVALID, "Enter the amount given"); }
			answers.add(worded("ipd.dose-amount-text", words));
		}
		Concept route = order.getRoute() != null && order.getRoute().getUuid().equals(entry.route) ? order.getRoute() : null;
		for (Concept known : routes()) { if (known.getUuid().equals(entry.route)) { route = known; } }
		if (route == null) { throw new DoseRefused(Kind.INVALID, "Choose the route"); }
		answers.add(coded("ipd.dose-route", route));
		return answers;
	}

	/** The page sends whole minutes, so the minute in which the stay or the prescription started is inside it. */
	private static Date time(DoseEntry entry, Stay stay, DrugOrder order, Date now) {
		Date time;
		try { time = new Date(OffsetDateTime.parse(String.valueOf(entry.time)).toEpochSecond() * 1000); }
		catch (DateTimeParseException e) { throw new DoseRefused(Kind.INVALID, "Enter the date and time of the dose"); }
		if (time.after(now)) { throw new DoseRefused(Kind.INVALID, "The time of the dose cannot be later than now"); }
		for (Date start : new Date[] { stay.since, order.getEffectiveStartDate() }) {
			if (time.before(start) && time.getTime() / 60000 == start.getTime() / 60000) { time = whole(start); }
		}
		if (!stay.holds(time)) {
			throw new DoseRefused(Kind.INVALID, "The time of the dose is outside the client's stay");
		}
		if (time.before(whole(order.getEffectiveStartDate()))) {
			throw new DoseRefused(Kind.INVALID, "The time of the dose is before the start of the prescription");
		}
		Date end = end(order);
		if (end != null && time.after(end)) {
			throw new DoseRefused(Kind.INVALID, "The time of the dose is after the end of the prescription");
		}
		return time;
	}

	/**
	 * The same medicine needs a confirmation when it was recorded shortly before or after, in an earlier stay too, and when
	 * the page did not show a record of this stay, whenever that was. Each record is confirmed by its uuid, so one that is saved meanwhile is asked
	 * about as well. Medicines are the same when their concept is, in another prescription, strength or product too.
	 */
	private void requireSeen(DoseEntry entry, DrugOrder order, Date time, Stay stay, List<Obs> earlier,
	        Map<Integer, DrugOrder> orders, SensitiveRules hidden) {
		if (entry.given && once(order) && lastGiven(order, earlier, orders) != null) {
			throw new DoseRefused(Kind.CLOSED, "This medicine was prescribed once, and the dose is recorded as given");
		}
		long near = askAgainMinutes() * 60000L;
		List<Map<String, Object>> open = new ArrayList<>();
		for (Obs dose : earlier) {
			DrugOrder other = orders.get(dose.getOrder().getOrderId());
			if (other == null || !other.getConcept().equals(order.getConcept())) { continue; }
			String uuid = dose.getEncounter().getUuid();
			boolean isNear = Math.abs(dose.getObsDatetime().getTime() - time.getTime()) <= near;
			// The page shows the doses since the admission.
			boolean isUnseen = stay.holds(dose.getObsDatetime()) && !entry.seen.contains(uuid);
			if ((isNear || isUnseen) && !entry.confirmed.contains(uuid)) { open.add(dose(dose, orders, hidden)); }
		}
		if (!open.isEmpty()) {
			throw new DoseRefused(Kind.EARLIER, "This medicine was recorded already",
			        Collections.<String, Object> singletonMap("earlier", open));
		}
	}

	/**
	 * Comes before every other read of the transaction. In MariaDB the first plain read decides what the whole
	 * transaction sees, so the doses read after this lock include those of the request that held it. The prescription is
	 * locked too: it cannot be stopped between the check and the save.
	 */
	private void lock(String patientUuid, String orderUuid) {
		if (ownTransaction && !TransactionAspectSupport.currentTransactionStatus().isNewTransaction()) {
			throw new IllegalStateException("A dose is saved in a transaction of its own");
		}
		sessionFactory.getCurrentSession().createNativeQuery("select person_id from person where uuid = :uuid for update")
		        .setParameter("uuid", String.valueOf(patientUuid)).list();
		if (orderUuid != null) {
			sessionFactory.getCurrentSession().createNativeQuery("select order_id from orders where uuid = :uuid for update")
			        .setParameter("uuid", orderUuid).list();
		}
	}

	private static void requireRecord() {
		if (!EncounterListAccess.recordsDoses() || !Context.hasPrivilege(PrivilegeConstants.GET_PATIENTS)) {
			throw new DoseRefused(Kind.FORBIDDEN, "You may not record doses");
		}
	}

	// --- the stay ---------------------------------------------------------------------------------

	/** The last admission on the Wards page, which works it out from the same three encounter types. Null when there is none. */
	private Stay stay(Patient patient) {
		List<Stay> stays = stays(patient);
		return stays.isEmpty() ? null : stays.get(stays.size() - 1);
	}

	private List<Stay> stays(Patient patient) {
		String admission = ContentUuids.get("var.encountertypes.admission.uuid");
		String discharge = ContentUuids.get("var.encountertypes.discharge.uuid");
		List<Encounter> moves = sessionFactory.getCurrentSession().createQuery("from Encounter e where e.patient = :patient"
		        + " and e.voided = false and e.visit.voided = false and e.encounterType.uuid in (:types)"
		        + " order by e.encounterDatetime, e.encounterId", Encounter.class).setParameter("patient", patient)
		        .setParameterList("types", Arrays.asList(admission, discharge, ContentUuids.get("var.encountertypes.transfer.uuid")))
		        .list();
		List<Stay> stays = new ArrayList<>();
		Stay stay = null;
		for (Encounter move : moves) {
			String type = move.getEncounterType().getUuid();
			if (type.equals(admission) && (stay == null || stay.until != null || !stay.visit.equals(move.getVisit()))) {
				stay = new Stay();
				stay.visit = move.getVisit();
				stay.since = move.getEncounterDatetime();
				stays.add(stay);
			}
			if (stay == null || !stay.visit.equals(move.getVisit()) || stay.until != null) { continue; }
			if (type.equals(discharge)) { stay.until = move.getEncounterDatetime(); }
			else { stay.moves.add(move); }
		}
		for (Stay one : stays) { if (one.until == null) { one.until = one.visit.getStopDatetime(); } }
		return stays;
	}

	// --- prescriptions ----------------------------------------------------------------------------

	/** Every prescription of the client, oldest first, without the orders that only stop one. */
	private Map<Integer, DrugOrder> orders(Patient patient) {
		Map<Integer, DrugOrder> orders = new LinkedHashMap<>();
		for (DrugOrder order : sessionFactory.getCurrentSession().createQuery("from DrugOrder o where o.patient = :patient"
		        + " and o.action <> :stop order by o.dateActivated, o.orderId", DrugOrder.class).setParameter("patient", patient)
		        .setParameter("stop", Order.Action.DISCONTINUE).list()) {
			orders.put(order.getOrderId(), order);
		}
		return orders;
	}

	private static DrugOrder order(Map<Integer, DrugOrder> orders, String uuid) {
		for (DrugOrder order : orders.values()) {
			if (order.getUuid().equals(uuid) && !Boolean.TRUE.equals(order.getVoided())) { return order; }
		}
		throw new DoseRefused(Kind.UNKNOWN, "No such prescription for this client");
	}

	private static String state(DrugOrder order, Date now, List<Obs> doses, Map<Integer, DrugOrder> orders) {
		Date end = end(order);
		if (end != null && !now.before(end)) { return end.equals(order.getDateStopped()) ? "STOPPED" : "ENDED"; }
		if (once(order) && lastGiven(order, doses, orders) != null) { return "FINISHED"; }
		return order.getEffectiveStartDate().after(now) ? "NOT_STARTED" : "ACTIVE";
	}

	private static Date end(DrugOrder order) {
		Date stopped = order.getDateStopped();
		Date expires = order.getAutoExpireDate();
		return stopped == null || (expires != null && expires.before(stopped)) ? expires : stopped;
	}

	private static boolean once(DrugOrder order) {
		return order.getFrequency() != null && !Boolean.TRUE.equals(order.getAsNeeded())
		        && ContentUuids.get("var.orderfrequency.stat.uuid").equals(order.getFrequency().getUuid());
	}

	/**
	 * When the one dose of this once-only prescription was given. A revision is a new order that names the one before it, and
	 * is still the same one dose. Doses under a regular order of the chain do not count. {@code doses} is oldest first and without corrected records.
	 */
	private static Date lastGiven(DrugOrder order, List<Obs> doses, Map<Integer, DrugOrder> orders) {
		Integer first = firstOf(order, orders);
		Date last = null;
		for (Obs dose : doses) {
			DrugOrder other = orders.get(dose.getOrder().getOrderId());
			if (other != null && once(other) && isGiven(dose) && first.equals(firstOf(other, orders))) { last = dose.getObsDatetime(); }
		}
		return last;
	}

	/** The first order of the chain that was revised into this one, whatever the frequency was in between. */
	private static Integer firstOf(DrugOrder order, Map<Integer, DrugOrder> orders) {
		DrugOrder first = order;
		for (int i = 0; i < orders.size() && first.getAction() == Order.Action.REVISE && first.getPreviousOrder() != null; i++) {
			DrugOrder before = orders.get(first.getPreviousOrder().getOrderId());
			if (before == null) { break; }
			first = before;
		}
		return first.getOrderId();
	}

	/** As ordered. Nothing is worked out from the dose, the frequency or the duration. */
	private static Map<String, Object> medicine(DrugOrder order, String state, SensitiveRules hidden, boolean mayRecord) {
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("uuid", order.getUuid());
		row.put("state", state);
		if (hides(order, hidden)) {
			row.put("hidden", true);
			row.put("canRecord", false);
			return row;
		}
		row.put("canRecord", mayRecord && "ACTIVE".equals(state));
		row.put("medicine", name(order));
		row.put("same", order.getConcept().getUuid());
		row.put("kind", Boolean.TRUE.equals(order.getAsNeeded()) ? "AS_NEEDED" : once(order) ? "ONCE"
		        : FreeTextDosingInstructions.class.equals(order.getDosingType()) ? "IN_WORDS" : "REGULAR");
		row.put("dose", order.getDose());
		row.put("doseUnit", order.getDoseUnits() == null ? null : ref(order.getDoseUnits()));
		row.put("route", order.getRoute() == null ? null : ref(order.getRoute()));
		row.put("frequency", order.getFrequency() == null ? null : label(order.getFrequency().getConcept()));
		row.put("asNeededFor", order.getAsNeededCondition());
		row.put("instructions", order.getDosingInstructions());
		row.put("start", iso(order.getEffectiveStartDate()));
		row.put("end", iso(end(order)));
		row.put("careSetting", order.getCareSetting() == null ? null : order.getCareSetting().getCareSettingType().name());
		return row;
	}

	private static String name(DrugOrder order) {
		String name = order.getDrug() != null ? order.getDrug().getName() : label(order.getConcept());
		return StringUtils.isBlank(order.getDrugNonCoded()) ? name : name + " (" + order.getDrugNonCoded() + ")";
	}

	// --- doses ------------------------------------------------------------------------------------

	/**
	 * The observation of each dose that says whether it was given, oldest first. Merging two patients voids the
	 * observations of an encounter and saves them again, so the last one that is not voided counts.
	 */
	private List<Obs> given(Patient patient, Date since, boolean corrected) {
		Map<Encounter, Obs> doses = new LinkedHashMap<>();
		for (Obs dose : sessionFactory.getCurrentSession().createQuery("select o from Obs o join fetch o.encounter e"
		        + " where e.patient = :patient and e.encounterType.uuid = :type and o.concept.uuid = :given and o.order is not null"
		        + " and e.encounterDatetime >= :since" + (corrected ? "" : " and e.voided = false and o.voided = false")
		        + " order by e.encounterDatetime, e.encounterId, o.voided desc, o.obsId", Obs.class).setParameter("patient", patient)
		        .setParameter("type", ContentUuids.get("var.encountertype.medication-dose.uuid"))
		        .setParameter("given", uuid(GIVEN)).setParameter("since", whole(since)).list()) {
			doses.put(dose.getEncounter(), dose);
		}
		return new ArrayList<>(doses.values());
	}

	/** The record that this one corrected. */
	private static String replaces(Obs dose) {
		Obs before = dose.getPreviousVersion();
		while (before != null && before.getEncounter().equals(dose.getEncounter())) { before = before.getPreviousVersion(); }
		return before == null ? null : before.getEncounter().getUuid();
	}

	private static boolean isGiven(Obs dose) { return uuid("ciel.yes").equals(dose.getValueCoded().getUuid()); }

	private Map<String, Object> dose(Obs dose, Map<Integer, DrugOrder> orders, SensitiveRules hidden) {
		Encounter encounter = dose.getEncounter();
		DrugOrder order = orders.get(dose.getOrder().getOrderId());
		Map<String, Object> row = new LinkedHashMap<>();
		row.put("uuid", encounter.getUuid());
		row.put("time", iso(encounter.getEncounterDatetime()));
		if (order == null || hides(order, hidden) || hides(encounter, hidden)) {
			row.put("hidden", true);
			return row;
		}
		Map<String, Obs> answers = new HashMap<>();
		for (Obs answer : encounter.getAllObs(true)) {
			if (!answer.getVoided() || !answers.containsKey(answer.getConcept().getUuid())) {
				answers.put(answer.getConcept().getUuid(), answer);
			}
		}
		row.put("order", order.getUuid());
		row.put("same", order.getConcept().getUuid());
		row.put("medicine", name(order));
		row.put("given", isGiven(dose));
		Obs amount = answers.get(uuid("ipd.dose-amount"));
		row.put("amount", amount == null ? null : amount.getValueNumeric());
		row.put("amountText", words(answers, "ipd.dose-amount-text"));
		row.put("unit", answer(answers, "ipd.dose-unit"));
		row.put("route", answer(answers, "ipd.dose-route"));
		row.put("prescribed", isGiven(dose) ? prescribed(order, amount, answers.get(uuid("ipd.dose-route"))) : null);
		row.put("reason", answer(answers, "ipd.dose-not-given-reason"));
		row.put("reasonText", words(answers, "ipd.dose-not-given-text"));
		row.put("by", person(encounter.getCreator()));
		row.put("recorded", iso(encounter.getDateCreated()));
		row.put("replaces", replaces(dose));
		if (Boolean.TRUE.equals(encounter.getVoided())) {
			row.put("corrected", true);
			row.put("correctedBy", person(encounter.getVoidedBy()));
			row.put("correctedAt", iso(encounter.getDateVoided()));
			row.put("why", encounter.getVoidReason());
		}
		return row;
	}

	/** What was prescribed, when the amount or the route given is another one. Null when they are the same. */
	private static Map<String, Object> prescribed(DrugOrder order, Obs amount, Obs route) {
		boolean sameAmount = amount == null || order.getDose() == null || Math.abs(amount.getValueNumeric() - order.getDose()) <= 1e-6;
		if (sameAmount && (route == null || order.getRoute() == null || order.getRoute().equals(route.getValueCoded()))) { return null; }
		Map<String, Object> prescribed = new LinkedHashMap<>();
		prescribed.put("amount", order.getDose());
		prescribed.put("unit", order.getDoseUnits() == null ? null : ref(order.getDoseUnits()));
		prescribed.put("route", order.getRoute() == null ? null : ref(order.getRoute()));
		return prescribed;
	}

	private static Map<String, Object> answer(Map<String, Obs> answers, String question) {
		Obs answer = answers.get(uuid(question));
		return answer == null ? null : ref(answer.getValueCoded());
	}

	private static String words(Map<String, Obs> answers, String question) {
		Obs answer = answers.get(uuid(question));
		return answer == null ? null : answer.getValueText();
	}

	private static String person(User user) {
		if (user == null) { return null; }
		return user.getPersonName() == null ? user.getUsername() : user.getPersonName().getFullName();
	}

	// --- sensitive values (ADR 0016) --------------------------------------------------------------

	/** Null when nothing is hidden from this user. */
	private static SensitiveRules hidden(boolean shown) {
		SensitiveSettings settings = SensitiveSettings.read();
		return settings.enabled() && !shown ? settings.rules() : null;
	}

	private static boolean hides(DrugOrder order, SensitiveRules hidden) {
		return hidden != null && (hidden.hidesEverything() || hidden.lists(SensitiveRules.ANSWERS, order.getConcept().getUuid()));
	}

	private static boolean hides(Encounter dose, SensitiveRules hidden) {
		if (hidden == null) { return false; }
		if (hidden.lists(SensitiveRules.ENCOUNTER_TYPES, dose.getEncounterType().getUuid())) { return true; }
		for (Obs answer : dose.getAllObs(true)) {
			if (hidden.lists(SensitiveRules.QUESTIONS, answer.getConcept().getUuid()) || (answer.getValueCoded() != null
			        && hidden.lists(SensitiveRules.ANSWERS, answer.getValueCoded().getUuid()))) {
				return true;
			}
		}
		return false;
	}

	private static void requireShown(DrugOrder order, SensitiveRules hidden) {
		if (order == null || hides(order, hidden)) {
			throw new DoseRefused(Kind.FORBIDDEN, "This medicine is hidden from you, so its doses cannot be recorded or corrected");
		}
	}

	// --- helpers ----------------------------------------------------------------------------------

	private Patient patient(String uuid) {
		Patient patient = uuid == null ? null : one(Patient.class, uuid);
		if (patient == null || Boolean.TRUE.equals(patient.getVoided())) { throw new DoseRefused(Kind.UNKNOWN, "No such client"); }
		return patient;
	}

	private <T> T one(Class<T> type, String uuid) {
		return sessionFactory.getCurrentSession().createQuery("from " + type.getName() + " where uuid = :uuid", type)
		        .setParameter("uuid", uuid).uniqueResult();
	}

	private static String uuid(String name) { return ContentUuids.get("var.concept." + name + ".uuid"); }

	private Concept concept(String name) {
		Concept concept = one(Concept.class, uuid(name));
		if (concept == null) { throw new IllegalStateException("The concept " + name + " is not on this server"); }
		return concept;
	}

	private Obs obs(String question) {
		Obs obs = new Obs();
		obs.setConcept(concept(question));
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

	private static String text(String words, String what) {
		String text = StringUtils.trimToNull(words);
		if (text != null && text.length() > LONGEST_TEXT) {
			throw new DoseRefused(Kind.INVALID, "Use at most " + LONGEST_TEXT + " characters for " + what);
		}
		return text;
	}

	/** The routes that a prescription can have. */
	private Collection<Concept> routes() {
		String set = StringUtils.trimToNull(Context.getAdministrationService().getGlobalProperty("order.drugRoutesConceptUuid"));
		Concept routes = set == null ? null : one(Concept.class, set);
		return routes == null ? Collections.<Concept> emptyList() : routes.getSetMembers();
	}

	private static int askAgainMinutes() {
		try {
			int minutes = Integer.parseInt(Context.getAdministrationService().getGlobalProperty(GP_ASK_AGAIN_MINUTES).trim());
			return minutes > 0 ? minutes : DEFAULT_ASK_AGAIN_MINUTES;
		}
		catch (RuntimeException notSet) { return DEFAULT_ASK_AGAIN_MINUTES; }
	}

	private static Map<String, Object> ref(Concept concept) {
		Map<String, Object> ref = new LinkedHashMap<>();
		ref.put("uuid", concept.getUuid());
		ref.put("display", label(concept));
		return ref;
	}

	private static String label(Concept concept) {
		return concept.getName() == null ? concept.getUuid() : Objects.toString(concept.getName().getName());
	}

	/** As the database keeps it. */
	private static Date whole(Date date) { return new Date(date.getTime() / 1000 * 1000); }

	private static String iso(Date date) { return date == null ? null : date.toInstant().toString(); }
}
