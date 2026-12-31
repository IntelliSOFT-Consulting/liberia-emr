# LE-561: immunization dose sequencing and interval validation

O3 Immunizations (`@openmrs/esm-patient-immunizations-app`, pinned at 12.3.4) remains
the vaccine-entry workflow except where the national Immunization form blocks a save.
Pediatric Pfizer uses that form. Dose sequencing does not replace the routine childhood
schedule and does not add a second eligibility engine. It reuses `evaluateEligibility`
and `addDateOffset` from [LE-560](vaccine-eligibility-le560.md). The schedule dashboard
is the separate [LE-559](routine-childhood-immunization.md) policy.

`evaluateSequence` reads consolidated history and returns that evaluator's status.
`canAdminister` is true only for `DUE` or `OVERDUE`. These rules set
`overdueAfterDays` to null, so an eligible dose stays `DUE`. Pediatric Pfizer
dose 2 and HPV2 are the exceptions: each is `DUE` on its eligible date and
`OVERDUE` on every later day until it is recorded. HPV2 still becomes
`NOT_ELIGIBLE` on the 14th birthday. That mark is not a maximum interval.

| Clinical meaning | Status |
| --- | --- |
| Eligible | `DUE` |
| Already documented | `ADMINISTERED` |
| Predecessor missing | `WAITING_FOR_PREREQUISITE` |
| Minimum interval not reached | `WAITING_FOR_INTERVAL` |
| Before the scheduled age | `NOT_YET_DUE` |
| After an explicit maximum age | `NOT_ELIGIBLE` |
| History cannot be sequenced safely | `UNRESOLVED` |

Where a dose has both a scheduled age and a predecessor interval, `eligibleDate` is
the later of the date of birth plus that age and the predecessor's actual
administration date plus the interval. Months and years use `addDateOffset`
calendar arithmetic. They are not converted to a fixed number of days. A dose with
no stated minimum age uses a zero-day due offset, which means this change does not
add an age gate. It is not a recommendation to give the dose at birth.

## History

Both collections are required. A missing list is `UNRESOLVED` for every dose.
Historical doses from either source count.

- FHIR `Immunization` resources for the patient: `completed` only, and
  `occurrenceDateTime`. Display text is ignored. A coding with no system is the
  OpenMRS concept UUID. A coding with a system is not: it matches only an explicit
  `fhirDoseMappings` entry of `code`, `system`, and `sequenceNumber` to a canonical
  dose ID. `entered-in-error` and `not-done` do not count. Any other status, a missing
  code, a dose-number string, more than one protocol, or a sequence other than
  the clinical sequence or `1` is unresolved. Sequence `1` is accepted on a
  dose-specific concept because that concept is already the dose.
- National Immunization encounters whose form UUID is in runtime
  `routineImmunizations.nationalFormUuids`. National config lists frozen Immunization
  v1.0 through v1.17 and `${var.form.immunization.uuid}`, the current v1.18 form.
  The vaccine-name question is `vaccineQuestionUuid`. The
  form has no administration-date observation, so the encounter datetime is
  the clinical date. Other observations, including the return date, are not
  administrations, so sequencing does not carry the return-date concept UUID.
- ANC encounters whose form UUID is in `ancFormUuids`: the national form in
  `config-national.json`, and in `config-mch.json` also ANC Initial Visit and ANC
  Follow-up Visit, since LE-346. Date of TT1–TT5 concepts
  are `ancTtConceptUuids`, keyed by the canonical TD dose. The observation
  value is the administration date. The encounter datetime is not.

The visit date on the form reaches the save checks as a JavaScript `Date`, not text.
The Td and HPV checks read it with `formDateText` as the day shown in the browser (LE-661).

Timestamps are converted to the `Africa/Monrovia` calendar date. The same
canonical dose on the same date, from both sources or from TT and TD, counts
once. Two dates for one dose are unresolved for that series, and only for it. A missing or invalid
administration date on a record already mapped to a dose blocks only that series.
An unknown code is unresolved for every series, because it might be the predecessor. Concept UUIDs
configured in `vaccineConceptUuids` without a sequence rule, including BCG and MCV, do not block
unrelated series. AEFI vaccine answers are not administration evidence.

`src/immunizations/history.ts` is the shared history module. `consolidateHistory` is the
sequencing reader. `normalizeHistory` and `duplicateRecordIds` are the routine-schedule
reader. Neither pages a live server or writes history. There is one `routine-config.ts`
and one `routineImmunizations` object. The schedule reader uses the form list, vaccine
question, concept map, and `fhirDoseMappings`. Sequencing uses those same fields and
also `ancFormUuids` and `ancTtConceptUuids`. A coding with a system matches only a
verified mapping. A coding with no system matches the concept map, and an empty-system
mapping can match it as well.

## Sequence and intervals

Identity is the canonical dose ID in `src/immunizations/sequence-rules.ts`, plus the clinical
sequence number. The OpenMRS concept UUID for that ID comes from runtime `vaccineConceptUuids`.
National values are `${var.*}` entries in `config-national.json`, not literals in the module.

