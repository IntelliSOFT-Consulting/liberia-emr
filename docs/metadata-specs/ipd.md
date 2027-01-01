# Metadata specification — Inpatient (admission, ward round, discharge)

Implemented by `content-packages/content-liberia-opd-ipd/` (LE-29, inpatient part). The outpatient
part is in [opd.md](opd.md).

> Status: **first cut.** Items marked ⚠ need the clinical team, the MOH or the terminology owner.

---

## 1. Forms

All three appear under *Inpatient* in Clinical forms. The Discharge Summary is version 1.1 (LE-668); its
version 1.0 is frozen as `form.discharge-summary.v1-0`. The other two are version 1.0.

| Form | Variable | Records |
| --- | --- | --- |
| Inpatient Admission Form | `form.inpatient-admission` | Reason (required), admitting and other diagnoses, history, examination, allergies, initial plan |
| Ward Round Note | `form.ward-round-note` | Subjective, objective, assessment, plan; fluid intake and output in mL with the hours covered; nursing note |
| Discharge Summary | `form.discharge-summary` | Discharge type (required), final and other diagnoses, procedures, results and medicines of the admission (§1.1), condition at discharge, medicines to continue at home, home-care instructions, follow-up date |

- The Ward Round Note serves doctors and nurses. Every question is optional, but an empty note
  cannot be saved.
- Vital signs, medicines, tests and the allergy list stay in their own apps. The forms point to them.
- Diagnoses are saved as `encounter_diagnosis`, *provisional*, as on the OPD form (opd.md §5.1).
- The Discharge Summary shows only what applies to the discharge type:

| Discharge type | Also asks or shows |
| --- | --- |
| Home, Against medical advice | Condition, medicines reminder, medicines to continue at home, home-care instructions, follow-up date |
| Transferred to another facility | Facility (required), condition |
| Absconded | Nothing more |
| Died | A reminder to use *Mark patient deceased*, where the date and cause of death are entered |

- A follow-up date is CIEL 5096, so saving it books an Outpatient Department appointment
  (`liberiaemr.nextContactDateConceptUuid`). If the discharge type is later corrected to *Died*, the
  appointment stays: cancel it by hand.

### 1.1 Results and medicines from the chart (LE-668)

The DAK document (EMR.G) asks for a summary drafted from the chart, which the clinician confirms. Three
text questions of the Discharge Summary show a list from the chart above the text box:

| Question | Lists |
| --- | --- |
| Laboratory results of this admission | Name, value, unit, date and the server's flag. Also tests ordered in the visit that have no result |
| Medicines prescribed during this admission | Medicine, dose and instructions as ordered, start, and *Active*, *STOPPED*, *ENDED* or *Not started* with the date; what the pharmacy recorded |
| Medicines to continue at home | Only prescriptions that are active or not yet started. Shown for *Home* and *Against medical advice* |

**The clinician decides.** Nothing is ticked and nothing is written until the user ticks lines and presses
*Add the ticked lines to the text below*. Lines go below the text already there, which can always be
edited. The form saves only the text. Opening a saved summary never changes it. No rule sorts medicines
into ward and home, and writing a medicine here does not order it.

**The period.** It starts at the latest *Admission* on the Wards page in the visit. If the user cannot see
one, it starts at the Inpatient Admission Form. If there is neither, the form says that the admission date
is not known and lists from the start of the visit. With no visit, it lists nothing and says so. It ends
now, at the end of the visit, or at the date of the summary being edited.

- Items from earlier in the visit, and items from after the ward discharge, are listed and marked in words
  that are saved with the line.
- Results from before the visit, and medicines that ended before it, are left out. A medicine started
  before the visit and still running is listed as *Started before this admission*.
- When a summary is edited, items after its date are counted, not listed. The state of a medicine is
  always that of today, so one stopped since then reads as stopped.

**What the lists cannot show.**

- Results are those of tests that were ordered in the EMR. A test recorded only on a form, such as a
  malaria RDT on the OPD form, is not listed.
- A flag is shown only when the server holds one. No flag does not mean normal, and the form says so.
- Medicines are prescriptions. Doses given on the ward are on the Medication chart page ([medication-chart.md](medication-chart.md)),
  not in this list.
- *Dispensed* appears only when the prescription is complete. A part dispense does not show.

