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

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.openmrs.DrugOrder;
import org.openmrs.Encounter;
import org.openmrs.Obs;
import org.openmrs.Order;
import org.openmrs.OrderType;
import org.openmrs.TestOrder;
import org.openmrs.module.liberiaemr.ContentUuids;

/**
 * Ownership from server-owned form, encounter type, and order-type ancestry.
 * Concept values are not evidence. Triage, Vitals, and appointments stay outside the model.
 */
public final class ModuleRecordClassifier {
	public static final class Ownership {
		public final ModuleAccess module;
		public final boolean excluded;
		public final boolean ambiguous;

		private Ownership(ModuleAccess module, boolean excluded, boolean ambiguous) {
			this.module = module;
			this.excluded = excluded;
			this.ambiguous = ambiguous;
		}

		public static Ownership protectedModule(ModuleAccess module) { return new Ownership(module, false, false); }
		public static Ownership excluded() { return new Ownership(null, true, false); }
		public static Ownership ambiguous() { return new Ownership(null, false, true); }
		public static Ownership unrelated() { return new Ownership(null, false, false); }
		public boolean isUnrelated() { return module == null && !excluded && !ambiguous; }
	}

	private static final class FormRule {
		final ModuleAccess module;
		final String encounterType;
		FormRule(ModuleAccess module, String encounterType) {
			this.module = module;
			this.encounterType = encounterType;
		}
	}

	private final Map<String, ModuleAccess> dedicatedTypes = new HashMap<>();
	private final Map<String, FormRule> forms = new HashMap<>();
	private final Set<String> excludedTypes = new HashSet<>();
	private final String triageForm;

