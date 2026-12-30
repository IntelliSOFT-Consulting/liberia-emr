# Growth chart for children under 5 (LE-665)

A read-only chart on the **Vitals & Biometrics** page of a child under 5. It adds no concept, form or
encounter type. It is built in `packages/esm-liberia-patient-chart-extension/src/growth-chart/`, because
no app already shipped draws WHO growth lines by configuration.

> Status: **first cut, not clinically approved.** The questions in section 5 need the clinical team.

Source: WHO Child Growth Standards (2006), by sex. The tables are WHO's own files; their source and
licence are in the [notice](../../packages/esm-liberia-patient-chart-extension/who-growth-standards/NOTICE.md).
The rules marked *anthro* are those of WHO's R package `anthro` 1.1.0.9000.

## 1. What it shows

| Chart | Ages | Measurements |
| --- | --- | --- |
| Weight-for-age | 0 to 60 months | Weight, birth weight |
| Length/height-for-age | 0 to 60 months | Length/height |
| Weight-for-length/height | 0 to 60 months; 45–110 cm length, 65–120 cm height | Weight and length/height from the same encounter |
| Head circumference-for-age | 0 to 24 months | Head circumference |

Each has the z-score lines −3, −2, 0, +2 and +3, the child's points joined by a line, and a table view.
Pointing at a point, or the arrow keys, gives its date, value and z-score. The lines are grey and differ
by dash and label. There is no classification, alert, advice or colour with a meaning.

## 2. Where the measurements come from

| Measurement | Concept | Recorded on | Notes |
| --- | --- | --- | --- |
| Weight (kg) | CIEL 5089 | Triage, OPD, Nutrition Admission and Follow-up, Newborn PNC, Kangaroo Mother Care Daily, vitals app | |
| Length/height (cm) | CIEL 5090 | Triage, OPD, Nutrition Admission, vitals app | |
| Birth weight (kg) | CIEL 5916 | Newborn PNC, Kangaroo Mother Care Enrolment | Third Stage also saves it, but on the mother's chart |
| Head circumference (cm) | `concept.sick-child.head-circumference` | Sick Child Assessment only | |
| Bilateral pitting oedema | `concept.nutrition.oedema-grade` | Nutrition Admission and Follow-up, Sick Child Assessment | Read only to leave out weight-based z-scores |

Birth length (`concept.national.length`) is saved only on Third Stage, on the mother's chart, so the
child's chart cannot show it.

The concepts are set in `growthChart` of `config-national.json`, and head circumference in
`config-opd.json`. Observations are read through FHIR, every page of them, as the vitals widgets do.

## 3. Rules

| Rule | Source |
| --- | --- |
| Length table to 730 days, height table from 731 days | anthro |
| Whether the child lay or stood is not recorded, so no 0.7 cm correction is made. The chart says so | as in the triage W/Z and the nutrition indicators |
| Beyond ±3 SD, weight-based z-scores grow by the distance between the 2 and 3 SD values. Length/height and head circumference do not | anthro |
| "Check this value": below −6 or above +5 (weight-for-age), beyond ±6 (length/height-for-age), beyond ±5 (the other two). Also zero or less, and dated before birth. In the table, not drawn | WHO flag limits, anthro; the last two are ours |
| No weight-based z-score when bilateral pitting oedema is recorded at the same encounter. In the table, not drawn | anthro |
| Date of birth is an estimate: nothing is plotted by age. Weight-for-length/height is shown, read as length under 87 cm and as height from 87 cm | anthro, for an unknown age |
| Sex not male or female: values are listed, no lines or z-scores | WHO tables are by sex |
| Age counts whole days from the date of birth to the day in Liberia. It is not corrected for a child born early. The chart says so | |
| Birth weight is placed at age 0, whatever day it was recorded. The same value on several forms is one point; two values are two points | |
| Every measurement of a day is shown. Weight-for-length/height takes the latest of each in one encounter | as in the nutrition indicators |
| Hidden from the fifth birthday, and without a date of birth | |
| Loading failed: the card says so and shows no chart | |

The weight-for-length/height score uses the same code as the W/Z shown at triage, so the two agree.

## 4. Access

`liberia-growth-chart` has the same condition as the vitals and biometrics widgets beside it,
`Get Observations`, in `config-national.json` and in the module's `routes.json`. A test keeps the three
the same.

## 5. Questions for the clinical team

1. **Birth weight.** Is it right to plot it at age 0? When two forms give different birth weights, should
   both stay?
2. **Head circumference** is asked only on the Sick Child Assessment, so the chart will be nearly empty.
   Should Newborn PNC, Triage or a well-child visit ask it?
3. **Lying or standing.** Should the forms ask it? Without it, a child measured the other way is read
   about 0.7 cm wrong.
4. **Children born early.** Should their age be corrected, up to what age, and from which record? Kangaroo
   Mother Care asks the gestational age; other forms do not. Should another standard be used before term?
5. **Estimated dates of birth.** Is it right to plot nothing by age, or should an approximate chart with a
   warning be shown?
6. **Birth length** is on the mother's chart. Should Newborn PNC ask it?
7. **Oedema.** The OPD form asks "Is there edema?" without saying both feet. The chart does not use that
   answer. Should it?
8. **Which lines.** WHO also prints −1 and +1. Are the five lines enough?

## 6. After the merge

Merging does not deploy the chart. `packages.yml` publishes a pre-release of
`@liberiaemr/esm-liberia-patient-chart-extension` to npm. Then its pin in `distribution/distro.properties`
(and the version in `packages/README.md`) must be raised to that exact version in a second change. Until
then the new configuration keys are ignored.
