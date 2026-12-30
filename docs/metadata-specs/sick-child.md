# Metadata specification: sick child assessment (IMCI)

First part of DAK process EMR.CH (LE-656): one form, *Sick Child Assessment* v1.0, for children aged
2 months up to 5 years. Implemented in `content-packages/content-liberia-opd-ipd/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: the data elements of EMR.CH, traced in
[`../dak/traceability-sick-child.csv`](../dak/traceability-sick-child.csv). The classification names are
those of the [WHO IMCI chart booklet](https://apo.who.int/publications/i/item/9789241506823) (2014). The
DAK names the Liberian adaptation of it, which was not available.

**Why this package.** Sick children are seen in OPD, and the form reuses OPD and emergency concepts.
Those are declared in `content-liberia-opd-ipd`. `content-liberia-national` loads earlier, so it cannot
refer to them.

## 1. Form

The form has its own encounter type, *Sick Child Assessment*. **Only the visit date is required.**
Variables are under `concept.sick-child.*` unless written as CIEL or *reused*.

| Section | Questions | Saved as |
| --- | --- | --- |
| General danger signs | Not able to drink or breastfeed, vomits everything, convulsions, lethargic or unconscious, none | `danger-signs`; convulsions CIEL 113054, as at Triage |
| Cough or difficult breathing | Cough; difficult breathing | reused `ros-cough`, `ros-dyspnoea` |
| | Days; chest indrawing; stridor when calm | `cough-days`, `chest-indrawing`, `stridor` |
| | Respiratory rate | CIEL 5242, as at Triage |
| Diarrhoea and dehydration | Diarrhoea | reused `ros-diarrhoea` |
| | Days; blood in the stool | `diarrhoea-days`, `blood-in-stool` |
| | Restless or irritable, sunken eyes, drinks eagerly, none | `dehydration-signs` |
| | Skin pinch: normally, slowly, very slowly | `skin-pinch`; CIEL 1115 |
| Fever | Fever; days | reused `ros-fever`; `fever-days` |
| | Malaria rapid test | CIEL 1643, as at Triage and OPD |
| Ear problem | Pain, discharge, none; days | `ear-signs`; CIEL 141584, 873; `ear-days` |
| Nutrition, growth and anaemia | Swelling of both feet; appetite test | reused `nutrition.oedema-grade`, `nutrition.appetite-test` |
| | MUAC | CIEL 1343, as at Triage |
| | Head circumference, up to 24 months | `head-circumference` |
| Other findings | Text | CIEL 1119, as in OPD |
| Treatment given | ORS, zinc, antibiotic, antimalarial, paracetamol, other; details | `treatment-given`, `treatment-details` |
| | Deworming medicine and date | `deworming-medicine`; CIEL 70439, 79413, 5622; `deworming-date` |
| Advice, follow-up and referral | Advice | reused `advice-non-pharmacological` |
| | Follow-up date | CIEL 5096, as in OPD |
| | Refer to another facility: yes, no | `referral-needed` |

- **Nothing is calculated.** The respiratory rate has entry limits only (0 to 99, the range the server
  accepts for a child). The form does not say whether it is fast. The 80 limit at Triage is too low for
  some sick children, so it is not copied. ⚠ The server still compares each rate with the national age
  ranges, and other screens can mark it as high or low.
- **An unfilled answer never hides a question.** Details are hidden only when the answer is *No* or
  *None*. Treatment, advice, follow-up and referral are always shown.
- Fever answered *No* hides only the number of days. The child can still have a high temperature, so the
  malaria test and the classification stay.
- A blank danger sign question shows a reminder. It does not stop the save.
- If a danger sign is chosen, the form says that it needs emergency care and referral. That is rule
  DT.CH.1. The other rules (DT.CH.2 to 6) would suggest a classification. They are only *Proposed* and
  are not built.
- Weight, height and temperature are not asked. MUAC and the malaria test are to be left blank if
  Triage or OPD already has them.

### Classification

The provider chooses. The form never suggests one, and it does not check the choice against the signs.
There is one question for each problem, so a child can have several.

| Problem | Choices |
| --- | --- |
| Danger signs | Very severe disease |
| Cough or difficult breathing | Severe pneumonia or very severe disease; Pneumonia; Cough or cold |
| Dehydration | Severe dehydration; Some dehydration; No dehydration |
| Persistent diarrhoea and dysentery (several allowed) | Severe persistent diarrhoea; Persistent diarrhoea; Dysentery |
| Fever | Very severe febrile disease; Malaria; Fever: no malaria |
| Measles | Severe complicated measles; Measles with eye or mouth complications; Measles |
| Ear problem | Mastoiditis; Acute ear infection; Chronic ear infection; No ear infection |
| Nutrition | Complicated severe acute malnutrition; Uncomplicated severe acute malnutrition; Moderate acute malnutrition; No acute malnutrition |
| Anaemia | Severe anaemia; Anaemia; No anaemia |

**A classification is not a diagnosis.** Reports read the diagnosis on the OPD Consultation Form or the
Visit Note. The form says so.

### Other ages

The age is worked out from the date of birth and the visit date.

| Age at the visit | What the form does |
| --- | --- |
| Under 2 months | Says that it does not cover the young infant assessment. Offers no classification |
| 2 months up to the day before the fifth birthday | Everything |
| 5 years or older | Says to use the OPD Consultation Form. Offers no classification |

The form always opens and saves. All other questions stay, so a finding, treatment or referral can be
recorded at any age. A classification already saved stays visible if the date of birth is corrected.

⚠ **Gap: young infants.** WHO has a separate assessment for infants under 2 months, with other signs and
classifications. The DAK data elements do not cover it and it is **not built**. Newborn PNC records
newborn danger signs up to 42 days, but only for the roles that write PNC. A sick infant is recorded on
the OPD Consultation Form.

### Treatment, follow-up and referral

- *Treatment given* is a record without doses. It does not order, dispense or charge. **Reports count
  drug orders**, for example RMNCAH-018 for oral rehydration, so medicines must still be ordered.
- The follow-up date **books an appointment** with the Outpatient Department, as in OPD
  ([appointments.md](appointments.md)). Enter it on one of the two forms only.
- *Refer to another facility* records the decision. The [Referral](referral.md) form holds the facility,
  urgency, reason and feedback, and none of that is asked here. The two are not linked. Count referrals
  by the *Referral* encounter type.
- Deworming asks for the date as well, because the medicine can have been given earlier.

### Effect on reports

- MAL-004 counts a malaria test entered here, as it does for Triage and OPD.
- The nutrition fact does not read this encounter type. A MUAC entered only here does not reach NUT-008
  or NUT-009.
- No indicator reads the classifications.

## 2. Concepts

⚠ **Terminology owner.** The new CIEL codes (152, 873, 79413, 134561, 141584, 162044, 162330, 162331,
163303) were read from the OCL exports that `content-common` ships. The others are already used in this
repository. 5242, 1343 and 1119 are not in those exports, so they were taken as they are. The full CIEL
was not searched.

- Those exports have no fitting term for the concepts in `sick_child-opd-ipd.csv`, so they are local and
  unmapped. Please look for IMCI terms in the full CIEL, and for head circumference.
- CIEL 162330 and 162331 are *Severe complicated malnutrition* and *Severe uncomplicated malnutrition*.
  The form shows the WHO names. Confirm that they mean the same.
- *Severe dehydration* is the local concept of the emergency form.
- *Zinc* is local. CIEL 86688 is in none of the exports checked.
- **The newborn danger signs are not reused.** Their names and descriptions are for newborns, some
  hold a newborn threshold, and *Not able to feed* and *Noisy breathing* cover more than the sign asked
  here. They are also in `content-liberia-mch`, which this package does not depend on.

Keep the file name after `concepts.csv` and `emergency-opd-ipd.csv` in the alphabet. Concept files load in
that order, and this file reuses *Severe dehydration*.

## 3. Access

⚠ The approved module matrix has no child health row. The form and its encounter type belong to **General
Consultation**, as the OPD Consultation and Nutrition forms do. Nurse, Physician Assistant, Facility
in-charge and Systems Administrator can use it. **Midwives cannot.** No role or privilege changed.

## 4. ⚠ Open items

For the MOH:

1. **Who may use this form?** May midwives, who can record Newborn PNC but not this form? Should child
   health have its own row in the matrix?
2. Please share the Liberian IMCI chart booklet. Do its classification names differ from WHO's?
3. Should the young infant assessment (under 2 months) be built, and who records it?

For the clinical team:

4. Should the form suggest a classification, as DT.CH.2 to 6 propose? With which thresholds?
5. Must the danger signs, or any classification, be required?
6. Which other signs are needed? WHO also lists wheeze, stiff neck, measles signs, pus from the ear,
   swelling behind the ear, and palmar pallor. The DAK does not. They go in *Other findings* today,
   although measles and anaemia can be classified.
7. Is the treatment list right? Is *days of discharge* right when the child has both ear pain and
   discharge?
8. Which deworming medicines are used? The DAK gives no list.
9. Must staff fill in both this form and the OPD Consultation Form? The diagnosis is only on that one.
10. Is head circumference wanted at a sick child visit, or only at growth monitoring? Which limits?

## 5. Not covered

Growth curves and faltering (DT.CH.7), feeding assessment, HIV status, vaccines and vitamin A due (see the
Immunization form), and follow-up visits for each classification.