	public ModuleRecordClassifier() {
		triageForm = uuid("form.triage");
		excludedTypes.add(uuid("encountertype.triage"));
		excludedTypes.add(uuid("encountertype.vitals"));
		type(ModuleAccess.TB_SCREENING, "tb-screening");
		type(ModuleAccess.ANC, "anc", "anc-initial", "anc-followup");
		// One attempt to reach a woman who missed an antenatal contact (LE-671): the antenatal row, as her visits.
		type(ModuleAccess.ANC, "anc-followup-attempt");
		form(ModuleAccess.ANC, "anc-followup-attempt", "anc-followup-attempt");
		type(ModuleAccess.PNC, "pnc", "mch-pnc");
		// The approved matrix has no cancer screening row. Family Planning is the module both nurses and
		// midwives write (LE-352); a row of its own needs MOH approval.
		type(ModuleAccess.FAMILY_PLANNING, "family-planning", "mch-family-planning", "cancer-screening");
		type(ModuleAccess.LABOR_AND_DELIVERY, "labor-delivery", "labour-admission", "delivery", "partograph");
		dedicatedTypes.put(uuid("encountertypes.lab-results"), ModuleAccess.LABORATORY);
		// Who has seen a critical result (LE-720). Its view privilege is held by no role: it is read with the result only.
		type(ModuleAccess.LABORATORY, "critical-result-seen");
		dedicatedTypes.put(uuid("encountertypes.immunizations"), ModuleAccess.IMMUNIZATION);
		// A dose on the medication chart (LE-710) is read with the prescription it belongs to. See DoseWrites for who records one.
		type(ModuleAccess.PHARMACY, "medication-dose");
		// The approved matrix has no referral row (LE-648). A referral repeats what the consultation found, so
		// only the roles that may already read that can open it. Midwives cannot; MOH to decide.
		type(ModuleAccess.GENERAL_CONSULTATION, "referral");
		form(ModuleAccess.GENERAL_CONSULTATION, "referral", "referral");
		// The approved matrix has no row for deaths (LE-709). The forms that record one are mostly General
		// Consultation, so the cause is open to the same roles. Midwives cannot; MOH to decide.
		type(ModuleAccess.GENERAL_CONSULTATION, "death-notification");
		form(ModuleAccess.GENERAL_CONSULTATION, "death-notification", "death-notification");
		// The approved matrix has no imaging row (LE-716). The request and its result are in one encounter, without a form.
		// See EncounterListAccess for who writes it. Midwives stay out until the MOH decides.
		type(ModuleAccess.GENERAL_CONSULTATION, "imaging");
		// The approved matrix has no nutrition row. General Consultation is the closest (LE-350);
		// a row of its own needs MOH approval.
		type(ModuleAccess.GENERAL_CONSULTATION, "nutrition-admission", "nutrition-followup");
		form(ModuleAccess.GENERAL_CONSULTATION, "nutrition-admission", "nutrition-admission");
		form(ModuleAccess.GENERAL_CONSULTATION, "nutrition-followup", "nutrition-followup");
		// The approved matrix has no NCD row either (LE-646). Hypertension and diabetes are seen in consultation.
		type(ModuleAccess.GENERAL_CONSULTATION, "ncd-visit");
		form(ModuleAccess.GENERAL_CONSULTATION, "ncd-visit", "ncd-visit");
		form(ModuleAccess.TB_SCREENING, "tb-screening", "tb-screening");
		// The approved matrix has no HIV row (LE-657). Every role that writes General Consultation may already read
		// HIV results under PNC or Laboratory; Midwife and Lab Technician stay out until the MOH decides.
		type(ModuleAccess.GENERAL_CONSULTATION, "hiv-testing", "hiv-care-visit");
		form(ModuleAccess.GENERAL_CONSULTATION, "hiv-testing", "hiv-testing");
		form(ModuleAccess.GENERAL_CONSULTATION, "hiv-care-visit", "hiv-care-visit");
		// The approved matrix has no sexual and reproductive health row (LE-666). Midwives stay out until the MOH decides.
		type(ModuleAccess.GENERAL_CONSULTATION, "srh-visit");
		form(ModuleAccess.GENERAL_CONSULTATION, "srh-visit", "srh-visit");
		// A module of its own (LE-351): no job role holds it, only the additional role of a named provider.
		type(ModuleAccess.PRIVATE_CONSULTATION, "private-consultation");
		form(ModuleAccess.PRIVATE_CONSULTATION, "private-consultation", "private-consultation");
		// The approved matrix has no emergency row (LE-647). Midwives cannot write General Consultation,
		// although obstetric emergencies are theirs; a row of its own needs MOH approval.
		type(ModuleAccess.GENERAL_CONSULTATION, "emergency-assessment");
		form(ModuleAccess.GENERAL_CONSULTATION, "emergency-assessment", "emergency-assessment");
		// The approved matrix has no child health row (LE-656). Sick children are seen in consultation; MOH to confirm.
		type(ModuleAccess.GENERAL_CONSULTATION, "sick-child-assessment");
		form(ModuleAccess.GENERAL_CONSULTATION, "sick-child-assessment", "sick-child-assessment");
		form(ModuleAccess.GENERAL_CONSULTATION, "opd-consultation", "consultation");
		// Forms 2.0 to 2.3 stay owned after the bump to 2.4. An unknown form on Consultation is unrelated,
		// and unrelated records are readable without the General Consultation privilege.
		form(ModuleAccess.GENERAL_CONSULTATION, "opd-consultation-form.v2-0", "consultation");
		form(ModuleAccess.GENERAL_CONSULTATION, "opd-consultation-form.v2-1", "consultation");
		form(ModuleAccess.GENERAL_CONSULTATION, "opd-consultation-form.v2-2", "consultation");
		form(ModuleAccess.GENERAL_CONSULTATION, "opd-consultation-form.v2-3", "consultation");
		// The inpatient forms (LE-29), all saved on Inpatient Note. Discharge Summary 1.0 stays owned after the 1.1 bump (LE-668).
		for (String form : new String[] { "inpatient-admission", "ward-round-note", "discharge-summary", "discharge-summary.v1-0" }) {
			forms.put(uuid("form." + form), new FormRule(ModuleAccess.GENERAL_CONSULTATION, uuid("encountertypes.inpatient-note")));
		}
		form(ModuleAccess.ANC, "anc-initial", "anc-initial");
		form(ModuleAccess.ANC, "anc-followup", "anc-followup");
		form(ModuleAccess.ANC, "anc-national", "consultation");
		// Earlier ANC versions stay owned. scripts/validate/form-access.sh fails when a version is missing here.
		form(ModuleAccess.ANC, "anc-initial-visit.v1-0", "anc-initial");
		form(ModuleAccess.ANC, "anc-initial-visit.v1-1", "anc-initial");
		form(ModuleAccess.ANC, "anc-initial-visit.v1-2", "anc-initial");
		form(ModuleAccess.ANC, "anc-initial-visit.v1-3", "anc-initial");
		form(ModuleAccess.ANC, "anc-initial-visit.v1-4", "anc-initial");
		form(ModuleAccess.ANC, "anc-initial-visit.v1-5", "anc-initial");
		form(ModuleAccess.ANC, "anc-follow-up-visit.v1-0", "anc-followup");
		form(ModuleAccess.ANC, "anc-follow-up-visit.v1-1", "anc-followup");
		form(ModuleAccess.ANC, "anc-follow-up-visit.v1-2", "anc-followup");
		form(ModuleAccess.ANC, "anc-follow-up-visit.v1-3", "anc-followup");
		form(ModuleAccess.ANC, "anc-follow-up-visit.v1-4", "anc-followup");
		form(ModuleAccess.ANC, "1-anc-form.v1-1", "consultation");
		form(ModuleAccess.ANC, "anc-form.v1-0", "consultation");
		form(ModuleAccess.ANC, "anc-form.v1-1", "consultation");
		form(ModuleAccess.PNC, "pnc-visit", "mch-pnc");
		form(ModuleAccess.PNC, "newborn-pnc", "mch-pnc");
		// Both PNC forms 1.0 and 1.1 stay owned after the bumps (LE-341, LE-700).
		form(ModuleAccess.PNC, "mother-pnc.v1-0", "mch-pnc");
		form(ModuleAccess.PNC, "mother-pnc.v1-1", "mch-pnc");
		form(ModuleAccess.PNC, "newborn-pnc.v1-0", "mch-pnc");
		form(ModuleAccess.PNC, "newborn-pnc.v1-1", "mch-pnc");
		form(ModuleAccess.PNC, "pnc-national", "consultation");
		// The approved matrix has no kangaroo mother care row (LE-649). PNC is the closest: it owns Newborn PNC.
		type(ModuleAccess.PNC, "kmc");
		form(ModuleAccess.PNC, "kmc-enrolment", "kmc");
		form(ModuleAccess.PNC, "kmc-daily", "kmc");
		form(ModuleAccess.PNC, "kmc-end", "kmc");
		// A birth that Labor and Delivery did not record, from postnatal care (LE-709).
		type(ModuleAccess.PNC, "birth-record");
		form(ModuleAccess.PNC, "birth-record", "birth-record");
		form(ModuleAccess.FAMILY_PLANNING, "family-planning", "mch-family-planning");
		// Form 2.2 stays owned after the 2.3 bump.
		form(ModuleAccess.FAMILY_PLANNING, "3-family-planning.v2-2", "mch-family-planning");
		form(ModuleAccess.FAMILY_PLANNING, "family-planning-national", "consultation");
		form(ModuleAccess.FAMILY_PLANNING, "cancer-screening", "cancer-screening");
		form(ModuleAccess.IMMUNIZATION, "immunization", "consultation");
		// Immunization 1.0 to 1.18 stay owned.
		for (int minor = 0; minor <= 18; minor++) {
			form(ModuleAccess.IMMUNIZATION, "immunization.v1-" + minor, "consultation");
		}
		form(ModuleAccess.IMMUNIZATION, "aefi", "consultation");
		for (String form : new String[] { "first-and-second-stage-of-labor-and-delivery", "partograph",
		        "third-stage-of-labor-and-delivery", "fourth-stage-monitoring-for-woman-and-baby" }) {
			form(ModuleAccess.LABOR_AND_DELIVERY, form, "labor-delivery");
		}
		// Frozen versions stay owned after a bump (LE-637, LE-341, LE-709): an unknown form on this type is ambiguous.
		form(ModuleAccess.LABOR_AND_DELIVERY, "1-first-and-second-stage-of-labor-and-delivery.v1-2", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "1-first-and-second-stage-of-labor-and-delivery.v1-3", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "3-third-stage-of-labor-and-delivery.v1-0", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "3-third-stage-of-labor-and-delivery.v1-1", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "3-third-stage-of-labor-and-delivery.v1-2", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "3-third-stage-of-labor-and-delivery.v1-3", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "4-fourth-stage-monitoring-for-woman-and-baby.v1-1", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "4-fourth-stage-monitoring-for-woman-and-baby.v1-2", "labor-delivery");
		form(ModuleAccess.LABOR_AND_DELIVERY, "4-fourth-stage-monitoring-for-woman-and-baby.v1-3", "labor-delivery");
	}

