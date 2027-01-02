# Metadata specification: Critical laboratory results

A laboratory result outside its critical limits raises an alert for the person who ordered the test, until somebody confirms having seen
it (LE-720). DAK process: EMR.H. Traceability: [traceability-lab.csv](../dak/traceability-lab.csv). The tests are in [lab.md](lab.md).

> Status: **switched off as shipped.** The clinical lead approves the limits in section 4 first.

## 1. The switch

| Setting | Shipped | Meaning |
| --- | --- | --- |
| `liberiaemr.criticalResults.from` | empty | **Empty: off.** A date such as `2027-02-01`: on, for results saved from that day, so that old results raise nothing |
| `liberiaemr.criticalResults.minutes` | 120 | After this time without a confirmation the second group sees the alert too. The 2 hours are from source A, page 11; the facility can choose another time |
| `liberiaemr.criticalResults.secondGroup` | Facility in-charge | Roles, with a semicolon between them. The DAK document names the officer in charge |

While it is off, the chart and the home page show nothing of this, and nothing is saved. A date that cannot be read does not hide alerts: every critical
result is listed, and the list names the setting. Each facility has its own settings.

## 2. What raises an alert

OpenMRS 2.8 compares a number with the limits of its concept when it is saved, and marks it *critically low* or *critically high*. It keeps the limits that it
used with the result. The alert is built on that mark and adds no comparison of its own. So it is the same for a result from the laboratory
page, an encounter, `/obs` or an analyser, alone or in a panel.

| Case | What happens |
| --- | --- |
| Which results | Those of an ordered test, and those in a *Lab Results* encounter. A number that a clinician types on a form, such as the haemoglobin of an antenatal visit, raises none (question 7) |
| At the limit | Counts as critical. That is how OpenMRS compares |
| Coded and text results | None. OpenMRS marks numbers only (question 5) |
| Corrected | The alert follows the new value. Another critical value has to be confirmed again. The same value, or an edit of a comment, keeps its confirmation |
| Corrected to a value in a range without a limit | OpenMRS can leave the old mark. The limits stored with the result are looked at too, so it raises none |
| Deleted | The alert is gone |
| Limits changed later | Results that are saved already keep the limits they were saved with |
| The client died | The alert stays, with a tag |
| Two records of a client are merged | Alerts and confirmations move along |

## 3. Who sees and confirms it

- **In the chart**, above every page: whoever may open the result. It says who ordered the test and whether it was confirmed in time.
- **On the home page**, *Critical results*, with the number in the menu: the alerts that wait for this user. It has no pages and no limit, and is read again every minute.
  A new result can take half a minute to appear.
- **The person who ordered** confirms with *I have seen this result*, also when they entered it themselves.
- **The second group** sees and confirms it after the time above, or at once when the person who ordered has no account, a retired one, or one that no longer reads
  results. When no account holds a role of the group, every reader of the result is in it, so that no alert waits for nobody.
- The name and the time are kept. When two people confirm at the same moment, the first one stays and both see it.

| Role | Reads the alert in the chart | Confirms |
| --- | --- | --- |
| Clinician, Physician Assistant, Midwife | Yes | For the tests they ordered |
| Facility in-charge | Yes | As the second group, and for the tests they ordered |
| Lab Technician, Systems Administrator | Yes | No, except when they ordered |
| Nurse, Pharmacist, Registrar, Records Officer, Finance | No | No. They do not read laboratory results |

No role has a new privilege. Each result goes through the same checks as on the results page: one that the user may not open, such as in a private consultation,
is not listed or counted. A hidden sensitive value ([ADR 0016](../adr/0016-sensitive-values.md)) shows only that a result waits, and is confirmed after the values are shown.

## 4. Limits for approval ⚠

**Nothing in this table was changed in the system.** *In the system now* is what CIEL or the national files already hold: with the switch on, those raise alerts. The
*published* values are a proposal. Adding them before approval would change the colours of the results page while the switch is off, so they are not loaded.

