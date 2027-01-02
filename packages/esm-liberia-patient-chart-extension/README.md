# esm-liberia-patient-chart-extension

**Build class: Custom Build** (IMPLEMENTATION.md §3).

A generic **observations-by-encounter** widget for the patient chart summary. It shows the
patient's encounters of the configured types as rows and the configured concepts as columns
(or as graph series), and its **Add** button opens the configured AMPATH form in the
standard `patient-form-entry-workspace`. It has no programme-specific defaults: every concept,
encounter type and form comes from content-package configuration.

First consumer: **TB Screening**, configured in `content-liberia-national`
(`configuration/frontend_configuration/config-national.json`). Partograph and ANC summaries
are planned consumers (`src/index.ts`).

## Where it is mounted

| Extension | Slot | |
| --- | --- | --- |
| `liberia-obs-widget` | `patient-chart-summary-dashboard-slot` | full width, online only |

`liberia-growth-chart` is described [below](#growth-chart-le-665). The position of the first on the summary is set by the slot's `order` in `config-national.json`. Data
comes from `/ws/rest/v1/encounter` for the patient.

## Configuration

The config key is **`liberia-obs-widget`** — `startupApp` defines the schema under that
name, not under the package name.

| Key | Default | |
| --- | --- | --- |
| `title` | `Observations` | Header; may be a translation key |
| `formUuid` | `''` | AMPATH form for **Add**; empty hides the button |
| `encounterTypes` | `[]` | Encounter type UUIDs to include |
| `displayMode` | `table` | `table`, `graph` or `switchable` |
| `data` | `[]` | Ordered `{concept, label}`; an empty label shows the raw concept UUID, so always set one |
| `maxEncounters` | `5` | Encounters per page |
| `oldestFirst` | `false` | |
| `showAddButton` | `true` | |

Only one instance is configured today: the schema has a single key, so a second programme
cannot yet be added without a code change.

## Growth chart (LE-665)

`src/growth-chart/` draws the growth of a child under 5 on the WHO Child Growth Standards (2006), from
measurements the forms already save. `liberia-growth-chart` is in
`patient-chart-vitals-biometrics-dashboard-slot`, below the vitals and biometrics widgets, with their
access condition. The rules, their sources and the open questions are in
[`docs/metadata-specs/growth-chart.md`](../../docs/metadata-specs/growth-chart.md). Config:
`growthChart.*ConceptUuid`; an empty concept leaves that measurement out.

## Medication chart (LE-710)

`src/medication-chart/` is the *Medication chart* page of the patient chart (`liberia-medication-chart` and its link): the
prescriptions of an admitted client as ordered, and the doses given or not given. The server decides who records and what is
accepted. Rules and open questions: [`docs/metadata-specs/medication-chart.md`](../../docs/metadata-specs/medication-chart.md).

## Imaging (LE-716)

`src/imaging/` is the *Imaging* page of the patient chart (`liberia-imaging` and its link): requests for an X-ray or an ultrasound, what
became of each, and the reports. The server decides who writes and what is complete. Rules and open questions:
[`docs/metadata-specs/radiology.md`](../../docs/metadata-specs/radiology.md).

## Critical laboratory results (LE-720)

`src/critical-results/`: results outside their critical limits that nobody has confirmed, above every page of the chart
(`liberia-open-critical-results`), and who confirmed the others, on the results page (`liberia-confirmed-critical-results`). Both show nothing
while the alerts are switched off. Rules, limits and open questions: [`docs/metadata-specs/critical-results.md`](../../docs/metadata-specs/critical-results.md).

## Licence

The WHO growth standard tables in [`who-growth-standards/`](who-growth-standards/NOTICE.md) are GPL-3;
the rest is MPL-2.0 with Healthcare Disclaimer. `package.json` names both. Keep code out of that folder.
`rspack.config.js` builds each table as a file of its own (`dist/who-growth-standards.*.js`) and copies
the licence and notice beside them. A licence review is recorded as open in
[`HANDOVER.md`](../../HANDOVER.md#licence).

## External records (LE-386)

`src/external-records/` is the data layer for an imported patient's history from other
facilities. It reads only this facility's copy, never central directly.

- `useExternalRecords(patientUuid)` → `{ isImported, status, asOf, facilities, sections, refresh() }`,
  from `GET /ws/rest/v1/liberiaemr/remotehistory/local/{uuid}`. Nothing is fetched without
  `View Remote History`; `isImported` is false for a patient who never came through Remote Search.
- `status`: `fresh | offline | stale | notRetrieved | unavailableOffline | empty`.
- `refresh()` posts to `…/local/{uuid}/refresh`, re-reads, and shows the outcome snackbar.
- `formatAsOf()`: `02-Oct-2026, 08:14 (2 days ago)`, from the framework's `formatDatetime` and `duration`, so it follows the user's locale.

In the chart (all gated by `View Remote History`, `offline: true`):

| Extension | Slot |
| --- | --- |
| `liberia-external-records-summary` (card) | `patient-chart-summary-dashboard-slot`, first via `config-national.json` |
| `liberia-external-records-banner-tag` | `patient-banner-tags-slot`, hidden in search results and when no facility has records |
| `liberia-external-records-dashboard-link` | `patient-chart-dashboard-slot`, `order: 5.5` (directly below Visits, 5) |
| `liberia-external-records-dashboard` (page) | `patient-chart-external-records-dashboard-slot`: every section, facility filter, Last ANC contact, encounter index |

Reusable pieces: `external-records-sections.ts` defines each section's columns once;
`ExternalRecordsTable` renders any section (EXTERNAL / READ ONLY tags, Facility column,
paging); `ExternalRecordsStatusView` is the status bar or empty state. Config:
`externalRecords.summarySections` (at most two, default `["allergies", "conditions"]`),
`externalRecords.dashboardSections` (order of the dashboard, default all), `dashboardIcon` and
`pageSize` (default 5).

## Results and medicines on the Discharge Summary (LE-668)

`src/discharge-chart/` is a control for the form engine, registered at startup under the rendering
`liberia-admission-chart`. It is a text answer with a list from the chart above it; the user ticks lines and
adds them to the text. What it lists and why is in
[`docs/metadata-specs/ipd.md`](../../docs/metadata-specs/ipd.md) §1.1.

A question that uses it needs two things: `questionOptions.chart`, with the `source` (`results`, `medicines` or
`homeMedicines`) and the UUIDs that identify an admission; and
`"readonly": "admissionChartContext(node, patient, visit, mode)"`, because the engine does not give a custom
control the patient, visit or mode. An engine that does not find the control leaves the question out.

## Printed referral letter and discharge summary (LE-673)

`src/print-letters/` prints a saved record from the Visits page (`liberia-print-letters` in
`patient-chart-encounters-dashboard-slot`). `letter.ts` works out what the page says from the server's answer and
the form's own questions, `letter.component.tsx` is the page, and the extension prints it from a hidden frame. The
rules are in [`docs/metadata-specs/referral.md`](../../docs/metadata-specs/referral.md) §5. Config `printLetters`:
encounter type and form versions, key questions (blank ones print *Not recorded*) and questions to leave out.

## Printed birth and death notifications (LE-709)

`src/vital-notifications/` prints them from the Visits page (`liberia-vital-notifications`). The server
(`/ws/rest/v1/liberiaemr/vitalnotifications`) lists the records, gives the number and records each print.
`notification.ts` fills the layout of the configuration. The rules are in
[`docs/metadata-specs/vital-records.md`](../../docs/metadata-specs/vital-records.md).

Config `vitalNotifications.birth` and `.death`: `title`, `heading`, `sections` with `lines`, `signatures`, `isOfficial`. A
line has a `label`, and `from`: the first of these that has a value is printed.

| `from` | Value |
| --- | --- |
| The id of a question, such as `birth_weight` | The answer in this record. For a question about a baby, that of this baby |
| `client.name`, `.identifier`, `.nationalId`, `.birthDate`, `.ageAtEvent`, `.sex`, `.residence`, `.phone` | The client of the chart: for a birth the mother |
| `facility.name`, `.district`, `.county` | The facility where the record was made |
| `record.date`, `.place`, `.providers` | The record |
| `baby.order` | *Single*, or *Baby 1 of 2* |
| `delivery.facility`, `.area`, `.method` | For a birth on a labor form: this facility, its district and county, and the delivery method of the same visit |
| `chart.causeOfDeath` | The cause chosen in *Mark patient deceased* |

`writeIn: true` prints a line to write on when there is no value. `hideWhenBlank: true` leaves out a section without values.

## Development

```bash
yarn install
yarn start        # openmrs develop against the facility dev server
yarn typescript
yarn test
yarn verify       # yarn typescript && yarn test
yarn build
```

`start:local` (port 8082, backend `localhost:8085`) passes
`../../distribution/frontend/config/config-national.json`, which does not exist; the file is
`content-packages/content-liberia-national/configuration/frontend_configuration/config-national.json`.

`yarn test` runs the form and logic tests with Node's test runner (`node --test`, TypeScript
stripped; Node 22.15 or later). `yarn lint` calls `eslint`, which is not a dependency of this
package.

## Build and publish

- **CI gate** (`ci.yml`, job `frontend`): `yarn install --frozen-lockfile`,
  `yarn typescript`, `yarn test`, `yarn build` on every PR.
- **`packages.yml`**: `tsc`, tests and build on changes to `packages/**` (no lint — `eslint` is not
  a dependency); publishes `1.0.1-pre.<run>` to npm tag `next` on a merge to `main`, and the
  release tag to `latest` on a GitHub release. See
  [`packages/README.md`](../README.md#ci-and-publishing).
- **Pin**: `spa.frontendModules.@liberiaemr/esm-liberia-patient-chart-extension`
  in `distribution/distro.properties`. Publishing does not change it.