	private static String uuid(String key) { return ContentUuids.get("var." + key + ".uuid"); }

	private void type(ModuleAccess module, String... names) {
		for (String name : names) { dedicatedTypes.put(uuid("encountertype." + name), module); }
	}

	private void form(ModuleAccess module, String name, String encounterType) {
		forms.put(uuid("form." + name), new FormRule(module, uuid("encountertype." + encounterType)));
	}

	/** Uuids of the encounter types that belong to this module alone. */
	public Set<String> encounterTypes(ModuleAccess module) {
		Set<String> types = new HashSet<>();
		for (Map.Entry<String, ModuleAccess> type : dedicatedTypes.entrySet()) {
			if (type.getValue() == module) { types.add(type.getKey()); }
		}
		return types;
	}

	/** Appointments are outside this model. This is not a grant. */
	public Ownership appointment() { return Ownership.excluded(); }

	/**
	 * When {@code serverTypeUuid} is set it is the type stored with the form, not a second label.
	 * A mismatch with {@code submittedTypeUuid} is untrusted.
	 */
	public Ownership assessEncounterIdentity(String formUuid, String serverTypeUuid, String submittedTypeUuid) {
		if (serverTypeUuid != null && submittedTypeUuid != null && !serverTypeUuid.equals(submittedTypeUuid)) {
			FormRule rule = formUuid == null ? null : forms.get(formUuid);
			if (rule == null && excludedTypes.contains(serverTypeUuid) && excludedTypes.contains(submittedTypeUuid)) {
				return Ownership.excluded();
			}
			return Ownership.ambiguous();
		}
		String type = serverTypeUuid != null ? serverTypeUuid : submittedTypeUuid;
		if (type == null) { return Ownership.ambiguous(); }
		FormRule rule = formUuid == null ? null : forms.get(formUuid);
		if (excludedTypes.contains(type)) {
			return rule == null ? Ownership.excluded() : Ownership.ambiguous();
		}
		if (triageForm.equals(formUuid)) { return Ownership.ambiguous(); }
		if (rule != null) {
			return rule.encounterType.equals(type) ? Ownership.protectedModule(rule.module) : Ownership.ambiguous();
		}
		if (formUuid != null) {
			return dedicatedTypes.containsKey(type) ? Ownership.ambiguous() : Ownership.unrelated();
		}
		ModuleAccess dedicated = dedicatedTypes.get(type);
		return dedicated == null ? Ownership.unrelated() : Ownership.protectedModule(dedicated);
	}