| Dose | Predecessor | Minimum interval | Age |
| --- | --- | --- | --- |
| OPV1 | None | None | None specified |
| OPV2 | OPV1 | 28 days after actual OPV1 | None specified |
| OPV3 | OPV2 | None | None specified |
| Penta2, Pneumo2, Rota2 | Matching dose 1 | None | None specified |
| Penta3, Pneumo3 | Matching dose 2 | None | None specified |
| Malaria2, Malaria3, Malaria4 | The previous malaria dose | None | None specified |
| HPV1 | None | None | 9th birthday through the day before the 14th birthday |
| HPV2 | HPV1 | 6 calendar months | Same window. Due on the eligible day, overdue after it, until the day before the 14th birthday |
| Pediatric Pfizer 1 | None | None | 5th birthday through the day before the 12th birthday |
| Pediatric Pfizer 2 | Pediatric Pfizer 1 | 28 days after the actual dose 1 date | No separate age window |
| TD2 | TD1-equivalent | 4 weeks | None specified |
| TD3 | TD2-equivalent | 6 calendar months | None specified |
| TD4 | TD3-equivalent | 1 calendar year | None specified |
| TD5 | TD4-equivalent | 1 calendar year | None specified |

OPV2's shipped rule has no minimum age. A test supplies a 100-day scheduled age
only to prove that the later of that date and the 28-day interval is used. That
age is not national policy. There is no OPV2-to-OPV3 interval, no Penta, Pneumo,
Rota, or malaria interval, and no Rota or malaria maximum age.

MCV1 and MCV2 concepts exist. The routine schedule requires MCV1 before MCV2.
This sequencing change does not add a second MCV gate and does not invent an MCV
interval. The LE-560 evaluator can express a prerequisite without an interval if a
later sequencing change configures one.

## TT and TD

ANC TT history and TD immunizations are one tetanus-containing sequence.

| Sequence | ANC TT observation | Canonical TD concept |
| --- | --- | --- |
| TT1 ↔ TD | `var.concept.national.date-of-tt1.uuid` | `var.concept.national.td.uuid` |
| TT2 ↔ TD2 | `var.concept.national.date-of-tt2.uuid` | `var.concept.national.td2.uuid` |
| TT3 ↔ TD3 | `var.concept.national.date-of-tt3.uuid` | `var.concept.national.td3.uuid` |
| TT4 ↔ TD4 | `var.concept.national.date-of-tt4.uuid` | `var.concept.national.td4.uuid` |
| TT5 ↔ TD5 | `var.concept.national.date-of-tt5.uuid` | `var.concept.national.td5.uuid` |

Dose 1 uses the concept named TD. There is no `td1` variable, and none is created.
`vaccineConceptUuids.TD1` is that concept. `ancTtConceptUuids.TD1` is Date of TT1.
The same pairing applies through TD5. A site can point either key at an existing concept.

## Duplicates

A target dose already present in consolidated history is `ADMINISTERED` and
cannot be administered again, including when that record is dated after the
evaluation date. This is the eligibility result only.

The O3 immunization workspace in 12.3.4 can show a duplicate warning and still
save. Its submit path has no eligibility hook. FHIR2 does not enforce one row
per patient, vaccine, and dose. Sequencing itself does not add that
enforcement. Pediatric Pfizer dose 1 and dose 2, and HPV1 and HPV2, are the
exceptions recorded on the national Immunization form, whose validators reject
a second save. See
[Pediatric Pfizer COVID-19 vaccination](pediatric-pfizer-covid-vaccination.md).
O3 remains warning-only for every other vaccine.

### The same dose already saved in two visits (LE-672)

Each of the two visits repeats a dose of the other, so the check used to refuse both, whatever was
corrected. Now, for every vaccine on the Immunization form:

- A row that this visit already holds, with the same vaccine and visit date, gives `saved` in place of a
  duplicate, order, interval or age refusal. The row can stay. Changing its route or return date is
  refused until the wrong record is gone. A new row, another vaccine or another visit date is checked in full.
- `saved` needs a history that was read completely. If it was not, or it holds hidden values, the save
  is refused as before. Pregnancy (Td) and sex (HPV) are still checked on every row.
- *Same dose on another date* on the row names the other dates and says how to remove a record. It is
  filled in when the visit is opened.
- A stored return date that has passed is accepted while it, the vaccine and the visit date are unchanged.