**When something is missing.**

| Case | The form shows |
| --- | --- |
| A request or any page of a list fails | Nothing from that list, and that this does not mean there are none. The text box works and the form saves |
| The user may not read the orders or the module, the server refuses, or it lists fewer orders than it counts | *Not available to you*, never *none* |
| The user lacks the module privilege but the server returns some items | The items, and that the list can be incomplete |

| Role that writes this form | Results | Medicines |
| --- | --- | --- |
| Physician Assistant, Facility in-charge | Yes | Yes |
| Systems Administrator | Not available to you (no access to orders) | Not available to you (no access to orders) |
| Nurse | Not available to you (no Laboratory access) | Yes |

Physician Assistants and Facility in-charges cannot read ward admissions, so for them the period starts at
the Inpatient Admission Form or the visit.

**Release order.** The lists are in `esm-liberia-patient-chart-extension` (`src/discharge-chart/`). Until
`distro.properties` pins a version that has them, the three questions do not appear and the rest of the
form works and saves as version 1.0 did.

### 1.2 Printed summary (LE-673)

A saved Discharge Summary is printed from the **Visits** page of the chart, versions 1.0 and 1.1. The way it is
printed, and the rules for hidden and missing values, are those of the referral letter
([referral.md](referral.md) §5). The layout is a **draft**. Notices and next steps on the form are not printed.

| Question | When blank |
| --- | --- |
| Discharge type, final diagnosis, laboratory results | *Not recorded* |
| Condition at discharge | *Not recorded* for *Home*, *Against medical advice* and *Transferred*; otherwise left out |
| Medicines to continue at home, home-care instructions, follow-up date | *Not recorded* for *Home* and *Against medical advice*; otherwise left out |
| Facility transferred to | *Not recorded* for *Transferred*; otherwise left out |
| Other diagnosis, procedures, medicines prescribed during the admission | Left out |

Version 1.0 did not ask for results or medicines, so its print does not mention them. Diagnoses are printed
without *provisional*. Settings are in `printLetters` of `config-opd.json`.

## 2. Concepts

| Question | Variable | Source |
| --- | --- | --- |
| History summary | `concept.ciel.history-presenting-complaint` | CIEL 1390 |
| Examination summary | `concept.ciel.general-exam-findings` | Already used by OPD |
| Known allergies, plan, facility transferred to | `concept.known-allergies`, `concept.treatment-plan`, `concept.referral-destination` | Local, already used by OPD |
| Subjective, Objective | `concept.ciel.subjective-note`, `concept.ciel.objective-note` | CIEL 167954, 167955 |
| Follow-up date | `concept.ciel.followup-date` | CIEL 5096 |
| Discharge type: Died | `concept.ciel.disposition-died` | CIEL 159 |
| Results during admission, medicines during admission, medicines to continue at home | `concept.ipd.admission-results`, `concept.ipd.admission-medicines`, `concept.ipd.home-medicines` | Local, `concepts-discharge-chart-opd-ipd.csv` |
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

About results and medicines on the Discharge Summary (LE-668):

6. Nurses can write the summary but not read laboratory results. Should they see them here, or should a
   clinician complete that part?
7. Which roles should read the Discharge Summary, now that it can hold results and medicines?
8. Must some results never be copied into the summary, HIV results for example?
9. Should tests with no result at discharge be listed, as they are now, and who follows them up?
10. Is it right to list results and medicines from earlier in the same visit, marked, such as those from
    the emergency or outpatient room?
11. Must the medicines to continue at home be filled in before the summary can be saved? It is optional
    now.
12. Should point-of-care tests recorded on forms be listed as well?
13. When a medicine is stopped after the summary was saved, should anyone be told to correct the summary?
14. ~~Should the Facility in-charge see laboratory results and medicines here?~~ Yes, to read them (product owner,
    1 January 2027, LE-694).

About the printed summary (LE-673), with questions 13 to 16 of [referral.md](referral.md) §8:

15. Is the summary given to the client, sent to a facility, or both? Should the client get laboratory results and
    diagnoses on paper?
16. Should it say that a diagnosis is provisional?
17. Are the admission date and a summary of the stay needed on it? The form does not ask for them.

## 6. Not included

Nursing care plans, bed assignment roles, ward requests (§3),
and inpatient indicators.