	public Ownership assessStoredEncounter(Encounter encounter) {
		if (encounter == null || encounter.getEncounterType() == null || encounter.getEncounterType().getUuid() == null) {
			return Ownership.ambiguous();
		}
		String form = encounter.getForm() == null ? null : encounter.getForm().getUuid();
		String type = encounter.getEncounterType().getUuid();
		return assessEncounterIdentity(form, type, type);
	}

	/** A type that is neither Drug nor Test is unrelated. Conflicting ancestry is ambiguous. */
	public Ownership assessOrder(Order order) {
		if (order == null) { return Ownership.ambiguous(); }
		// REST binds a TestOrder or DrugOrder before OpenMRS assigns its order type inside save.
		if (order.getOrderType() == null) {
			if (order instanceof DrugOrder) { return Ownership.protectedModule(ModuleAccess.PHARMACY); }
			if (order instanceof TestOrder) { return Ownership.protectedModule(ModuleAccess.LABORATORY); }
			return Ownership.ambiguous();
		}
		Set<String> visited = new HashSet<>();
		boolean drug = false;
		boolean test = false;
		for (OrderType type = order.getOrderType(); type != null; type = type.getParent()) {
			if (type.getUuid() == null || !visited.add(type.getUuid())) { return Ownership.ambiguous(); }
			drug |= OrderType.DRUG_ORDER_TYPE_UUID.equals(type.getUuid());
			test |= OrderType.TEST_ORDER_TYPE_UUID.equals(type.getUuid());
		}
		if ((drug && order instanceof TestOrder) || (test && order instanceof DrugOrder) || (drug && test)) {
			return Ownership.ambiguous();
		}
		if (drug) { return Ownership.protectedModule(ModuleAccess.PHARMACY); }
		if (test) { return Ownership.protectedModule(ModuleAccess.LABORATORY); }
		return Ownership.unrelated();
	}

