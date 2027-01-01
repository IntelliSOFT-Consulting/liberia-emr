# Metadata specification — cervical and breast cancer screening

One national form, *Cervical and Breast Cancer Screening* v1.0 (LE-352), in
`content-packages/content-liberia-national/`. It gives NCD-006 something to count. Sources: the national requirements list
"HPV Screening and Cancer Management", and indicator NCD-006.

> Status: **first cut.** Items marked ⚠ need the clinical team or the terminology owner.

## 1. Form

Encounter type *Cervical and Breast Cancer Screening* (`encountertype.cancer-screening`). Variables
below are under `concept.national.cancer-screening-*` unless written as `ciel.*`.

| Question | Concept | Answers | Required |
| --- | --- | --- | --- |
| Screening date | encounter date | Not in the future | Yes |
| Reason for screening | `reason` | First, routine repeat, follow-up after abnormal result or treatment, symptoms | Yes |
| HIV status, if already known | `ciel.hiv-status` (159576) | Positive, Negative, Unknown | No |
| Pregnant now? | `pregnant` | Yes, No, Unknown | Yes |
| Cervical screening done today | `cervical-method`, multi-select | VIA, Pap smear, HPV test, Not done | Yes |
| VIA result | `via` | Negative, Positive, Suspicious for cancer (159008), Indeterminate | If VIA |
| Pap smear result | `pap-smear` | Negative, LSIL (145808), HSIL (145805), Other abnormality, Suspicious for cancer, Indeterminate | No |
| HPV test result | `hpv-test` | Negative, Positive, Indeterminate | No |
| Clinical breast examination result | `clinical-breast-exam` | Normal, Abnormal, Suspicious for cancer, Not done | Yes |
| Follow-up action | `follow-up-action`, multi-select | Same-day treatment, Referral, Repeat, None | Yes |
| Next screening date | `ciel.return-visit-date` (5096) | Not before the screening date | No |

- **No age rule.** The national requirements list says 25–49, NCD-006 says 30–49, and WHO starts at 30 for women without
  HIV. The form neither blocks nor warns by age, and suggests no treatment or interval.
- Pap smear and HPV results may arrive later. The user edits the form then, or leaves the result
  blank if the test was ordered from the laboratory.
- Saving a next screening date books an appointment (CIEL 5096), for the Outpatient Department and
  not a named service, because the service is shown on lists ([appointments.md](appointments.md), section 4.1).
- Pregnancy is not CIEL 5272 *Pregnancy status*. Its national answers are trimesters, and the Td
  vaccination rule reads any other value as "no confirmed pregnancy", so a Yes or No here could
  block a Td dose.
- The breast result is not the antenatal *Breasts* question, so an ANC examination is not counted
  as cancer screening.

## 2. Concepts

⚠ **Terminology owner.** No VIA, Pap smear, HPV test or clinical breast examination concept is in
the common OCL exports or our CSVs. The concepts in `concepts/cancer_screening-national.csv` are
therefore local and unmapped. Confirm the CIEL codes, then add them as `Same as mappings` on these
rows. That keeps the UUIDs and any recorded data. Do not also add the CIEL concepts to `LIB/mch`:
each test would be orderable twice.

## 3. Orders

Pap smear and HPV test are in the laboratory catalogue ([lab.md](lab.md)), with the concepts of this
form. They have class *Test* and coded answers, so the laboratory app records the result. They have
their own group, *Cervical screening results*, in the results viewer. VIA and the breast examination
have class *Procedure*, because they are done at the bedside, and are not orderable.

**An ordered result and this form are not linked.** Both save the same concept, in different records:

| | Ordered from the laboratory | Typed on this form |
| --- | --- | --- |
| Saved with | the order, and dated by it, not by when the result came | the screening visit |
| Seen in | the results viewer | the form, and the results viewer |
| Read by the other | No. The form stays blank | No. The order stays open |

- **Record a result once.** If the test was ordered, select the method here and leave the result blank, as
  the form's help text says. Type a result here only if no order was made, for example when it arrives on
  paper.
- Nothing prevents both. The results viewer then shows two results for one test, and they could differ.
- The laboratory list shows the answers' full dictionary names, not this form's short labels: for
  example *Abnormal Pap Smear, Low Grade Squamous Intraepithelial Lesion (LGSIL)* for *Low-grade lesion
  (LSIL)*. The saved answer is the same.

## 4. Access

The approved role matrix has no cancer screening row. The form and its encounter type belong to
the **Family Planning** module (`Manage Family Planning`): Nurse, Midwife, Facility in-charge and
Systems Administrator can open it. Physician Assistant, Lab Technician, Pharmacist, Finance and
Registrar cannot. Clinician is outside the matrix and keeps ordinary OpenMRS checks.

⚠ MOH to confirm, or to approve a row of its own.

The form must also be listed in `liberiaemr.forms.femaleOnlyUuids` (`gp-forms.xml`, MCH package),
or it is offered for male patients.

## 5. What NCD-006 will need

Not built: no report reads the form or a laboratory result, so an ordered test changes no figure today.
The ETL needs, per woman:

- cervical screening: a `cervical-method` answer other than *Not done* (CIEL 1118) on this form, or a Pap
  smear or HPV result recorded on a laboratory order. **Count women, not results**: one test can leave a
  method here and a result on the order;
- breast screening: a `clinical-breast-exam` answer other than *Not done* on this form. A laboratory order
  alone never shows it;
- age at the screening date, sex, and facility.

⚠ MOH to define: whether a woman must have both screenings or either; whether age is taken at
screening or at the end of the period; whether a sample with no result yet counts; and the
denominator (women aged 30–49 is a population figure from outside the EMR).

## 6. Open questions for the clinical team

1. The screening age, and whether it differs for women living with HIV.
2. Is VILI used? The national requirements include it; the form does not.
3. Are the Pap smear and HPV answers right (for example ASC-US, or HPV 16/18 separately)?
4. Is transformation-zone visibility needed? No verified concept is loaded, so it is not asked.
5. Must treatment type (cryotherapy, thermal ablation, LEEP), lesion size and position,
   complications and biopsy result be recorded? The national requirements include them; the form records only
   *Same-day treatment*.
6. Should *Suspicious for cancer* require a referral and rule out same-day treatment? Not enforced.
7. Should a next screening date be suggested, and at what interval?
8. Should the result be entered only by the laboratory, so that the form asks for the method and not for a
   Pap smear or HPV result? That would end double recording, but not suit a site without a laboratory.
