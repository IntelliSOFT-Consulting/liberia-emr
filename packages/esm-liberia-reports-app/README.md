# esm-liberia-reports-app

**Build class: Custom Build** (IMPLEMENTATION.md §3). Jira LE-335.

The **indicator report runner** for the MOH reports built by `modules/liberiaemrreports`:

1. choose a report;
2. choose a month or a quarter, and a location;
3. run it and follow its status;
4. read the figures grouped by indicator and disaggregation;
5. export CSV or Excel.

The reports are aggregates only; nothing patient-level.

The package also holds five pages that are not MOH reports: [open referrals](#open-referrals),
[overdue antenatal contacts](#overdue-antenatal-contacts), [imaging requests](#imaging-requests),
[critical results](#critical-results) and [end of day takings](#end-of-day-takings).

Why this is not `@openmrs/esm-reports-app` (which stays pinned for administrators):
[ADR 0010](../../docs/adr/0010-indicator-reporting-mamba-etl.md) decision 8a.

## Open referrals

LE-667. A home dashboard at `/home/open-referrals`: the clients referred to another facility whose
feedback is not complete. What *open* means, who sees the list and why it is built this way:
[referral.md](../../docs/metadata-specs/referral.md) section 3.

- It reads `GET /ws/rest/v1/liberiaemr/openreferrals`, served by `modules/liberiaemr` from the live
  records, so it does not wait for the reporting ETL. The server filters, sorts and pages.
- The link is shown to holders of `Manage General Consultation`, written once in `routes.json`. The
  server decides again for every request.
- It is here because this package already has the home dashboard link and the table tooling. It shares
  nothing else with the reports, and the National Reporting Officer does not see it.

## Overdue antenatal contacts

LE-671. A home dashboard at `/home/overdue-antenatal`: women with an open pregnancy whose return date has passed.
The rules are in [antenatal-followup.md](../../docs/metadata-specs/antenatal-followup.md).

- It reads `GET /ws/rest/v1/liberiaemr/overdueantenatal`. The link is shown to holders of `Manage ANC`.
- **Record attempt** opens the *Antenatal Follow-up Attempt* form in the patient forms app's
  `exportedPatientFormEntryWorkspace`, registered in `routes.json` as the Wards app does. It is given no visit, so
  none is started. The server names the form, so no UUID is written here.

## Imaging requests

LE-716. A home dashboard at `/home/open-imaging`: requests that wait for an examination or a report. It reads
`GET /ws/rest/v1/liberiaemr/imaging/open`, which sends all of them in one answer, and is shown to holders of `Report Imaging`. Rules:
[radiology.md](../../docs/metadata-specs/radiology.md) section 3.

## Critical results

LE-720. A home dashboard at `/home/critical-results`: laboratory results outside their critical limits that wait for the user. It reads
`GET /ws/rest/v1/liberiaemr/criticalresults/open`. The link shows their number, and is not there while the alerts are switched off. Rules:
[critical-results.md](../../docs/metadata-specs/critical-results.md).

## End of day takings

LE-34. A home dashboard at `/home/takings`, next to *Billing*: what a cashier took on one day, to compare with the
cash counted. What is counted and who sees it: [billing.md](../../docs/metadata-specs/billing.md#end-of-day).

- It reads `GET /ws/rest/v1/liberiaemr/takings`. The server decides whose takings the user reads and adds them up.
- The link is shown to holders of `Manage Cashier Bills` or `View All Cashier Takings`. `routes.json` asks for all of
  a list of privileges, so there it is a `displayExpression`.
- Dates and times are the server's and are shown as sent. When a load fails, no figure, print or file is offered.
- *Cancel payment*, for holders of `Cancel Cashier Payments` (`mayCancel` in the answer), asks for a reason and voids
  the payment through the billing module (LE-693). It is not printed.
- *Print* copies the report into a frame of its own (`src/takings/print.ts`), so that the app's menus are not printed.

## Backend calls

Every report call is reportingrest 2.0.0, as in
[`docs/reporting/README.md`](../../docs/reporting/README.md) §4. Nothing from §4.3 is used.

| Step | Call |
| --- | --- |
| List reports | `GET reportingrest/reportDefinition?v=full`, filtered to `reportUuids`, in that order |
| Formats | `GET reportingrest/reportDesign?reportDefinitionUuid=…`: CSV and Excel told apart by `rendererType` |
| Run | `POST reportingrest/reportRequest` with the CSV design. A report with no CSV design cannot be run; no other design stands in for it |
| Poll | `GET reportingrest/reportRequest/{uuid}` every `pollIntervalMs`, until `COMPLETED`, `FAILED` or `SAVED` |
| View | `GET reportingrest/reportDataSet/{report}/indicators?startDate&endDate[&location]` |
| Download CSV | `GET reportingrest/downloadReport?reportRequestUuid=…` of the run |
| Download Excel | a second `POST reportRequest` with the Excel design, polled, then `downloadReport` |
| Cancel | `DELETE reportingrest/reportRequest/{uuid}`, also sent for a run or export left unfinished when another report is chosen |

- **Why the view evaluates again.** The CSV renderer writes column *labels*, which lose the
  `<CODE>_<part>` names that the view groups by (§3.3). The view is cached per run (its
  request UUID), so running the same report, period and location again, for example after an
  ETL refresh, fetches fresh figures.
- **How `fileContent` is decoded.** `src/reports/report-file.ts` is the one place. It accepts
  base64 (Jackson's encoding of `byte[]`, and what the upstream reports app assumes), a byte
  array, or plain text, until LE-335 confirms the encoding on a real stack.

Instance role, facility location and ETL freshness come from
`GET /ws/rest/v1/liberiaemrreports/context`, served by the reports module
(`ReportingContextService`; ADR 0010 decision 8a). The page fails closed:

- **Runs only when the location is known.** That means the endpoint answered, and either said
  `central` or gave the facility's location UUID.
- **Otherwise it runs nothing.** Run and the downloads are disabled, and the page says
  "Reporting context unavailable; cannot determine this site's location. Try again or contact
  ICT.", with a Try again button.
- **Why it does not assume a facility.** Leaving `location` out means national at central. A
  context outage at central would then run a national report under a "This facility" label.
- **An unknown role** in an answer that carries the facility's UUID is still a facility. The
  run names that UUID, and the backend clamps to it (§3.2).
- **Every run names its location** except national, which is sent only when the context says
  `central` and the user chose it.

## What it shows

- **Access.** Only users holding **Export National Report** see the menu item and the page.
  Everyone else sees a notice. The privilege is written once, in `routes.json`: the app shell
  reads it there for the menu item, and `src/privileges.ts` reads it from there for the
  components. It is not a config key, because the app shell cannot read config and the reports
  module enforces the same fixed privilege on the server.
- **Report data freshness.** Read from the last ETL run's `status`
  (`src/context/reporting-context.resource.ts`, `etlRefreshState`):
  - `SUCCESS`: its completion time, as how fresh the figures are.
  - `RUNNING`: "A data refresh is in progress", with the last completion time if the run
    carries one, otherwise its start time.
  - `ERROR` or `INTERRUPTED`: a warning that the last refresh failed. No time is shown: core
    rewrites such a run's times to the last good run's, so they are not that run's own.
  - No status, or one the page does not know: a warning, and no time.

  At central, a second notice says that figures lag the facilities' own reports until sync
  catches up.
- **Location.**
  - At a facility: the facility, fixed.
  - At central: national by default, then a county, a district, or a facility found by name
    or MFL code. The most specific choice is reported on.
  - The central options come from the same `Health Facility`-tagged location list as the login
    facility switcher (LE-324), read through `GET /location`, so the user needs **Get
    Locations**. `src/location/mfl-locations.resource.ts` shares that app's
    `facility-picker.resource.ts` paging, filter and hierarchy reading, but not its address
    fallback: a facility with no parent location is found by name or code only. Its header says
    what to keep in step.
- **Not-captured notes.** The selected report's `description` is shown as "What this report
  cannot count". The reports module is expected to write each report's not-captured
  disaggregations there.

## Where it is mounted

| | Name | Where |
| --- | --- | --- |
| Page | `root` | route `indicator-reports` |
| Extension | `indicator-reports-app-menu-item` | `app-menu-slot`, online only, privilege `Export National Report` |

**Backend dependencies** (`routes.json`) are `webservices.rest >=2.47.0` and
`reportingrest >=2.0.0`. Both are real published versions.

`liberiaemrreports` and `mamba-etl-liberiaemr` are **deliberately not declared**. They are
built in-tree and stamped `0.0.0-ci` in CI, so a version floor would raise the "unresolved
backend dependencies" alert that fails Cypress. This is the same reason the sync status app
omits `liberiaemr`.

## Configuration

| Key | Default | |
| --- | --- | --- |
| `reportUuids` | `[]` | The MOH reports, as `${var.report.<sheet>.uuid}` in `config-national.json` once the reports module declares them. Empty: the page says no reports are available |
| `dataSetKey` | `indicators` | The data set shown on screen |
| `facilityLocationTag` | `Health Facility` | The central picker's facility list |
| `mflCodeAttributeTypeUuid` | `''` | Set to `${var.…}` to search by MFL code |
| `maxFacilitiesShown` | `8` | |
| `pollIntervalMs` | `3000` | |
| `monthsOffered` / `quartersOffered` | `12` / `8` | Counting back from the current period, which is marked "in progress". The default is the last complete period |

Once the reports module declares its variables, add this to `config-national.json`:

```json
"@liberiaemr/esm-liberia-reports-app": {
  "reportUuids": [
    "${var.report.rmncah.uuid}", "${var.report.nutrition.uuid}", "${var.report.malaria.uuid}",
    "${var.report.ncd.uuid}", "${var.report.emr-ops.uuid}"
  ]
}
```

## Development

```bash
yarn install
yarn start:local  # openmrs develop on port 8084 against localhost:8085
yarn test         # jest; the backend is src/testing/mock-backend.ts
yarn lint         # eslint with @openmrs/eslint-config (eslint.config.mjs), as the login app
yarn verify       # yarn lint && yarn typescript && yarn test
yarn build
```

**Unit tests.** Until the reports module exists, the tests run against
`src/testing/mock-backend.ts`. Its shapes are taken from the reportingrest-omod 2.0.0 sources.
They cover:

- periods, column-name parsing and disaggregation wording;
- every `fileContent` shape;
- the §4.1 request body and design selection;
- the role failing closed, and no run at all when the context is unavailable or has no facility location;
- the full run → poll → view → CSV/Excel flow, and fresh figures when the same run is repeated;
- a report with no CSV design, one Excel export per click burst, a run or export dropped when
  another report is chosen, and an export whose status cannot be read;
- the facility and central location pickers;
- privilege gating.

**End-to-end.** `qa/e2e/cypress/e2e/IndicatorReports.cy.ts` is **pending** (`it.skip`) until
the backend and the pin reach the demo stack.
