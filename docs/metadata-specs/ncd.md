# Metadata specification: NCD visits (hypertension and diabetes)

First part of DAK process EMR.NCD (LE-646): one form, *NCD Visit* v1.0, and a programme.
Implemented in `content-packages/content-liberia-opd-ipd/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: data elements EMR.NCD.NDE1 to NDE6 and NDE10, traced in
[`../dak/traceability-ncd.csv`](../dak/traceability-ncd.csv).

## 1. Form

One form serves the first assessment and every follow-up, for hypertension, diabetes or both. It has
its own encounter type, *NCD Visit*. Variables are under `concept.ncd.*` unless written as CIEL.

| Question | Saved as | Shown | Required |
| --- | --- | --- | --- |
| Visit date | encounter date | Always | Yes |
| Type of visit: first assessment, follow-up | `visit-kind`; CIEL 164180, 160523 | Always | Yes |
| Conditions managed: hypertension, diabetes | `conditions`; CIEL 117399, 119481 | Always | Yes |
| Tobacco use: never, currently, in the past | `tobacco-use`; CIEL 1090, 159450, 159452 | Always | First assessment |
| Alcohol use, same answers | CIEL 159449 | Always | First assessment |
| Diet; physical activity: satisfactory, needs improvement | `diet`, `physical-activity` | Always | First assessment |
| Repeat blood pressure | CIEL 5085, 5086, as at Triage | Hypertension | No, but both or neither |
| Hypertension stage: 1, 2, 3 | `hypertension-stage` | Hypertension | No |
| Hypertension control | `hypertension-control` | Hypertension | Follow-up |
| Type of diabetes: 1, 2, gestational, other | `diabetes-type`; CIEL 142474, 142473, 1449, 5622 | Diabetes | First assessment |
| HbA1c (%) | CIEL 159644 | Diabetes | No |
| Foot examination: date, finding, details | `foot-exam-*` | Diabetes | Finding, if there is a date |
| Diabetes control | `diabetes-control` | Diabetes | Follow-up |
| Eye examination: date, finding, details | `eye-exam-*` | Either condition | Finding, if there is a date |
| Plan and advice | `treatment-plan`, as in OPD | Always | No |
| Next visit date | `next-visit-date` | Always | No |

- **No thresholds, targets, doses or intervals.** Rules DT.NCD.1 to 5 are only *Proposed* and are not
  built. The clinician sets the stage and judges control. Nothing is calculated.
- Weight, height and blood sugar are not asked; Triage and Vitals hold them. The repeat blood pressure
  has the same entry limits as Triage. NCD-007 counts it, because its fact reads CIEL 5085 and 5086 on
  every encounter type.
- Control is asked for each condition, because one can be controlled and the other not. *Not assessed
  today* (CIEL 1118) is added to the DAK's two answers, so that no one has to guess.
- *Gestational* is not offered for a man. The eye examination is asked for both conditions, because
  the DAK's hypertension scenario includes an eye check.
- Choosing a condition does not record a diagnosis. The diagnosis is made in the OPD Consultation Form
  or the Visit Note, which is what reports read.

### HbA1c

HbA1c is **not** in the laboratory catalogue ([lab.md](lab.md)), so a result cannot be entered there
today and the form asks for it. It uses the CIEL test concept, so results stay in one history if the
test is added later. When it is added, take the question off in a new form version. The concept is not
in a results viewer group yet either.

### Next visit

Saving CIEL 5096 on any form books an appointment, with the Outpatient Department unless the form has its
own service ([appointments.md](appointments.md), section 4.1). There is no NCD appointment service, so this form saves a
local date concept and **books nothing**. The form says so. If the MOH adds an NCD clinic service and
bookings can go to it, use CIEL 5096 in a new form version. See also Q89.

## 2. Programme

*Non-communicable Diseases* has one workflow, *NCD care status*.

| State | Concept | Initial | Terminal |
| --- | --- | --- | --- |
| In care | local | yes | no |
| Lost to follow-up | `national.lost-to-follow-up` | no | yes |
| Transferred out | local, as each other programme has its own | no | yes |
| Died | CIEL 159 *Deceased* | no | yes |

- One programme covers both conditions, as the DAK asks for one combined plan. The conditions are on
  the form, not in the programme.
- These exits already exist in other programmes. No NCD-specific exit is added.
- Enrolment is done on the Programs page. The form does **not** depend on it: Physician Assistants, who
  run these visits, can see programmes but not enrol.
- *Died* does not mark the patient as deceased. Use *Mark patient deceased* as well.

## 3. Concepts

⚠ **Terminology owner.** Every CIEL code above was read from an OCL export that `content-common`
ships, except 5085 and 5086, which Triage already uses. Those exports have no fitting term for the concepts in `concepts-ncd-opd-ipd.csv`, so they are local and
unmapped. In particular:

- Tobacco use: CIEL 163201 *Smoking status* leaves out smokeless tobacco. CIEL 163731 is declared in
  `variables.properties` but is in none of the exports checked. Confirm whether it fits.
- Hypertension stage, diabetes type, control, foot and eye findings, diet, and physical activity.

## 4. Access

⚠ The approved module matrix has no NCD row. The form and its encounter type belong to **General
Consultation**, so the roles that write General Consultation can use it. No role or privilege changed.

## 5. ⚠ Open items

For the clinical team:

1. Which staging system applies, and is stage 1, 2 and 3 the right list?
2. Are *satisfactory* and *needs improvement* enough for diet and physical activity? What do they mean?
3. Must adherence and side effects be separate questions? Process step 4 names them, the data elements
   do not. They go in *Plan and advice* today.
4. Is a stage or a next visit date mandatory? Both are optional.
5. When is a client lost to follow-up, and does an NCD programme need any other exit, such as
   remission or gestational diabetes resolved after birth?
6. Who enrols the client, if Physician Assistants cannot?
7. The highest blood pressure that can be entered is 250/150, here and at Triage. Is that enough for a
   hypertensive crisis? A change must be made in both places.

For the MOH and facilities:

8. Who may use this form? The matrix has no row for it.
9. Is there an NCD clinic that should have its own appointment service?
10. Is HbA1c tested at the facilities? If so, add it to the laboratory catalogue. If results come from
   outside, are they always in %, and is the test date needed?

DT.NCD.1 to 5 wait for Q1.

## 6. Not covered

Risk score (FXNREQ.N1), trend chart against a target (FXNREQ.N3), asthma and COPD (NDE7), heart
failure (NDE8), kidney disease (NDE9), due dates for kidney and eye checks, and the hypertension
control indicator.
