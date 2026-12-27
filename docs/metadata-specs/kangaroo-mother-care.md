# Metadata specification: Kangaroo mother care

Kangaroo mother care for small or early babies (LE-649), an addition to DAK process EMR.E: three
forms on the **baby's own chart** and a programme. Implemented in
`content-packages/content-liberia-mch/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: the addition to EMR.E, which asks for enrolment, daily weight, feeding, hours of
skin-to-skin contact, temperature, infection signs and discharge criteria. It gives no data element
ids, answer lists or criteria. Traced in [`../dak/traceability-kmc.csv`](../dak/traceability-kmc.csv).

## 1. Forms

Variables are under `concept.kmc.*` unless written as CIEL or `mch.*`. All three forms save on one
encounter type, *Kangaroo Mother Care*, as Newborn PNC and Mother PNC share *Postnatal Visit*.

**Kangaroo Mother Care Enrolment**

| Question | Saved as | Required |
| --- | --- | --- |
| Date of this record | encounter date | Yes |
| Reason: birth weight below 2500 g, born early (one or both) | `enrolment-reason`; CIEL 116222, 113841 | Yes |
| Birth weight (kg) | CIEL 5916, as in Newborn PNC | No |
| Gestational age at birth (completed weeks) | `gestational-age-at-birth` | No |
| Date kangaroo mother care started | `start-date` | Yes |

**Kangaroo Mother Care Daily Record**

| Question | Saved as | Required |
| --- | --- | --- |
| Date of this record | encounter date | Yes |
| Weight (kg) | CIEL 5089, as in Newborn PNC | No |
| Temperature (°C) | CIEL 5088, as in Newborn PNC | No |
| Hours of skin-to-skin contact in the last 24 hours | `skin-to-skin-hours` | Yes, 0 if none |
| Infant feeding: exclusive, partial, not breastfed | `mch.infant-feeding`, as in Newborn PNC | No |
| How the feeds are given: at the breast, cup or spoon, feeding tube, other | `feeding-method`; CIEL 5622 | No |
| Danger signs, including signs of infection and poor feeding | `mch.newborn-pnc-complications`, as in Newborn PNC | Yes, None if none |
| Other signs: details | `mch.other-newborn-complication-details` | No |
| Note | `note` | No |

**Kangaroo Mother Care End of Care**

| Question | Saved as | Required |
| --- | --- | --- |
| Date of this record | encounter date | Yes |
| How it ended: discharged, transferred or referred, stopped by the family, died | `end-outcome`; *Died* is CIEL 159 | Yes |
| Date kangaroo mother care ended | `end-date` | Yes |
| Reason, in your own words | `end-reason` | No |

- **Three forms, not two.** The daily record is filled in every day and the end of care once. With
  both on one form, the staff would pass the end questions every day, and one wrong click could
  record a discharge. The cost is one more line in the menu.
- **One history.** Weight, temperature, birth weight, infant feeding and danger signs use the
  Newborn PNC concepts, so both forms feed the same history and the weight chart.
- **Poor feeding is a danger sign**, *Not able to feed at all or not feeding well*. It is not asked a
  second time, so two answers cannot disagree.
- **No clinical rules.** Nothing is calculated, and there are no discharge criteria, weight-gain
  targets, minimum hours or alerts. "2500 g" is only the wording of a reason. The birth weight entered
  does not have to agree with it.
- A figure that was not measured is left blank. Making weight or temperature mandatory could lead to
  invented figures.
- The third stage form saves the birth weight on the **mother's** chart. It is not copied here.
- Two daily records on the same day are both kept. A report must not add up their hours, because the
  two 24-hour periods overlap.

### Entry limits

| Question | Limit | From |
| --- | --- | --- |
| Birth weight, weight | More than 0, up to 10 kg, in steps of 1 g | Third Stage birth weight |
| Temperature | 25 to 43 °C | Newborn PNC |
| Gestational age at birth | 0 to 45 completed weeks | ANC Initial Visit |
| Skin-to-skin contact | 0 to 24 hours, part hours allowed | The question itself |

A 900 g baby is entered as 0.9 kg. Entering 900 is refused with a message that says so. These limits
catch typing errors. They are not clinical ranges.

### One danger sign is left out

⚠ Newborn PNC has 17 answers; this form offers 16. The one left out is CIEL 137998. Section 1 of
[mch.md](mch.md) lists it as *Hypothermia of newborn* (low temperature), but `concepts-mch.csv` loads
it as *Bleeding from stump*. Until that is settled, an answer saved on it can be read either way. The
temperature is entered as a figure, and *Bleeding from stump or cut* is a separate answer.

### Died

*Died* records how kangaroo mother care ended. It does **not** mark the baby as deceased, and the form
says so. Use *Mark patient deceased* in the patient Actions menu as well; that is where the date and
cause of death are kept.

## 2. Programme

*Kangaroo Mother Care* has one workflow, *Kangaroo mother care status*.

| State | Concept | Initial | Terminal |
| --- | --- | --- | --- |
| In care | local | yes | no |
| Discharged | `discharged` | no | yes |
| Transferred or referred | `transferred-or-referred` | no | yes |
| Stopped by the family | `stopped-by-family` | no | yes |
| Died | CIEL 159 *Deceased* | no | yes |

- The exits are the four answers of the end-of-care form, on the same concepts.
- Enrolling and closing are done on the Programs page. The forms do **not** depend on it: they are
  always offered, and they do not read or change the programme.
- So the outcome can be entered in two places. The **end-of-care form is the record**; the programme
  is a list of the babies now in care.

## 3. Concepts

⚠ **Terminology owner.** CIEL 116222 *Low birth weight*, 113841 *Premature birth* and 159 *Deceased*
were read from the DiagnosesStarterKit export that `content-common` ships. The other CIEL codes were
already in use. The concepts in `concepts-kmc-mch.csv` are local and unmapped, because those exports
have no fitting term. Please check in particular:

- Gestational age at birth. CIEL 1438, used in ANC, is *Weeks of current gestation* of a pregnant
  woman, so it is not used on the baby's chart.
- Hours of skin-to-skin contact, and the feeding method with its answers.
- Whether 116222 and 113841 are right as reasons. CIEL holds both as diagnoses. Choosing one here does
  not record a diagnosis.

## 4. Access

⚠ The approved module matrix has no row for kangaroo mother care. The forms and their encounter type
belong to **PNC**, which owns Newborn PNC. The roles that write PNC can use them: Nurse, Midwife,
Facility in-charge and Systems Administrator. No role or privilege changed. Of these, Nurse and Midwife
can also enrol a baby in the programme.

## 5. ⚠ Open items

For the clinical team:

1. What are the discharge criteria? The DAK asks for them but does not give them. Today the provider
   decides.
2. Are the feeding methods the right list?
3. Must weight and temperature be mandatory every day?
4. Should the daily record show the temperature warnings of Newborn PNC (DT.PNC.2 and 3)? It shows
   none today.
5. Is the Newborn PNC danger sign list right for signs of infection in a small baby?
6. Is one daily record enough, or are temperature and feeds recorded several times a day?
7. Must a reason be given when care is stopped or the baby is transferred? It is optional.
8. Should *transferred* and *referred* be separate answers?
9. Is follow-up after discharge part of kangaroo mother care, on the same form?

For the MOH and facilities:

10. Who may use these forms? The matrix has no row for them.
11. Which facilities offer kangaroo mother care, and on which ward?

For the terminology owner:

12. What is CIEL 137998? See *One danger sign is left out*.

## 6. Not covered

Discharge criteria, weight-gain targets, minimum hours, alerts, DT.PNC.5, follow-up bookings and
indicators. Newborn PNC keeps its own question, *Received Kangaroo care*, unchanged.