	/**
	 * Walks the in-memory group. A cycle, a broken parent, or conflicting encounter or order
	 * provenance is ambiguous. Excluded encounter provenance wins over an attached order.
	 */
	public Ownership assessObservation(Obs obs) {
		if (obs == null) { return Ownership.ambiguous(); }
		return walk(obs, new HashSet<Obs>(), new HashSet<ModuleAccess>());
	}

	private Ownership walk(Obs obs, Set<Obs> visited, Set<ModuleAccess> contexts) {
		if (obs == null || !visited.add(obs) || visited.size() > 100) { return Ownership.ambiguous(); }
		Ownership parent = null;
		if (obs.getObsGroup() != null) {
			parent = walk(obs.getObsGroup(), visited, contexts);
			if (parent.ambiguous) { return Ownership.ambiguous(); }
		}
		Ownership encounter = obs.getEncounter() == null ? null : assessStoredEncounter(obs.getEncounter());
		if (obs.getEncounter() != null && (encounter == null || encounter.ambiguous)) { return Ownership.ambiguous(); }
		if ((encounter != null && encounter.excluded) || (parent != null && parent.excluded)) { return Ownership.excluded(); }
		if (encounter != null && encounter.module != null) {
			contexts.add(encounter.module);
			if (contexts.size() > 1) { return Ownership.ambiguous(); }
		}
		Ownership direct = encounter;
		if (obs.getOrder() != null) {
			Ownership order = assessOrder(obs.getOrder());
			if (order.ambiguous) { return Ownership.ambiguous(); }
			if (direct != null && (direct.module == ModuleAccess.LABORATORY || direct.module == ModuleAccess.PHARMACY)
			        && order.module != null && direct.module != order.module) {
				return Ownership.ambiguous();
			}
			if (order.module != null) { direct = order; }
		}
		if (parent == null) { return direct == null ? Ownership.unrelated() : direct; }
		if (obs.getEncounter() == null && obs.getOrder() == null) { return parent; }
		if (direct == null || direct.module == null || parent.module == null || direct.module != parent.module) {
			return Ownership.ambiguous();
		}
		return direct;
	}

	/** A dispense is pharmacy only when its linked order is a drug order. */
	public Ownership assessDispense(Order drugOrder) {
		Ownership order = assessOrder(drugOrder);
		return order.module == ModuleAccess.PHARMACY ? order : Ownership.ambiguous();
	}
}
