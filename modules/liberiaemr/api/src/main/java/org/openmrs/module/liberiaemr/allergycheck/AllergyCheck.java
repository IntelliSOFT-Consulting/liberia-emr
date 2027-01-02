/**
 * This Source Code Form is subject to the terms of the Mozilla Public License,
 * v. 2.0. If a copy of the MPL was not distributed with this file, You can
 * obtain one at http://mozilla.org/MPL/2.0/. OpenMRS is also distributed under
 * the terms of the Healthcare Disclaimer located at http://openmrs.org/license.
 *
 * Copyright (C) OpenMRS Inc. OpenMRS is a registered trademark and the OpenMRS
 * graphic logo is a trademark of OpenMRS Inc.
 */
package org.openmrs.module.liberiaemr.allergycheck;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.apache.commons.lang3.StringUtils;
import org.openmrs.Allergies;
import org.openmrs.Concept;
import org.openmrs.DrugOrder;
import org.openmrs.Order;
import org.openmrs.OrderAttribute;
import org.openmrs.OrderAttributeType;
import org.openmrs.User;
import org.openmrs.api.context.Context;
import org.openmrs.api.db.hibernate.DbSessionFactory;
import org.openmrs.customdatatype.datatype.FreeTextDatatype;
import org.openmrs.module.liberiaemr.ContentUuids;
import org.openmrs.util.PrivilegeConstants;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Compares a medicine with the recorded medicine allergies of a client (LE-721). Two things match: the same ingredient, as
 * {@code drug_ingredient} has it, and the same group, as the setting {@link #GP_GROUPS} lists it. Nothing else is compared, and
 * nothing is worked out from names: docs/metadata-specs/allergies.md lists both, and what cannot be compared.
 *
 * <p>A match never stops a prescription. It asks for a reason, which is kept with the prescription.
 */
@Component("liberiaemr.AllergyCheck")
public class AllergyCheck {

	public static final String GP_ENABLED = "liberiaemr.allergyCheck.enabled";

	public static final String GP_GROUPS = "liberiaemr.allergyCheck.groups";

	/** The order attribute that holds the reason. It has the same uuid on every server, because its values sync. */
	static final String REASON_TYPE = ContentUuids.get("var.orderattributetype.allergy-warning.uuid");

	public static final int LONGEST_REASON = 255;

	private static final Logger log = LoggerFactory.getLogger(AllergyCheck.class);

	private static final ObjectMapper MAPPER = new ObjectMapper();

	/** One recorded allergy. */
	private static final class Recorded {

		String uuid;

		String allergen;

		String typed;

		/** A medicine allergy to a concept of the dictionary. */
		boolean isMedicine;

		boolean isSubstance;
	}

	/** A recorded allergy that the medicine matches, by this ingredient. */
	static final class Match {

		final Recorded allergy;

		final boolean isGroup;

		final String ingredient;

		Match(Recorded allergy, boolean isGroup, String ingredient) {
			this.allergy = allergy;
			this.isGroup = isGroup;
			this.ingredient = ingredient;
		}
	}

	@Autowired
	private DbSessionFactory sessionFactory;

	private final KeptReasons reasons = new KeptReasons();

	/** The groups, read again when the setting changes. */
	private volatile Object[] groups = { null, Collections.emptyMap() };

	/** Creates the type of the reason on the first start, also at central. Initializer has no order attribute types. */
	@Transactional
	public void createReasonType() {
		if (Context.getOrderService().getOrderAttributeTypeByUuid(REASON_TYPE) != null) {
			return;
		}
		OrderAttributeType type = new OrderAttributeType();
		type.setUuid(REASON_TYPE);
		type.setName("Allergy warning");
		type.setDescription("The recorded allergies that matched the medicine when it was prescribed, and the reason to go on");
		type.setDatatypeClassname(FreeTextDatatype.class.getName());
		type.setMinOccurs(0);
		type.setMaxOccurs(1);
		asSystem(PrivilegeConstants.ADD_ORDERS, () -> Context.getOrderService().saveOrderAttributeType(type));
	}

	// --- saving a prescription -----------------------------------------------------------------------

	/**
	 * Before a prescription is saved, on every way. A new, revised or renewed one is compared; stopping one never is.
	 *
	 * @throws ReasonNeeded when it matches and the user has given no reason
	 */
	public void require(Order order) {
		if (!(order instanceof DrugOrder) || order.getOrderId() != null || order.getAction() == Order.Action.DISCONTINUE) {
			return;
		}
		// Only this check writes the reason, so one that came with the prescription does not count.
		if (order.getAttributes() != null) {
			order.getAttributes().removeIf(one -> one.getAttributeType() != null && REASON_TYPE.equals(one.getAttributeType().getUuid()));
		}
		Concept medicine = medicine((DrugOrder) order);
		if (medicine == null || order.getPatient() == null || order.getPatient().getPatientId() == null || !isEnabled()) {
			return;
		}
		List<Match> matches = work(connection -> {
			List<Recorded> allergies = allergies(connection, order.getPatient().getPatientId());
			return allergies.isEmpty() ? Collections.<Match> emptyList()
			        : matches(connection, allergies, Collections.singleton(medicine.getUuid())).get(medicine.getUuid());
		});
		if (matches.isEmpty()) {
			return;
		}
		User user = Context.getAuthenticatedUser();
		String patient = order.getPatient().getUuid();
		KeptReasons.Kept kept = user == null ? null : reasons.find(user.getUserId(), patient, medicine.getUuid(), uuids(matches), new Date());
		if (kept == null) {
			throw new ReasonNeeded(words(matches, name((DrugOrder) order, medicine)));
		}
		OrderAttribute reason = new OrderAttribute();
		// OpenMRS has filled in who and when on the prescription already, and does not come back for this.
		reason.setCreator(user);
		reason.setDateCreated(new Date());
		reason.setAttributeType(reasonType());
		reason.setValueReferenceInternal(written(kept.text, matches));
		order.addAttribute(reason);
		reasons.usedBy(user.getUserId(), patient, medicine.getUuid(), kept);
	}

	private static Concept medicine(DrugOrder order) {
		return order.getConcept() != null ? order.getConcept() : order.getDrug() == null ? null : order.getDrug().getConcept();
	}

	private static String name(DrugOrder order, Concept medicine) {
		return order.getDrug() != null ? order.getDrug().getName() : conceptName(medicine.getUuid());
	}

	/** For the order basket, which shows it as it is. A user who may not read allergies is not told which one it is. */
	private static String words(List<Match> matches, String medicine) {
		String how = " Open the prescription, give a reason under \"Allergy warning\" and save it again, or remove it.";
		if (!Context.hasPrivilege(PrivilegeConstants.GET_ALLERGIES)) {
			return medicine + " matches a recorded allergy of this client. Somebody who reads and records allergies has to decide.";
		}
		List<String> named = new ArrayList<String>();
		for (Match match : matches) {
			named.add(conceptName(match.allergy.allergen) + (match.isGroup ? " (same group: " : " (same ingredient: ")
			        + conceptName(match.ingredient) + ")");
		}
		return "Allergy warning. " + medicine + " matches a recorded allergy: " + StringUtils.join(named, ", ") + "." + how;
	}

	/** The allergies as they were at that moment, by uuid, and the reason. */
	private static String written(String reason, List<Match> matches) {
		Map<String, Object> value = new LinkedHashMap<String, Object>();
		value.put("reason", reason);
		value.put("allergens", allergens(matches));
		try {
			return MAPPER.writeValueAsString(value);
		}
		catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static Collection<String> allergens(List<Match> matches) {
		Set<String> allergens = new LinkedHashSet<String>();
		for (Match match : matches) {
			allergens.add(match.allergy.allergen);
		}
		return allergens;
	}

	private static List<String> uuids(List<Match> matches) {
		List<String> uuids = new ArrayList<String>();
		for (Match match : matches) {
			uuids.add(match.allergy.uuid);
		}
		return uuids;
	}

	private static OrderAttributeType reasonType() {
		OrderAttributeType type = Context.getOrderService().getOrderAttributeTypeByUuid(REASON_TYPE);
		if (type == null) {
			throw new IllegalStateException("The order attribute type " + REASON_TYPE + " is missing, so the reason cannot be kept");
		}
		return type;
	}

	// --- for the pages -------------------------------------------------------------------------------

	/**
	 * What a page shows before a medicine is prescribed.
	 *
	 * @param drugUuids the medicines to compare
	 * @return null when there is no such client
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> compare(String patientUuid, Collection<String> drugUuids) {
		return work(connection -> {
			Integer patient = patient(connection, patientUuid);
			if (patient == null) {
				return null;
			}
			Map<String, String> medicines = new LinkedHashMap<String, String>();
			for (Object[] row : rows(connection, "SELECT d.uuid, c.uuid FROM drug d JOIN concept c ON c.concept_id = d.concept_id WHERE d.uuid IN (?)",
			    drugUuids)) {
				medicines.put((String) row[0], (String) row[1]);
			}
			List<Recorded> allergies = allergies(connection, patient);
			Map<String, Object> body = state(connection, patient, allergies);
			Map<String, Set<String>> ingredients = new HashMap<String, Set<String>>();
			Map<String, List<Match>> matches = matches(connection, allergies, new HashSet<String>(medicines.values()), ingredients);
			User user = Context.getAuthenticatedUser();
			Map<String, Object> compared = new LinkedHashMap<String, Object>();
			for (Map.Entry<String, String> medicine : medicines.entrySet()) {
				List<Match> found = matches.get(medicine.getValue());
				Map<String, Object> row = new LinkedHashMap<String, Object>();
				row.put("known", ingredients.get(medicine.getValue()).size() > 1 || isListed(medicine.getValue()));
				row.put("warnings", shown(found));
				KeptReasons.Kept kept = user == null || found.isEmpty() ? null
				        : reasons.find(user.getUserId(), patientUuid, medicine.getValue(), uuids(found), new Date());
				row.put("reason", kept == null ? null : kept.text);
				compared.put(medicine.getKey(), row);
			}
			body.put("medicines", compared);
			return body;
		});
	}

	/**
	 * What a page shows when a prescription is dispensed or a dose is given: the match with the allergies as they are now, and
	 * the reason that was given when it was prescribed.
	 *
	 * @param hidden whether a medicine, by its concept, is hidden from this user (ADR 0016); nothing is said about that one
	 */
	@Transactional(readOnly = true)
	public Map<String, Object> ofPrescriptions(String patientUuid, Collection<String> orderUuids, Predicate<String> hidden) {
		return work(connection -> {
			Integer patient = patient(connection, patientUuid);
			if (patient == null) {
				return null;
			}
			Map<String, String> medicines = new LinkedHashMap<String, String>();
			Map<String, Map<String, Object>> given = new HashMap<String, Map<String, Object>>();
			for (Object[] row : rows(connection, "SELECT o.uuid, c.uuid FROM orders o JOIN drug_order d ON d.order_id = o.order_id "
			        + "JOIN concept c ON c.concept_id = o.concept_id WHERE o.patient_id = ? AND o.uuid IN (?)", orderUuids, patient)) {
				medicines.put((String) row[0], (String) row[1]);
			}
			for (Object[] row : rows(connection, "SELECT o.uuid, a.value_reference, u.uuid, a.date_created FROM orders o "
			        + "JOIN order_attribute a ON a.order_id = o.order_id JOIN order_attribute_type t ON t.order_attribute_type_id = a.attribute_type_id "
			        + "JOIN users u ON u.user_id = a.creator WHERE a.voided = ? AND t.uuid = ? AND o.uuid IN (?)", medicines.keySet(), false, REASON_TYPE)) {
				given.put((String) row[0], reason((String) row[1], (String) row[2], (Date) row[3]));
			}
			List<Recorded> allergies = allergies(connection, patient);
			Map<String, Object> body = state(connection, patient, allergies);
			Map<String, Set<String>> ingredients = new HashMap<String, Set<String>>();
			Map<String, List<Match>> matches = matches(connection, allergies, new HashSet<String>(medicines.values()), ingredients);
			Map<String, Object> compared = new LinkedHashMap<String, Object>();
			for (Map.Entry<String, String> medicine : medicines.entrySet()) {
				Map<String, Object> row = new LinkedHashMap<String, Object>();
				compared.put(medicine.getKey(), row);
				if (hidden.test(medicine.getValue())) {
					row.put("hidden", true);
					continue;
				}
				List<Match> found = matches.get(medicine.getValue());
				Map<String, Object> reason = given.get(medicine.getKey());
				row.put("known", ingredients.get(medicine.getValue()).size() > 1 || isListed(medicine.getValue()));
				row.put("warnings", shown(found));
				row.put("reason", reason);
				// An allergy that the prescriber did not see: recorded later, or before this check.
				row.put("isNew", !found.isEmpty() && (reason == null || !((Collection<?>) reason.remove("seen")).containsAll(allergens(found))));
				if (reason != null) {
					reason.remove("seen");
				}
			}
			body.put("prescriptions", compared);
			return body;
		});
	}

	private static Map<String, Object> reason(String value, String userUuid, Date when) {
		Map<String, Object> reason = new LinkedHashMap<String, Object>();
		List<String> seen = new ArrayList<String>();
		try {
			Map<String, Object> read = MAPPER.readValue(value, new TypeReference<Map<String, Object>>() {});
			reason.put("text", read.get("reason"));
			if (read.get("allergens") instanceof Collection) {
				for (Object one : (Collection<?>) read.get("allergens")) {
					seen.add(String.valueOf(one));
				}
			}
		}
		catch (IOException e) {
			reason.put("text", value);
		}
		List<String> names = new ArrayList<String>();
		for (String one : seen) {
			names.add(conceptName(one));
		}
		reason.put("allergies", names);
		reason.put("by", userName(userUuid));
		reason.put("when", when == null ? null : when.toInstant().toString());
		reason.put("seen", seen);
		return reason;
	}

	/** Keeps a reason until the prescription is saved. Returns what is wrong with it, or null. */
	@Transactional(readOnly = true)
	public String keep(String patientUuid, String drugUuid, String text) {
		String reason = StringUtils.trimToNull(text);
		if (reason == null || reason.length() > LONGEST_REASON) {
			return "Enter a reason of at most " + LONGEST_REASON + " letters";
		}
		return work(connection -> {
			Integer patient = patient(connection, patientUuid);
			List<Object[]> medicine = rows(connection, "SELECT c.uuid, d.name FROM drug d JOIN concept c ON c.concept_id = d.concept_id WHERE d.uuid IN (?)",
			    Collections.singleton(String.valueOf(drugUuid)));
			if (patient == null || medicine.isEmpty()) {
				return "The client or the medicine is not known";
			}
			String concept = (String) medicine.get(0)[0];
			List<Match> matches = matches(connection, allergies(connection, patient), Collections.singleton(concept)).get(concept);
			if (!matches.isEmpty()) {
				reasons.keep(Context.getAuthenticatedUser().getUserId(), patientUuid, concept, reason, uuids(matches), new Date());
			}
			return null;
		});
	}

	/** Which allergies are recorded, and which of them cannot be compared with any medicine. */
	private Map<String, Object> state(Connection connection, Integer patient, List<Recorded> allergies) throws SQLException {
		Map<String, Object> body = new LinkedHashMap<String, Object>();
		body.put("enabled", isEnabled());
		String status = null;
		for (Object[] row : rows(connection, "SELECT p.allergy_status FROM patient p WHERE p.patient_id IN (?)",
		    Collections.singleton(patient))) {
			status = (String) row[0];
		}
		body.put("status", !allergies.isEmpty() ? "LISTED" : Allergies.NO_KNOWN_ALLERGIES.equals(status) ? "NONE" : "NOT_RECORDED");
		List<String> names = new ArrayList<String>();
		for (Recorded allergy : allergies) {
			if (!isCompared(allergy)) {
				names.add(allergy.typed != null ? allergy.typed : conceptName(allergy.allergen));
			}
		}
		body.put("notCompared", names);
		return body;
	}

	private static List<Map<String, Object>> shown(List<Match> matches) {
		List<Map<String, Object>> shown = new ArrayList<Map<String, Object>>();
		for (Match match : matches) {
			Map<String, Object> row = new LinkedHashMap<String, Object>();
			row.put("allergy", conceptName(match.allergy.allergen));
			row.put("by", match.isGroup ? "GROUP" : "INGREDIENT");
			row.put("ingredient", conceptName(match.ingredient));
			shown.add(row);
		}
		return shown;
	}

	// --- comparing -----------------------------------------------------------------------------------

	private boolean isCompared(Recorded allergy) {
		return allergy.isMedicine && (allergy.isSubstance || groups().containsKey(allergy.allergen));
	}

	private boolean isListed(String concept) {
		for (Set<String> members : groups().values()) {
			if (members.contains(concept)) {
				return true;
			}
		}
		return false;
	}

	private Map<String, List<Match>> matches(Connection connection, List<Recorded> allergies, Set<String> medicines) throws SQLException {
		return matches(connection, allergies, medicines, new HashMap<String, Set<String>>());
	}

	/** @param ingredients filled with each medicine and its ingredients, the medicine itself among them */
	private Map<String, List<Match>> matches(Connection connection, List<Recorded> allergies, Set<String> medicines,
	        Map<String, Set<String>> ingredients) throws SQLException {
		Set<String> asked = new HashSet<String>(medicines);
		for (Recorded allergy : allergies) {
			if (isCompared(allergy)) {
				asked.add(allergy.allergen);
			}
		}
		for (String one : asked) {
			ingredients.put(one, new LinkedHashSet<String>(Collections.singleton(one)));
		}
		// An item with one ingredient names itself, which tells it from one whose ingredients are not known.
		for (Object[] row : rows(connection, "SELECT DISTINCT c.uuid, i.uuid FROM concept c JOIN drug d ON d.concept_id = c.concept_id "
		        + "JOIN drug_ingredient g ON g.drug_id = d.drug_id JOIN concept i ON i.concept_id = g.ingredient_id WHERE c.uuid IN (?)", asked)) {
			ingredients.get(row[0]).add(row[0].equals(row[1]) ? KNOWN : (String) row[1]);
		}
		Map<String, List<Match>> matches = new HashMap<String, List<Match>>();
		for (String medicine : medicines) {
			List<Match> found = new ArrayList<Match>();
			for (Recorded allergy : isEnabled() ? allergies : Collections.<Recorded> emptyList()) {
				Match match = isCompared(allergy) ? match(allergy, ingredients.get(allergy.allergen), ingredients.get(medicine)) : null;
				if (match != null) {
					found.add(match);
				}
			}
			matches.put(medicine, found);
		}
		return matches;
	}

	/** Stands for "the ingredient is the medicine itself". */
	private static final String KNOWN = "";

	private Match match(Recorded allergy, Set<String> allergens, Set<String> medicine) {
		for (String ingredient : medicine) {
			if (!KNOWN.equals(ingredient) && allergens.contains(ingredient)) {
				return new Match(allergy, false, ingredient);
			}
		}
		for (Map.Entry<String, Set<String>> group : groups().entrySet()) {
			if (group.getKey().equals(allergy.allergen) || !Collections.disjoint(group.getValue(), allergens)) {
				for (String ingredient : medicine) {
					if (group.getValue().contains(ingredient)) {
						return new Match(allergy, true, ingredient);
					}
				}
			}
		}
		return null;
	}

	/** Those of the client, and of the records that were merged into theirs: a merge leaves allergies where they were. */
	private static List<Recorded> allergies(Connection connection, Integer patient) throws SQLException {
		Set<Integer> people = new LinkedHashSet<Integer>(Collections.singleton(patient));
		for (Collection<Integer> next = new ArrayList<Integer>(people); !next.isEmpty();) {
			Set<Integer> merged = new LinkedHashSet<Integer>();
			for (Object[] row : rows(connection, "SELECT m.loser_person_id FROM person_merge_log m WHERE m.voided = ? AND "
			        + "m.winner_person_id IN (?)", next, false)) {
				merged.add(((Number) row[0]).intValue());
			}
			merged.removeAll(people);
			people.addAll(merged);
			next = merged;
		}
		List<Recorded> allergies = new ArrayList<Recorded>();
		Set<String> seen = new HashSet<String>();
		for (Object[] row : rows(connection, "SELECT a.uuid, c.uuid, a.non_coded_allergen, a.allergen_type, k.name FROM allergy a "
		        + "JOIN concept c ON c.concept_id = a.coded_allergen JOIN concept_class k ON k.concept_class_id = c.class_id "
		        + "WHERE a.voided = ? AND a.patient_id IN (?) ORDER BY a.allergy_id", people, false)) {
			Recorded allergy = new Recorded();
			allergy.uuid = (String) row[0];
			allergy.allergen = (String) row[1];
			allergy.typed = StringUtils.trimToNull((String) row[2]);
			allergy.isMedicine = allergy.typed == null && "DRUG".equals(row[3]);
			allergy.isSubstance = "Drug".equals(row[4]);
			if (seen.add(allergy.typed + "/" + allergy.allergen)) {
				allergies.add(allergy);
			}
		}
		return allergies;
	}

	// --- settings and reading ------------------------------------------------------------------------

	public boolean isEnabled() {
		return !"false".equalsIgnoreCase(StringUtils.trimToEmpty(setting(GP_ENABLED)));
	}

	/** Group concept to the ingredients in it. A setting that cannot be read compares no groups, and says so in the log. */
	@SuppressWarnings("unchecked")
	private Map<String, Set<String>> groups() {
		String value = StringUtils.trimToEmpty(setting(GP_GROUPS));
		Object[] read = groups;
		if (value.equals(read[0])) {
			return (Map<String, Set<String>>) read[1];
		}
		Map<String, Set<String>> found = new LinkedHashMap<String, Set<String>>();
		if (!value.isEmpty()) {
			try {
				found = MAPPER.readValue(value, new TypeReference<LinkedHashMap<String, Set<String>>>() {});
			}
			catch (IOException e) {
				log.error("{} cannot be read, so medicines are not compared by group", GP_GROUPS);
			}
		}
		groups = new Object[] { value, found };
		return found;
	}

	private static String setting(String property) {
		return asSystem(PrivilegeConstants.GET_GLOBAL_PROPERTIES, () -> Context.getAdministrationService().getGlobalProperty(property));
	}

	private static String conceptName(String uuid) {
		Concept concept = asSystem(PrivilegeConstants.GET_CONCEPTS, () -> Context.getConceptService().getConceptByUuid(uuid));
		return concept == null || concept.getName() == null ? uuid : concept.getName().getName();
	}

	private static String userName(String uuid) {
		User user = asSystem(PrivilegeConstants.GET_USERS, () -> Context.getUserService().getUserByUuid(uuid));
		if (user == null) {
			return null;
		}
		return user.getPersonName() == null ? user.getUsername() : user.getPersonName().getFullName();
	}

	private static <T> T asSystem(String privilege, Supplier<T> read) {
		Context.addProxyPrivilege(privilege);
		try {
			return read.get();
		}
		finally {
			Context.removeProxyPrivilege(privilege);
		}
	}

	private static Integer patient(Connection connection, String uuid) throws SQLException {
		for (Object[] row : rows(connection, "SELECT p.patient_id FROM patient p JOIN person n ON n.person_id = p.patient_id WHERE n.uuid IN (?)",
		    Collections.singleton(String.valueOf(uuid)))) {
			return ((Number) row[0]).intValue();
		}
		return null;
	}

	private interface Read<T> {

		T of(Connection connection) throws SQLException;
	}

	private <T> T work(Read<T> read) {
		return sessionFactory.getCurrentSession().doReturningWork(read::of);
	}

	/** Runs a query whose one list is {@code IN (?)}. The other values come before it. */
	private static List<Object[]> rows(Connection connection, String sql, Collection<?> list, Object... others) throws SQLException {
		List<Object[]> rows = new ArrayList<Object[]>();
		if (list.isEmpty()) {
			return rows;
		}
		List<Object> values = new ArrayList<Object>(Arrays.asList(others));
		values.addAll(list);
		try (PreparedStatement statement = connection.prepareStatement(
		    sql.replace("IN (?)", "IN (" + StringUtils.repeat("?", ", ", list.size()) + ")"))) {
			for (int i = 0; i < values.size(); i++) {
				statement.setObject(i + 1, values.get(i));
			}
			try (ResultSet rs = statement.executeQuery()) {
				int columns = rs.getMetaData().getColumnCount();
				while (rs.next()) {
					Object[] row = new Object[columns];
					for (int i = 0; i < columns; i++) {
						row[i] = rs.getMetaData().getColumnType(i + 1) == java.sql.Types.TIMESTAMP ? rs.getTimestamp(i + 1) : rs.getObject(i + 1);
						if (row[i] instanceof java.sql.Clob) {
							row[i] = rs.getString(i + 1);
						}
					}
					rows.add(row);
				}
			}
		}
		return rows;
	}
}
