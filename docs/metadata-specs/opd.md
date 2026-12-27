# Metadata specification — OPD and Triage (Screening Room / General Consultation)

**First go-live scope.** Written *before* the forms, per the build order in IMPLEMENTATION.md §5. Everything below is implemented by `content-packages/content-liberia-opd-ipd/`.

> Status: **first cut.** Sections marked ⚠ are open and must be closed with the clinical team before forms are written.

Traceability to the DAK covers Business Process C (Screening Room / General Consultation), including Triage and OPD data dictionaries.

---

## 1. Concepts

Reuse CIEL where possible. Local concepts are added only when CIEL has no usable term. 

### Reused from CIEL / LOINC / ICD

**Triage / Vitals**
| Concept | Variable | Type | Note |
| --- | --- | --- | --- |
| Temperature | `concept.ciel.temperature.uuid` | Numeric (°C) | CIEL 5088 |
| Heart rate | `concept.ciel.heart-rate.uuid` | Numeric (bpm) | CIEL 5087 |
| Respiratory rate | `concept.ciel.respiratory-rate.uuid` | Numeric (bpm) | CIEL 5242 |
| Systolic Blood Pressure | `concept.ciel.sbp.uuid` | Numeric (mmHg) | CIEL 5085 |
| Diastolic Blood Pressure | `concept.ciel.dbp.uuid` | Numeric (mmHg) | CIEL 5086 |
| Oxygen Saturation | `concept.ciel.spo2.uuid` | Numeric (%) | CIEL 5092 |
| Weight | `concept.ciel.weight.uuid` | Numeric (kg) | CIEL 5089 |
| Height/Length | `concept.ciel.height.uuid` | Numeric (cm) | CIEL 5090 |
| BMI | `concept.ciel.bmi.uuid` | Numeric | CIEL 1342 |
| MUAC | `concept.ciel.muac.uuid` | Numeric (cm) | CIEL 1343 |

**Clinical History & Assessment**
| Concept | Variable | Type | Note |
| --- | --- | --- | --- |
| Presenting Complaint | `concept.ciel.presenting-complaint.uuid` | Text | CIEL 160531 |
| History of Presenting Complaint | `concept.ciel.history-presenting-complaint.uuid` | Text | CIEL 1390 |
| Past Medical History | `concept.ciel.past-medical-history.uuid` | Text | CIEL 1633 |
| Known Allergies | `concept.ciel.known-allergies.uuid` | Text | |
| Current Medications | `concept.ciel.current-medications.uuid` | Text | |
| General Examination Findings | `concept.ciel.general-exam.uuid` | Text | CIEL 1119 |
| Fever or chills | `concept.ros-fever.uuid` | Coded | Local. Yes / No, patient reported. Triage and OPD |
| Malaria RDT | `concept.ciel.1643.uuid` | Coded | CIEL 1643. Point-of-care result. Triage and OPD |
| Primary diagnosis | none | Diagnosis | Not an obs. See §5.1 |
| Other diagnoses | none | Diagnosis | Not an obs, repeating. See §5.1 |
| Disposition | `concept.ciel.disposition.uuid` | Coded | CIEL 169402. *Died* is CIEL 159, see §5.2 |
| Follow-up Date | `concept.ciel.follow-up-date.uuid` | Date | CIEL 5096 |
| Referral Reason | `concept.ciel.referral-reason.uuid` | Text | CIEL 164359 |

### Declared locally

| Concept | Type | Range |
| --- | --- | --- |
| Triage Category | Coded | Green, Yellow, Orange, Red (Reuse existing OpenMRS concept) |
| Red Emergency Signs | Coded (Multi) | Apnoea, Cyanosis, Severe resp. distress, etc. |
| Yellow Priority Signs | Coded (Multi) | Tiny baby, Abnormal temp, Urgent trauma, etc. |
| Ebola Screening Result | Coded | Positive, Negative |

⚠ **Note on Triage Form/Concepts**:
- We will reuse the existing OpenMRS triage form and concepts, extending them with any missing sections required by the Liberia DAK. New local concepts will only be created if they do not exist in CIEL.
- The Triage Category will not prevent the clinician from proceeding if it is "Red".

---

## 2. Identifiers, locations, providers

- **OPD Number** — facility-scoped register number.
- Triage and OPD locations are declared per site (`location.triage.uuid`, `location.opd.uuid`).
- Providers: `Nurse`, `Physician Assistant`, `Medical Doctor`.

---

## 3. Visit and encounter model

### Visit types

| Visit type | When |
| --- | --- |
| Outpatient | Any general consultation / screening contact |

### Encounter types

| Encounter type | Visit type | Recorded by |
| --- | --- | --- |
| Triage / Vitals | Outpatient | Nurse |
| General Consultation | Outpatient | Physician Assistant / Medical Doctor |

---

## 4. Programmes and workflows

There is no long-term programme enrolment for a standard OPD visit unless the patient is routed to a chronic care program (e.g., TB, HIV). The workflow moves from Triage → Consultation → Lab / Pharmacy → Disposition.

---

## 5. Forms

Two main schemas will be needed:
1. **Triage Form**: Extend the existing OpenMRS triage form to cover vital signs, Ebola screening, triage signs (Yellow/Red), and the Triage Category.
2. **OPD Consultation Form**: Covers chief complaint, history, physical exam, diagnosis, investigations, and disposition.

### 5.1 Fever, malaria test and diagnosis (v2.3)

Triage and OPD v2.3 replace v2.2, which stays frozen for encounters already saved on it. All the
new questions are optional.

