# Metadata specification: HIV testing and HIV care

First part of DAK process EMR.HIV (LE-657): two forms, *HIV Testing* v1.0 and *HIV Care Visit* v1.0.
Implemented in `content-packages/content-liberia-national/`, because outpatient, maternal and TB services
all test and refer for HIV, and the programme packages load after the national one.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: data elements EMR.HIV.NDE1 to NDE9 and the testing elements of the HIV tab, traced in
[`../dak/traceability-hiv.csv`](../dak/traceability-hiv.csv).

## 1. HIV Testing

One form for one test. Encounter type *HIV Testing*. Variables are under `concept.hiv.*` unless
written as CIEL.

| Question | Saved as | Shown | Required |
| --- | --- | --- | --- |
| Date of the test, or of the offer | encounter date | Always | Yes |
| Consent: yes, no | `test-consent`; CIEL 1065, 1066 | Always | Yes |
| Reason: client asked, provider offered, partner or family, possible exposure, repeat test, other | `test-reason`; *Other* is CIEL 5622 | Consent given | Yes |
| Final result: positive, negative, inconclusive | `test-result`; CIEL 703, 664, 1138 | Consent given | No |
| Linkage to care: here, another facility, declined for now, not yet | `linkage` | Result positive | Yes |

- **Declined ends the test part.** Only the date and *No* are saved. If consent is corrected to *No*
  later, the answers saved before are voided.
- **No testing algorithm.** Rule DT.HIV.1 needs the national algorithm (Q8). The provider follows it on
  paper and enters the final result only. The form can be saved without a result and edited later.
- A positive result opens no task and starts no visit form. Staff open *HIV Care Visit* themselves.

## 2. HIV Care Visit

One form for the first visit and every follow-up. Encounter type *HIV Care Visit*.

| Question | Saved as | Required |
| --- | --- | --- |
| Visit date | encounter date | Yes |
| Date enrolled in HIV care | `enrolment-date` | No |
| WHO clinical stage: 1, 2, 3, 4 | `who-stage` | No |
| ART regimen | `art-regimen`, text | No |
| Line: first, second, third | `art-line` | No |
| ART start date | `art-start-date` | No |
| Adherence: good, fair, poor | `adherence` | No |
| Viral load (copies/mL) | CIEL 856 | No |
| Below detection | CIEL 1305, answer 1306 | No |
| Date of the viral load test | `viral-load-date` | With a viral load |
| Preventive therapy: co-trimoxazole, TB preventive treatment, none | `preventive-therapy`; CIEL 105281, local, CIEL 1107 | No |
| Follow-up status: active, transferred out, stopped, lost to follow-up, died | `follow-up-status` | Yes |
| Next visit date | `next-visit-date` | No; not asked after a death |

- **Nothing is suggested, calculated or interpreted.** The regimen is written as the provider prescribed
  it. It is not a drug order; prescribe in the order basket as usual. Rules DT.HIV.2 (viral load) and
  DT.HIV.3 (missed refill) are not built.
- A viral load is a number or *below detection*, not both. There is no upper limit on the number.
- Enrolment date, stage, regimen, line and start date may be left blank when nothing has changed. The
  latest answer stands.
- Enrolment, ART start and viral load dates cannot be after the visit. The next visit cannot be before it.
- *Died* does not mark the patient as deceased. Use *Mark patient deceased* as well.
- The next visit is a local date and **books nothing**. CIEL 5096 would book an Outpatient Department
  appointment, as [ncd.md](ncd.md) explains.

## 3. Programme

**None in this part.** The visit model and the exits are not agreed (Q8). The enrolment date and the
follow-up status are on the form, so a programme can be filled from them later. The HIV programme in
`content-demo` is training content and is not used here.

## 4. Relation to HIV answers on other forms