Sources, opened on 2 January 2027:

- **A.** Royal College of Pathologists, *Best practice recommendations: The communication of critical and unexpected pathology results* (G158), version 2, May 2026. It is British advice, and
  asks each service to set its own limits (page 3).
- **B.** WHO, *Guideline on haemoglobin cutoffs to define anaemia in individuals and populations*, 2024. Its values define *severe anaemia*; it does not call them critical results.
- **C.** WHO, *Pocket book of hospital care for children*, second edition, 2013.

| Test (CIEL), unit here | Age | In the system now | Published limit | Source, page |
| --- | --- | --- | --- | --- |
| Haemoglobin (21), g/dL | Adults and children | Low 7. High 17 to 22 by age and sex | Low: below 5 with small or large cells, below 7 with normal cells. High: above 19 | A, 17 |
| | 6 to 59 months, and pregnancy | Low 7 | Severe anaemia: below 7 | B, 10 |
| | 5 years and older, not pregnant | Low 7 | Severe anaemia: below 8 | B, 10 |
| | Newborn | Low 7 to 11 by age and weeks of pregnancy. High 20 to 24 | No source found | |
| Hematocrit (1015), % | All | Low 21 (CIEL) | High: above 55, together with haemoglobin above 19. Low: no source found | A, 17 |
| Platelets (729), 10^3/mL ⚠ | All | Low 49 (CIEL) | Low: below 30. High: above 1000 (10^9/L, the same as 10^3/uL) | A, 17 |
| White blood cells (678), 10^3/uL | All | Low 1.4 (CIEL) | No source found for the total. A has neutrophils only: below 0.5, above 50 | A, 17 |
| Red blood cells (679), 10^6/uL | All | Low 2.3 (CIEL) | No source found | |
| CD4 count (5497), cells/uL | All | Low 99 (CIEL) | No source found that calls a value critical | |
| Serum glucose (887), fasting glucose (160912), **mg/dL** | Under 16 years | None | Low: 45. High: 270 (15 mmol/L) | Low: C, 16, in mg/dL. High: A, 13 |
| | 16 years and older | None | Low: 45 (2.5 mmol/L). High: 450 (25 mmol/L) | A, 13 |
| | Severe malnutrition, child | None | Low: 54 | C, 16 |
| Serum creatinine (790), umol/L | Under 16 years | None | High: 200 | A, 12 |
| | 16 years and older | None | High: 354 | A, 12 |
| Blood urea nitrogen (857), mmol/L ⚠ | Under 16 years | None | High: 10, as **urea** | A, 12 |
| | 16 years and older | None | High: 30, as **urea** | A, 12 |
| White cell parts (1336, 1338, 163426), MCV, MCH, MCHC, RDW | | None | No source found for the unit here (%) | |
| Sedimentation rate (855), total cholesterol (1006), filtration rate (161132) | | None | No source found | |
| Malaria rapid test (1643) and smear (32) | All | Not possible | A lists any positive film, for a country without malaria. No source found for a country where it is common | A, 18 |
| HIV rapid test (1040) | | Not possible | No source found. A names a new positive among results to be told, without a limit | A, 23 |
| Sickle cell (160225), blood group (300), VDRL (299), syphilis (165303), hepatitis B (159430) and C (1325), typhoid (165562), H. pylori (163348) | | Not possible | No source found | |
| Urine panels (169214, 163697), pregnancy test (45), stool (304), Pap smear, HPV test | | Urine numbers: none. Others: not possible | No source found | |

Not on the order list, and can already raise an alert when a result is recorded for an order: potassium (1133) 2.4 and 6.6 mmol/L, sodium (1132) 123 and 156 mmol/L, INR (161482) 4, alkaline
phosphatase (785) 541 U/L or by age. Source A has potassium 2.5 and 6.5 (page 12), sodium 120 and 160, and 130 as the lower one under 16 years (page 12), and INR above 6.5, or above 5 on warfarin (page 18).

