# Metadata specification: Nutrition treatment (CMAM), supplements and infant feeding

Treatment of acute malnutrition: a programme, an admission form and a follow-up/discharge form
(LE-350, first part). Implemented in `content-packages/content-liberia-national/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the MOH nutrition unit or the
> terminology owner. Sections 6 and 7 cover supplements and infant feeding on the Immunization form.

DAK source: the *Nutrition* tab of the Liberia EMR data dictionary (an OTP chart), traced in
[`../dak/traceability-nutrition.csv`](../dak/traceability-nutrition.csv). The tab gives no data
element ids.

## 1. Programme and workflow

*Nutrition Treatment* has one workflow, *Nutrition treatment status*.

| State | Concept | Initial | Terminal |
| --- | --- | --- | --- |
| Outpatient therapeutic (OTP) | local | yes | no |
| Supplementary feeding (SFP) | local | yes | no |
| Inpatient stabilisation | local | yes | no |
| Cured | CIEL 159791 *Cure, outcome* | no | yes |
| Defaulted | local | no | yes |
| Died | CIEL 159 *Deceased* | no | yes |
| Non-response | local | no | yes |
| Transferred | local | no | yes |

- The DAK chart moves children between the inpatient facility, OTP and supplementary feeding, so all
  three are arms. A move between arms is a change of state in the same enrolment. Leaving is a
  terminal state, which also completes the enrolment.
- One workflow, not two: a child is either in one arm or out with one outcome, never both.
- States are loaded from `programworkflowstates/`. Initializer 2.12.0 has no `States` column in
  `programworkflows/`.

## 2. The outcome is kept in one place

The arm and the outcome are stored **only as the programme state**. The forms ask the question and
write the answer to the programme. Neither form saves it as an observation, so there is no second
copy to disagree with it.

- The follow-up form opens on the child's current arm. Leaving it unchanged writes nothing.
- The question is hidden when a saved visit is viewed or edited, because it would show today's state
  and not the state at that visit. A note points to the Programs page instead.
- The state starts when the form is saved, not on a back-dated visit date.
- Choosing *Exit: died* does not mark the patient as deceased. The form reminds the user to do so.
- The Programs page can still complete an enrolment with no outcome. Reports must count those as
  *outcome missing*.
- The programme is saved before the visit. If the visit then fails to save, the state has already
  changed. Check the Programs page before saving again.
- To correct a wrong outcome, an administrator deletes the enrolment and the child is enrolled again.

## 3. Forms

| Form | Version | Encounter type | Offered |
| --- | --- | --- | --- |
| Nutrition Admission | 1.0 | Nutrition Admission | after enrolment, until recorded |
| Nutrition Follow-up and Discharge | 1.0 | Nutrition Follow-up | after admission, until exit |

`liberiaemr.forms.programEpisodeRules` controls this, as for ANC. **Enrol the child from the
Programs page first.** The form engine cannot create a patient's first enrolment from a state
question. A child who returns after an exit is enrolled again and gets a new admission form.

| Question | Form | Saved as |
| --- | --- | --- |
| Weight (kg) | both | CIEL 5089 |
| Height/Length (cm), optional | Admission | CIEL 5090 |
| Weight-for-height z-score | Admission | not saved |
| MUAC (cm), required at 6 to 59 months | both | CIEL 1343 |
| Bilateral pitting oedema: none, +, ++, +++ | both | local; answers CIEL 1107, 1498, 1499, 1500 |
| Admission criterion, several allowed | Admission | local; MUAC, weight-for-height, oedema, CIEL 5622 *Other* |
| Appetite test: good, moderate, poor, not done | Admission | local; CIEL 1118 *Not done* |
| Medical complications: yes, no, and which | Admission | local |
| Treatment arm, or outcome | both | programme state |
| RUTF sachets given (0 if none) | both | local, numeric |
| Next visit, optional | Admission | CIEL 5096 |

- The z-score uses the same WHO 2006 calculation as Triage. It can be derived again from the saved
  weight and length. The existing *W/Z score* concept is weight-for-**age** and is not used.
- **No thresholds and no doses.** The forms do not decide admission, discharge or RUTF quantity, and
  do not check that the measurements match the criterion chosen.
- A child who defaulted or died was not measured at that visit, so nothing is required then.

## 4. Access

⚠ The approved module matrix has no nutrition row. Both forms belong to **General Consultation**,
where malnourished children are assessed today. The forms are not on the female-only list.

The forms also need *Get*, *Add* and *Edit Patient Programs*. Saving one changes the enrolment, so the
form list offers them only to a user who holds *Edit Patient Programs*. In practice:

| Role | Can use the forms |
| --- | --- |
| Nurse | Yes |
| Clinician | Yes. The matrix does not apply to this role |
| Physician Assistant, Facility in-charge | No. They write General Consultation and can see programmes, but not change an enrolment |
| Systems Administrator | No. Writes General Consultation but holds no programme privileges |
| Midwife and the other matrix roles | No |

## 5. What the indicators still need

No indicator reads the programme yet. LE-326 built NUT-010 only, from the cause of death.

| Indicator | Needs |
| --- | --- |
| NUT-007 cured | A fact with one row per enrolment: enrolment date, arms, outcome state, exit date, and age at admission. The MOH ruling on the definition (LE-356, decision 2) |
| NUT-010 died | **Built (LE-326)** from *Mark patient deceased* with cause *Severe acute malnutrition*, at 6 to 59 months. The programme outcome *Died* is not read, so a child not also marked deceased is missed. ⚠ Agree whether that outcome should count too |
| NUT-011 defaulted | The same fact, outcome *Defaulted*, and three rulings: the denominator (the workbook says all malnourished children enrolled; the usual rate divides by exits), which enrolments are severe, and whether a child belongs to the period of enrolment or of exit |

Severe cases are the enrolments that were ever in the outpatient or inpatient arm, if the protocol
keeps supplementary feeding for moderate cases. `mamba_fact_nutrition_anthropometry` does not read
these two forms, so their weight and MUAC do not reach NUT-008 or NUT-009.

## 6. Supplements on the Immunization form (v1.16)

| Question | Saved as | For |
| --- | --- | --- |
| Supplementary immunization activities: Vit.-A.Blue or Vit.-A.Red | local; both answers already existed in v1.15 | NUT-005, NUT-006 |
| Micronutrient powder (MNP) given: yes, no | local (`var.concept.national.mnp-given.uuid`) | NUT-004 |
| Long-lasting insecticidal net (LLIN) given: yes, no | the ANC question *LLIN received at ANC* | MAL-011 |
| Number of nets given, whole number, asked and required after *yes* | local, numeric, at least 1 (`var.concept.national.llin-quantity-given.uuid`) | MAL-011 |

- **Vitamin A is unchanged.** Red is offered from 12 to 59 months, with the same 30-day minimum as
  Blue. The rules are in
  [`vitamin-a-supplementation.md`](../architecture/vitamin-a-supplementation.md).
- **MNP is a question of its own**, not another answer beside Vitamin A. That question takes one answer,
  so a child given both could not be recorded, and its Vitamin A checks would reject MNP.
- MNP and nets are optional and have **no age, dose or interval rule**. Like the rest of the page, they
  are hidden above 18 years. Pregnant women are asked about nets on the ANC forms.
- The new questions call no chart extension helper, so they do not depend on its version.
- ⚠ The net question keeps the name *LLIN received at ANC* wherever the concept name is shown. Use the
  form, not the concept, to tell an immunization visit from an ANC visit.
- No report reads the new questions yet, and the Vitamin A fact reads only Blue from the form.

## 7. Infant feeding on the Immunization form (v1.17)

*Infant feeding*: exclusive breastfeeding, partial breastfeeding or not breastfed. For NUT-003, the
percentage of children aged 0 to 5 months who are exclusively breastfed.

- **Same concept and answers as Newborn PNC** (`var.concept.mch.infant-feeding.uuid`). The concepts
  moved from the MCH package to `infant_feeding-national.csv`, because a national form may not use what
  a later layer defines. The variable names and UUIDs are unchanged.
- **Shown while the child is under 6 completed months on the visit date**, the age in NUT-003. The visit
  date is used, not today, so a visit entered late or reopened later still shows the answer. Moving the
  visit date past 6 months removes the answer.
- **Optional**, in its own section, outside the vaccine rows. Vaccine and Vitamin A checks do not read it.
- It uses only what the form engine provides, so any published chart extension version can open it.

**No report reads it yet**, so no figure changes. When NUT-003 is built, the report must allow for this:

- One child can have several answers in a period: Newborn PNC, each kangaroo care day and each vaccine
  visit all save the same concept. **Count children, not answers**, with one answer per child.
- Take the age at the visit. Newborn PNC and the kangaroo care record do not limit it.
- Select by concept, and by form only to choose which contacts count. Do not read the mother's *Exclusive
  Breastfeeding* on the Family Planning form.

## 8. ⚠ Open items

For the MOH nutrition unit:

1. Which national CMAM protocol and version applies? Are the WHO figures the admission criteria:
   MUAC below 115 mm, weight-for-height z-score below -3, or any bilateral oedema?
2. What are the discharge criteria, and after how many days is a child a non-responder?
3. How many missed visits make a defaulter? The DAK separates confirmed and unconfirmed defaulters;
   the programme has one state.
4. Does a child who moves from OTP to supplementary feeding leave OTP as cured? The DAK lists
   *Follow up in SFC* as an exit. Here it is a move between arms.
5. Is supplementary feeding offered in the pilot facilities, and only to moderate cases?
6. Are infants under 6 months and pregnant or breastfeeding women treated in this programme?
7. Should the DAK's *Type of Admission* (new, transfer in, relapse, return after default) be added?
   It decides who counts as a new admission.
8. Must the appetite test and complications be asked again at each follow-up visit, as in the DAK?
9. Which module should own nutrition, and which roles should write it? Should Physician Assistants
   get the programme privileges?
10. Should the form limit micronutrient powder to 6 to 23 months, the age in NUT-004? Today the form
    does not, so the report must.
11. Are nets given at immunization visits to adults who are not seen at ANC? They cannot be recorded
    on the Immunization form today.

12. NUT-003: which answer counts when a child has several in a period, the latest or the first? Does
    "exclusively" mean the day before the visit, as WHO surveys ask, or since birth? The form asks how
    the child is fed at the time of the visit. Is the denominator every child under 6 months who was
    seen, or only those with an answer? Do kangaroo care days in hospital count?

For the terminology owner: should *LLIN received at ANC* get a name that does not mention ANC, now that
the Immunization form uses it? The MNP and net quantity concepts are local: the public CIEL exports the
build loads have no equivalent. The MOH collection was not checked.

For the terminology owner: every `var.concept.nutrition.*` concept is local because no loaded export
has an equivalent. Confirm a CIEL term or keep it. Do not guess a mapping.
