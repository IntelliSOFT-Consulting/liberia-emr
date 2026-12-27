# Metadata specification — Inpatient (admission, ward round, discharge)

Implemented by `content-packages/content-liberia-opd-ipd/` (LE-29, inpatient part). The outpatient
part is in [opd.md](opd.md).

> Status: **first cut.** Items marked ⚠ need the clinical team, the MOH or the terminology owner.

---

## 1. Forms

All three are version 1.0 and appear under *Inpatient* in Clinical forms.

| Form | Variable | Records |
| --- | --- | --- |
| Inpatient Admission Form | `form.inpatient-admission` | Reason (required), admitting and other diagnoses, history, examination, allergies, initial plan |
| Ward Round Note | `form.ward-round-note` | Subjective, objective, assessment, plan; fluid intake and output in mL with the hours covered; nursing note |
| Discharge Summary | `form.discharge-summary` | Discharge type (required), final and other diagnoses, procedures, condition at discharge, home-care instructions, follow-up date |

- The Ward Round Note serves doctors and nurses. Every question is optional, but an empty note
  cannot be saved.
- Vital signs, medicines, tests and the allergy list stay in their own apps. The forms point to them.
- Diagnoses are saved as `encounter_diagnosis`, *provisional*, as on the OPD form (opd.md §5.1).
- The Discharge Summary shows only what applies to the discharge type:

| Discharge type | Also asks or shows |
| --- | --- |
| Home, Against medical advice | Condition, medicines reminder, home-care instructions, follow-up date |
| Transferred to another facility | Facility (required), condition |
| Absconded | Nothing more |
| Died | A reminder to use *Mark patient deceased*, where the date and cause of death are entered |

- A follow-up date is CIEL 5096, so saving it books an Outpatient Department appointment
  (`liberiaemr.nextContactDateConceptUuid`). If the discharge type is later corrected to *Died*, the
  appointment stays: cancel it by hand.

## 2. Concepts

| Question | Variable | Source |
| --- | --- | --- |
| History summary | `concept.ciel.history-presenting-complaint` | CIEL 1390 |
| Examination summary | `concept.ciel.general-exam-findings` | Already used by OPD |
| Known allergies, plan, facility transferred to | `concept.known-allergies`, `concept.treatment-plan`, `concept.referral-destination` | Local, already used by OPD |
| Subjective, Objective | `concept.ciel.subjective-note`, `concept.ciel.objective-note` | CIEL 167954, 167955 |
| Follow-up date | `concept.ciel.followup-date` | CIEL 5096 |
| Discharge type: Died | `concept.ciel.disposition-died` | CIEL 159 |
| Everything else | `concept.ipd.*` | Local, `concepts-inpatient-opd-ipd.csv` |

⚠ Terminology owner: the `concept.ipd.*` concepts have no CIEL mapping. The
reference-application OCL exports that content-common fetches have no usable term. The MOH's own OCL
collections and the full CIEL were not searched. Do that before the first release.

## 3. What admits, moves and discharges a patient

**The Wards page does, and nothing else.** emrapi works out who is on a ward from three encounter
types in the patient's active visit:

| Encounter type | Mapping code | Effect |
| --- | --- | --- |
| Admission | `emr.admissionEncounterType` | On the ward, at the encounter's location |
| Transfer | `emr.transferWithinHospitalEncounterType` | On the new ward |
| Discharge | `emr.exitFromInpatientEncounterType` | Off the ward |

It does not look at which form wrote the encounter. A form saved on one of these types would itself
admit or discharge the patient, at the user's login location and without the ward knowing.

- The three forms save on **Inpatient Note**, so saving, editing or deleting one never moves the
  patient. Never change their encounter type to Admission, Transfer or Discharge.
- They do not save *Inpatient patient disposition* (CIEL 169402), which emrapi can read as a request.
- *Discharge type* explains the discharge. It is not the discharge.
- `metadatatermmappings-opd-ipd.csv` holds the mappings. Without them the Wards page can neither
  admit nor discharge.

| Step | Where |
| --- | --- |
| Admit | Wards → *Manage* → *Add patient to ward*. The patient needs an active visit. |
| Move to another ward | The same, from the new ward |
| Discharge | Wards → the patient → *Discharge* → *Confirm discharge* |
| End the visit | Also takes the patient off the ward list, without a Discharge encounter |
| *Mark patient deceased* | Does not discharge. Discharge on the Wards page as well |

⚠ **The form and the ward list can differ, and nothing warns.** A saved Discharge Summary, *Died*
included, leaves the patient on the ward until someone confirms the discharge on the Wards page. The
forms can also be saved for a client who was never admitted, and an open visit never ends by itself.
Until there is a report for this, each ward should compare its list with its patients every day, and
acceptance testing should include one full admission, transfer, discharge and death.

⚠ **Admission and transfer requests are not set up.** They need an emrapi `dispositionConfig.json`.
Loading one makes emrapi treat *Admitted* and *Referred* on the OPD form as ward requests. That form
does not ask for a ward, and the pinned ward app (11.1.0) cannot show a request that has none. Add
the ward question to OPD first.

## 4. Access

All three forms belong to the *General Consultation* module, the closest in the access matrix. The
matrix has no inpatient module.

⚠ MOH to confirm, together with who may admit, discharge and assign beds.

## 5. Open questions ⚠

1. Is a diagnosis mandatory at admission and at discharge, and should the final diagnosis be saved
   as *confirmed*?
2. Are the discharge types and the four conditions at discharge the MOH's own lists?
3. Should fluid balance be split by route (oral, IV, urine, drain), and over which periods?
4. Is a summary of the hospital stay needed on the Discharge Summary?
5. Should nurses have a separate form?

## 6. Not included

Medication administration charting, nursing care plans, bed assignment roles, ward requests (§3),
and inpatient indicators.