**Units.** A limit belongs to one concept, and a concept has one unit, so a limit in mmol/L cannot meet a result in mg/dL. Glucose in mmol/L (1458) and creatinine in mg/dL (164364) are
other concepts and have no limits. Converted here: glucose 1 mmol/L = 18 mg/dL. ⚠ CIEL writes the unit of platelets as 10^3/mL, and its normal range (134 to 419) fits 10^3/uL: the laboratory confirms
what is entered (question 3). ⚠ A limit for urea fits *blood urea nitrogen* only when the laboratory reports urea in that field (question 4).

### To change a limit

- **On one server, without a release:** an administrator changes *Critical low* or *Critical high* of the numeric concept in the concept dictionary of the older administration pages. A test
  with limits by age uses its *reference ranges* instead (`conceptreferencerange` over REST): while a range fits the client, the limits of the concept are not used.
- **For all facilities:** rows in `conceptreferencerange/` of the national package, one for each age, as for haemoglobin. A row gives all limits of that age, also the normal ones. No row for the concept
  itself is needed, which would rewrite the names of a CIEL concept ([lab.md](lab.md#load-order)).
- The change is in the audit log. It is not sent by sync: it is made on each server, or comes with a release. A release that brings a new CIEL export or a changed file can
  put the limits of the concept back, so an approved limit belongs in the package.

## 5. Where it is kept

The alert is not stored. It is worked out from the result on each read, so a correction, a deletion and a merge need no extra step, and sync cannot raise it a second time.

The confirmation is one *Critical Result Seen* encounter at the time of the confirmation, by the user who confirmed, with the identifier of the result in
`concept.lab.critical-result-seen`. It is not in the encounter of the result: the results form of the laboratory page reads every answer there as a result of the order. There is no new table. The encounter type names a view
privilege that no role holds, so the confirmation is read with its result only. Nothing else writes one (`DoseWrites`).

Encounters and observations are what sync already sends and what the audit log already records. At central the results page shows who confirmed, when the setting is on there too. Nothing is confirmed at central and there is no list
across facilities. ⚠ Whether sync sends the mark *critically low* with the result was not checked; without it central shows nothing.

**Options compared:** a flag of the patient flags module has no confirmation and no person it is for. The alerts of OpenMRS core are for named users, are not sent by sync, and do not follow a correction. An own table is not sent by
sync. A comparison of our own would be a second rule beside that of OpenMRS.

## 6. Limits of this version

- The alert is seen by somebody who uses the system. There is no SMS, sound or message outside it. **It does not replace the telephone call of the laboratory.**
- The laboratory does not see on its own page that an alert was confirmed. The chart shows it.
- On a server with 400,000 results the list took about half a second on a test database, and is shared between users for 30 seconds.
- Setting the date later hides alerts of earlier results that are still open.

Checks: `CriticalResultsTest` (module), `src/critical-results/*.test.ts` (chart package), `src/critical-results/critical-results.test.tsx` (reports package) and `qa/e2e/cypress/e2e/CriticalResults.cy.ts`.

## 7. Questions ⚠

For the clinical lead:

1. Are the limits in section 4 right for the two facilities? Which published ones are added, and which CIEL ones (white and red blood cells, hematocrit, CD4) are kept?
2. Haemoglobin: 7 for everybody as now, 8 from 5 years as in source B, or 5?
3. Is the platelet count entered in thousands per microlitre, as its normal range suggests?
4. Is *blood urea nitrogen* reported as urea or as nitrogen?
5. Should a coded result raise an alert, such as a positive malaria smear of a pregnant woman or a small child? No source for that was found.
6. Is 120 minutes right, and should it be shorter for some tests?
7. Should a critical number that is typed on a form, without an order, raise an alert too?
8. May a nurse on the ward confirm for the person who ordered? Nurses do not read laboratory results now.

For the MOH:

9. Is the Facility in-charge the second group at night and on weekends, or another role?
10. Does a confirmation also have to say what was done?