| Where | What it records | Relation |
| --- | --- | --- |
| Mother PNC | HIV result at the first PNC visit and at the re-test, counselling, HIV as a complication | Unchanged. The questions belong to a PNC contact, so they are not reused. The answers Positive and Negative are |
| Laboratory | HIV rapid test 1 (CIEL 1040) | Unchanged. It is the result of one test, not the final result |
| Cancer screening | HIV status, if already known (CIEL 159576) | Unchanged. It is a copied status, not a test |
| TB Screening | No HIV question | — |

The answers are not copied from one form to another. Someone who tests positive at PNC still needs an
*HIV Care Visit*. The local *HIV inconclusive* of Mother PNC is in the MCH package, which loads later, so
this form uses CIEL 1138 *Indeterminate* with the label *Inconclusive*.

## 5. Concepts

⚠ **Terminology owner.** CIEL 856, 1138, 1305, 1306, 105281, 159, 703, 664, 1065, 1066, 1107 and 5622
were read from the OCL exports that `content-common` ships. *Lost to follow-up* is the existing national
concept. Nothing in `concepts/hiv-national.csv` has a fitting term in those exports, so all of it is local
and unmapped. The full CIEL release was not available to check; it may have terms for the WHO stage,
enrolment date, regimen, ART start date and adherence. Two points to confirm:

- CIEL 1306 is named *Beyond detectable limit*. It is read as *below detection*.
- CIEL 163722 *Rapid test for HIV* has the same three answers as the final result, but it is a laboratory
  test. The final result is kept apart from laboratory results until Q62 is answered.

## 6. Access

⚠ The approved module matrix has no HIV row. Both forms and both encounter types belong to **General
Consultation**, and both encounter types name *Manage General Consultation* as the privilege to view and to
edit. No role or privilege changed.

| Role | HIV forms |
| --- | --- |
| Nurse, Physician Assistant, Facility in-charge, Systems Administrator | Read and write |
| Midwife, Lab Technician, Pharmacist, Registrar, Finance | None |
| Clinician, Records Officer | Outside the matrix. They do not hold the privilege, so saving is refused |

Each role that can use the forms can already read HIV results, on Mother PNC or in the laboratory. No single
row of the matrix holds all the roles that can, so the narrower choice was made. A counsellor needs one of
the roles in the first line.

Merge two records of one client with an account that holds *Manage General Consultation*. With another
account the HIV encounters are not moved.

## 7. ⚠ Open items

For the MOH:

1. Who may read and who may write HIV records? Should HIV have its own row in the matrix, and a counsellor
   role? Midwives, Lab Technicians and Clinicians cannot open these forms today.
2. The national testing algorithm, regimen list, visit model and viral load schedule (Q8). When there is a
   regimen list, the text question becomes a list in a new form version.
3. Is an HIV programme wanted, with which states? Who enrols, and who may see the enrolment?
4. Is there an HIV clinic that should take its own bookings?

For the clinical team:

5. Is the list of reasons right? The DAK dictionary asks for *HTC access type* without giving the answers.
6. Must population type and priority group be recorded? They are very sensitive and are not asked.
7. Are *result given to client*, *repeat test within 3 months*, HIV type and partner status needed?
8. Must a refusal be recorded with a reason?
9. Is *not yet linked* followed up, by whom, and after how long?
10. Which adherence tool applies? Good, fair and poor are the provider's judgement.
11. Is *start date* the first start of ART, as the form says, or the start of the current regimen?
12. Is the viral load date the date of the sample or of the result?
13. Is one line for preventive therapy enough, or are start and end dates needed?
14. Are side effects, TB symptoms, pregnancy intention and refill date separate questions? The process names
    them; the data elements do not.
15. When is a client lost to follow-up? The provider decides.

## 8. Not covered

- **Infant prophylaxis and infant test results** (EMR.HIV.NDE8), with the outcome at 18 months, and rule
  DT.HIV.4. They need the national schedule and a link between the mother's and the infant's record.
- Step-by-step algorithm (FXNREQ.N1), one view of regimen, adherence, viral load and refills (FXNREQ.N2),
  viral load due dates, the missed-visit list, partner and child testing, and the HIV indicators.