| Question | Form | Saved as | Answers |
| --- | --- | --- | --- |
| Fever or chills reported by the patient? | Triage, OPD | obs `concept.ros-fever` | Yes, No |
| Malaria rapid test (RDT) result, if done here | Triage, OPD | obs CIEL 1643 | Positive 703, Negative 664, Indeterminate 1138 |
| Primary diagnosis | OPD | `encounter_diagnosis`, rank 1, provisional | Search, concept class *Diagnosis* |
| Other diagnosis (repeats) | OPD | `encounter_diagnosis`, rank 2, provisional | Search, concept class *Diagnosis* |

- The RDT question is for a test done at the point of care. A test ordered from the laboratory
  keeps its result on the order. A blank answer means no point-of-care test was recorded.
- The form engine fixes the certainty in the form, not per patient. *Provisional* is what the O3
  Visit Note also saves.
- The form engine cannot save a free-text diagnosis. If a diagnosis is missing from the search, add
  the concept.
- Do not put an underscore in the id of a repeating diagnosis question: the form engine reads the
  row number from what follows the first underscore.
- In OPD, advice, follow-up and disposition moved from *Systemic Examination* to a new last page,
  *Plan and Disposition*, so that they follow the diagnosis. Their ids and concepts are unchanged.

⚠ For the clinical team: is a primary diagnosis mandatory to close an OPD visit; is a separate
*confirmed* diagnosis needed; are *P. falciparum* and *P. vivax* results needed for the RDT kit in
use; and is fever alone the definition of suspected malaria (MAL-015)?

### 5.2 Death: *Died* outcome (v2.4) and cause of death

OPD v2.4 replaces v2.3, which stays frozen. *Outcome/Disposition* gains **Died** (CIEL 159), so a
death has an encounter, a facility and a provider. The form does **not** set `person.dead`. When
*Died* is chosen, it tells the provider to save and then use *Actions → Mark patient deceased*.
Reports count deaths from *Mark patient deceased* only.

*Mark patient deceased* lists the answers of the question in `concept.causeOfDeath`, in the order
below. That is now `concept.national.cause-of-death`, not the upstream question `9272a14b-…`. The
upstream question belongs to an OCL export. Initializer's `conceptsets` domain can add answers to
it, but in 2.12.0 it adds an answer again whenever its row is processed again, and it cannot remove
one. A death stores only the answer, so deaths recorded before the change are unaffected.

| Answer | Concept | ICD-10-WHO map in CIEL | `cause_group` |
| --- | --- | --- | --- |
| Malaria | CIEL 116128 | B54 | malaria |
| Tuberculosis | CIEL 112141 | A16.9 | tb |
| HIV disease | CIEL 138405 | B24 | hiv |
| Pneumonia | CIEL 114100 | J18.9 | pneumonia |
| Diarrhoea | CIEL 142412 | A09.9 | diarrhoea |
| Infectious disease † | CIEL 151673 | B99 | infectious |
| Maternal death | ⚠ local | none (chapter O00–O99) | maternal |
| Neonatal death | CIEL 154223 | P96.8 | neonatal |
| Severe acute malnutrition | CIEL 163302 | ⚠ E63.9, not E40–E46 | sam |
| Cardiovascular disease | CIEL 119270 | I51.6 | cvd |
| Stroke (cerebrovascular accident) | CIEL 111103 | I64 | cvd |
| Diabetes mellitus | CIEL 119481 | E14.9 | diabetes |
| Asthma | CIEL 121375 | J45.9 | crd |
| COPD | CIEL 1295 | J44.9 | crd |
| Chronic lung disease | CIEL 155569 | J98.4 | crd |
| Cancer: female breast / cervix / prostate | CIEL 113753 / 116023 / 134788 | C50.9 / C53.9 / C61 | cancer |
| Cancer: liver | CIEL 135118 | ⚠ C78.7 (secondary), not C22 | cancer |
| Neoplasm/cancer (other sites) † | CIEL 116030 | C80.9 | cancer |
| Traumatic injury † | CIEL 124193 | T14.9 | trauma |
| Unnatural death † | CIEL 166078 | R99 | unnatural |
| Other (opens free text) † | CIEL 5622 | none | other |
| Unknown † | CIEL 1067 | none | unknown |

† The six answers of the upstream question. *Other* saves only the typed text, not the concept.

- To change the list, edit the `Answers` cell in `concepts-cause-of-death-national.csv` and the
  `cause_group` CASE in `sp_mamba_fact_ncd_death.sql` together; `cause-of-death.test.ts` compares
  them. Do not remove an answer that deaths already use from the CASE.
- No emrapi `dispositionConfig` is loaded, because it would not link the two: nothing in emrapi
  3.4.0 runs a disposition's actions when a form is saved, and its *mark patient dead* action always
  records an unknown cause.

⚠ For the clinical team and the terminology owner: a CIEL term for a maternal death; the ICD-10 maps
marked ⚠; whether 28 days or fewer decides *Neonatal death* over the specific cause; the cause for
a malaria, HIV or TB death in pregnancy; and which other cancer sites are needed.

---

## 6. Orders

- Laboratory Investigations: Tests ordered during the OPD consultation (linked to `content-liberia-lab`).
- Pharmacy / Prescriptions: Medications prescribed (linked to `content-liberia-pharmacy`).

---

## 7. Reports and indicators

⚠ Pending DAK reporting requirements for general OPD (e.g., total outpatient visits, top 10 diagnoses, malaria cases).

---

## 8. Integration mappings

| Target | Status |
| --- | --- |
| FHIR | Encounters will map to FHIR Encounter resources. |
| DHIS2 | ⚠ Blocked on MOH mappings (e.g., HMIS 105 or similar OPD summary). |