To remove a record, open its visit. **Remove** voids a second or later row. The first row has no Remove
button: set its Vaccine Name to "Choose an option", and the form empties the route and return date too.
The save voids the three answers. The empty group stays on the visit; no reader counts it, and the row
can be used again. The ANC TT dates follow the same rule (`decideTtGate`). Vitamin A has its own check, with
the same rule since LE-682: [vitamin-a-supplementation.md](vitamin-a-supplementation.md#the-same-dose-already-saved-in-two-visits-le-682).

The form needs the chart extension of the same release.

### A route or return date entered while the vaccine is refused (LE-675)

The checks of a vaccine show on its route, and they change when the vaccine changes or the history has
loaded. The pinned form engine did not send a route that was refused when it was chosen, or a route and
return date entered while the history was loading. It also sent a new row that was removed. The
frontend image corrects the engine with `distribution/frontend/patch-form-engine-refused-values.cjs`
([sidecar](../../packages/modify-pr/.patches/0016-esm-form-engine-app-refused-values.md)): the save sends
what the form shows, or is refused. The form and its rules are unchanged. `refused-values.test.ts` runs
the form with the corrected engine.

## HPV on the national form

Immunization v1.12 already lists HPV1 and HPV2 on Vaccine Name. Immunization v1.13
adds the eligibility gate. The answers are also
answers of the Vaccine Name concept. HPV1 is hidden unless lower-cased `patient.gender` is `female` or `f`
and the form-engine completed age is 9 through 13.
HPV2 is hidden unless a patient-level `hpv2_offer` calculation is `due` or
`overdue`. That field sits outside the repeating group, so every row reads
the same result. Hiding is not the control. Route validators reject a save
unless `hpvAdministrationGate` returns `due` or `overdue`. An estimated birth date is described below.

The gate calls `evaluateSequence` for `HPV1` or `HPV2`. It does not keep a
second schedule. Sex is `patient.gender` after lower-casing. `female` and `f`
are eligible, so `F` counts. `male`, `m`, `other`, `unknown`, and a
missing gender are not. History is the same consolidated FHIR and national-form
reader. A conflicting or unreadable HPV record fails closed. An HPV1 that is
already too young or too old is still refused when history cannot be loaded.
An age-eligible HPV1 is not saved in that case, because the duplicate check
was not completed. HPV2 is never saved when history cannot be loaded.

### Estimated birth date (LE-681)

FHIR gives an estimated birth date only as a year, or as a year and month under the age of 6. The HPV check
needs a full date, so it refused every such girl, with the message for an unread history. That was an effect
of the date format. [LE-560](vaccine-eligibility-le560.md) left estimated birth dates as an open decision, and
no document gives a clinical reason to refuse HPV.

From Immunization v1.18:

- **Date used.** The full estimated date that registration stored, read from the patient record. Registration
  works it out from the age entered: the day of registration, less the years and months. The year alone is
  not used, because it can make a girl up to a year older. A birth date with only a year, or a year and month,
  is therefore never completed with an invented day. If the stored date cannot be read, HPV is refused as
  for an unread history.
- **9 to 13 years on that date:** HPV can be saved. *Estimated age* beside the vaccine says that the age must be
  confirmed with the girl or her caregiver. It does not stop the save and is not stored.
- **Outside that age:** refused. The message says that the birth date is estimated and that a correction in
  registration changes the result.
- HPV1 is offered to every female up to 18 years whose birth date is estimated, and HPV2 also when she is too
  old for it, so that the user can read the reason.
- All other checks (sex, dose order, interval, duplicates) are unchanged.

`hpvOnEstimatedAge` in `routineImmunizations` (`config-national.json`) is the switch. `true` is the behaviour
above. `false` refuses HPV on every estimated birth date and says so. The clinical team has still to confirm it.

The form asks for this with the last argument of `hpvAdministrationGate`. Form 1.17 with a newer chart
extension, and form 1.18 with an older one, both refuse as before.

What the other checks do with an estimated birth date, not changed here:

| Check | Result |
| --- | --- |
| Td | Works. No age rule; the first day of the year or month is used |
| OPV, Penta and other vaccines without an age rule | Can be saved. No warning that a dose is early, and no required return date |
| BCG, OPV0 | Not offered, and refused as if too old |
| Pediatric Pfizer 1 and 2 | Refused: "age or immunization history could not be checked" |
| Vitamin A | Neither strength is offered |
| Infant feeding | Works, from the first day of the month |
| Routine schedule on the Immunizations page | Every dose that is not recorded is shown as not resolved |
| Growth chart | Nothing is plotted by age, on purpose: [growth-chart.md](../metadata-specs/growth-chart.md) |

Open questions for the clinical team:

1. May HPV be given on an estimated age?
2. Must the health worker record that the age was confirmed, and with whom? Nothing is stored today.
3. Should BCG, OPV0, Pediatric Pfizer and Vitamin A follow the same rule? Their age limits are days or months,
   so an estimate can be wrong by more than the limit.

## History display and the ANC Date-of-TT gate (LE-563)

[`immunization-history-display.md`](immunization-history-display.md) covers the chronological,
deduplicated "Previous immunizations" display built from this module's two readers, and the new
symmetric save-time gate on the ANC form's Date-of-TT1–TT5 questions (the Immunization form's
`td_gate` already had one; the ANC side did not). It also re-confirms the duplicate-save blocker
below is unchanged.

## What this is not

This is not the routine childhood schedule. That policy, its due ages, and its
dashboard stay in the LE-559 schedule. Sequencing does not define due ages for
the 6-, 10-, or 14-week contacts, BCG, OPV0, or MCV, and it does not replace
the schedule widget. The two layers share canonical dose identity and history.
