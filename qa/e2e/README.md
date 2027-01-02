# End-to-end tests (Cypress)

Browser tests against a fully launched distribution.

## Specs

Partograph assessment persistence: after an admission seeded at 4 cm, the test
opens the assessment form from Add and saves fetal heart rate, cervical dilation,
contractions and IV-fluid notes. It checks submitted values against REST read-back,
then verifies the saved date/time (Today for the current day, a calendar date otherwise) and observations in the same dashboard row
after save, refresh and navigation away/back. Other assessment fields and editing
existing assessments are not covered by this scenario.

Partograph display and ordering: a separate scenario saves two assessments with
distinct observations and verifies that the second encounter is newer and appears
first, followed by the first assessment and the admission baseline. Both saved
assessments' dates, times and observations are checked in the table. Graph plotting
and tooltip interactions are not covered.

In `cypress/e2e/`, with page objects in `cypress/pages/` and synthetic data from
`cypress/support/faker.ts`.

Three Family Planning scenarios that were quarantined (LE-568, LE-610) run again since
30 December 2026: the method gates, the implant sections with no chosen method, and the
fully completed implant visit. The form engine patch for LE-596 removed the re-render that
detached their fields; each passed three times in a row in [CI run 52673884024](https://github.com/IntelliSOFT-Consulting/liberia-emr/actions/runs/52673884024).
`keeps Obstetric Profile and Method Record open while Counselling Done stays Yes` uses none of
the page object's retries, so it fails if the sections vanish again.

| Spec | Covers |
| --- | --- |
| `Registration.cy.ts` | Login page and home page; registration required-field errors, name-known and date-of-birth-known toggles, future birthdate, request payload, 400/409/500 error dialogs, double submit (POST stubbed with `cy.intercept`); one registration against the live backend |
| `Visit.cy.ts` | Start a visit after registering a patient; end it |
| `ANCEnrolmentHelper.cy.ts` | Shared ANC enrolment helper: register synthetic patients, create and read back current and explicitly dated enrolments, then void test enrolments and patients |
| `ANCInitialAssessment.cy.ts` | Visit alone leaves both ANC forms hidden; an enrolled synthetic patient sees Initial but not Follow-up; saving Initial switches availability to Follow-up. Retains form-contract, obstetric-history, save, physical-exam, BP, IPT and fetal-assessment checks |
| `OPDConsultation.cy.ts` | OPD consultation form: contract; automatic First Visit and subsequent Follow-up Visit categories with manual override; read-only logged-in clinician and session location, including save payload and persisted encounter; clinician editable for backdated encounters only; vitals inputs and validation, BMI, general and systemic examination toggles, follow-up date, referral fields, complete save. Auto-capture assertions target the form 2.1 behavior introduced by LE-389 |
| `TBScreening.cy.ts` | TB Screening form: required radio groups and score, negative and mixed screenings, previous-treatment date, both saves |
| `LabourDelivery.cy.ts` | 1. First and Second Stage of Labor and Delivery form, for women aged 18–40: required Gravida, Parity and Delivery method; save with required fields only; ANC Gravida/Parity pre-fill and edited-value saves; Repair required for an episiotomy or laceration; Parity not above Gravida; SpO2, BP and fetal heart rate boundaries; Partograph admission and cervical-dilation prerequisites |
| `Partograph.cy.ts` | Female-only access and admission: a female patient sees the admission-required prompt, opens the First and Second Stage of Labor and Delivery form using Record Labour Admission, and saves required fields; the dashboard transitions to the cervical-dilation requirement without a reload. The link is absent for a male patient, and direct dashboard navigation shows the female-only notice without monitoring tables or controls. Boundary cases save separate admissions, attach real 3 cm / 4 cm observations through REST and verify read-back: 3 cm keeps monitoring blocked; 4 cm enables the table with the recorded value. The concept accepts whole numbers only, so 3 cm is the closest valid value below the threshold. These cases reload the dashboard and test gating, not form validation (admission has no dilation input and the Partograph form rejects values below 4 cm) |
| `FourthStage.cy.ts` | Fourth-stage BP and pulse integer ranges, field-local errors, correction and blocked saves; observation time uses the native time input selected by the field-level `datePickerFormat: "timer"` and is checked in the encounter save payload |
| `FamilyPlanning.cy.ts` | Family Planning: one patient and visit, with the form reopened between independently missing client type, counselling, and purpose (with counselling Yes) checks; no encounter save request, and a visible field-specific error for client type and counselling (purpose shows none yet — known defect). One patient saves New then Continuing client with counselling No, asserting all downstream sections hidden and only the client-type and counselling No observations submitted. Counselling Yes shows Purpose, Parity, Obstetric Profile and Method Record while method-specific sections stay hidden, then saving without purpose sends no request. Form 2.3: iterates every chosen method and asserts that none opens a method section except LAM (LAM and Pregnancy Assessment), then iterates every dispensed method and asserts the Pregnancy Assessment and implant section gates. LAM is not a dispensed option. The clinical decision-support scenarios share one patient registered once: implant insertion date required and no future dates, implant screening warning precedence, negative-pregnancy-test guidance per method, emergency-contraception day thresholds and invalid day counts, the read-only repeat pregnancy test date (today + 21) and its removal, and LAM eligibility at the six-month boundary (real dates; forced month/year rollover and month-end cases are follow-ups). Positive path: a fully completed implant visit (including method removal, pregnancy assessment and implant screening) saves, and every answered field is checked in the save request. The counselled sections stay open for the whole visit, checked over three openings with no retries (LE-596). Initial form-contract test remains pending |
| `Queue.cy.ts` | Add a patient to the queue from home-page search — **`it.skip`**: the `--demo` Careysburg content has no queue services configured |
| `IndicatorReports.cy.ts` | Indicator report runner: menu entry, fixed facility location and data freshness, run → completed → figures by disaggregation → CSV download — runs against the EMR-Ops report, the one registered on the demo stack today; see [Indicator reports](#indicator-reports) |
| `AuditLog.cy.ts` | ICT Auditor audit log viewer (MOH ICT SOP B3): creates an ICT Auditor and a Sync Conflict Reviewer; the admin changes a global property and a location over REST; the auditor finds both with old and new values (API and page), downloads the CSV; the Sync Conflict Reviewer has no menu entry and gets `403`. Until `@liberiaemr/esm-liberia-audit-log-app` is pinned, it loads `packages/esm-liberia-audit-log-app/dist/` into the page (build it first: `yarn install && yarn build` there) |
| `OpenedRecords.cy.ts` | Who opened a client's record (LE-717): a Physician Assistant opens a synthetic client with an HIV care visit over REST; the ICT Auditor finds one line with the role and no sign of the HIV record, on the page and over REST, and the admin finds both; the clinical user gets `403`; each look is in the audit log |
| `RoleSignIn.cy.ts` | Every login role signs in to O3 (MOH ICT SOP B2): for each of the ten roles in `ROLES`, a user holding that role alone signs in through the login page and location picker and stays on the home page with `user.person` in the session; the clinical roles and the Sync Conflict Reviewer read persons, the others get `403`; a role without `Get People` sees only its own person in the session; sampled reads (obs refused for the Records Officer, who is outside the module matrix; a filtered obs search of one patient for the Pharmacist, who may read TB Screening but not Laboratory; patients refused for the national roles). An idle user on the home page returns to the login page without an error, and signing in with an old activity time left in the browser keeps the new session (LE-635). Only the ICT Auditor reads the audit log (LE-371), and no role reads or decides identity reviews (LE-403). Shares `cypress/support/users.ts` with `AuditLog.cy.ts` |
| `ClinicalFormsApi.cy.ts` | REST, no browser. For each clinical form added or changed in December 2026 (third stage, Newborn PNC, OPD, Triage, Immunization, nutrition, cancer screening, inpatient, NCD, emergency, referral, kangaroo mother care, birth record, death notification): one live version, every concept and coded answer it records exists, a role that may use it stores an answer to every question and the values read back, and a role that may not is refused. Also: danger signs listed once (LE-651), Newborn PNC offered on a male newborn (LE-342), a referral closed by editing it, OPD diagnoses with rank, causes of death, a value outside a concept's limits refused, and the nutrition, NCD and kangaroo care programmes enrolled and closed at each exit. It ignores display conditions, and it is not clinical approval of the content |
| `VitalNotifications.cy.ts` | REST, no browser (LE-709). Twins and a stillbirth on the Third Stage form: two birth notifications with two numbers; a reprint is refused without a reason and keeps the number; the history; a Physician Assistant prints, a Pharmacist is refused. The card and the paper are not covered |
| `RepeatingRows.cy.ts` | LE-650. Twins on the Third Stage form, stored over REST, reopened and corrected in the browser: a blank length stays blank, and correcting it does not change the other baby's record. A visit with two vaccines on the Immunization form, reopened and corrected: both vaccines are shown, and each keeps its own record (LE-663) |
| `LabourEpisode.cy.ts` | LE-345. A Family Planning visit does not end a labour on the partograph |
| `RoleWorkflows.cy.ts` | Facility work as the real roles (LE-645): recorded vitals on the chart, ANC enrolment by the Midwife, a haemoglobin order from three roles through the lab queue to a decimal result, and that result on the Clinician's results page (LE-30), a prescription dispensed in two parts (LE-31), allergies added, corrected and removed by four roles and read by the Pharmacist (LE-690) and the Facility in-charge (LE-705), the lists of the allergy form (LE-697), the orders, results and medicines of the client as the Physician Assistant (LE-668) and the Facility in-charge (LE-694) read them, on the medicines page and the Discharge Summary too, the records nested in an order as the Lab Technician reads them (LE-702), and roles that must be refused. REST, except the chart pages. The Physician Assistant's vitals are **`it.skip`** because the product fails them |
| `FormReading.cy.ts` | REST. What the Physician Assistant and the Facility in-charge read when the chart opens a form (LE-662) and the vitals (LE-645): the requests of the form engine in its own representation, a saved form read back with its answers in the encounter and in the visit, the triage observations, and a record outside their modules on no list and in no total; a path in a custom representation refused; and visits asked for together in one session, each answered in full |
| `FormCorrection.cy.ts` | LE-708. A Nurse opens a saved Triage form in the browser, changes the pain score and saves: their own, and one that a colleague recorded. The new answer replaces the old one, the first recorder stays on record, and the Nurse who corrected it is added. The list of providers stays refused |
| `Imaging.cy.ts` | Imaging as the real roles (LE-716): a request without an answer about pregnancy is refused; the request is on the work list, an emergency first; of two results sent at the same moment one is saved; the Nurse reads only, and the Midwife and the Registrar are refused; a report and its correction on the page, with the first version kept. Until the pinned packages have the pages, it loads `dist/` of the chart extension and of the reports app |
| `MedicationChart.cy.ts` | The medication chart as the real roles (LE-710): no dose before the admission; a dose by the Nurse; the same medicine again is asked about; two records sent at the same moment, from one session and from an account that signs in with each request, of which one is saved; a removed dose is not among the encounters of the visit; four roles read only and two are refused; a correction on the page keeps the first record. Until the pinned chart package has the page, it loads `packages/esm-liberia-patient-chart-extension/dist/` |
| `RecordTotals.cy.ts` | REST and FHIR, no browser (LE-678, LE-699). For the Nurse, Midwife, Lab Technician, Clinician and Physician Assistant: the total, every page and the links between pages of FHIR Encounter and Observation searches, `_summary=count`, `_count=0` and the REST `totalCount` hold the records that the role reads, and each one opens. A search without a patient is refused, and the lists of the queues, the active visits, the laboratory and the pharmacy are answered. `/metadata` as JSON and XML for a visitor and each role |
| `PrivateConsultation.cy.ts` | REST and FHIR, no browser (LE-351). A Nurse with the additional role Private Consultation Provider records and reads one. Thirteen other roles see nothing of it in the encounter, observation, visit and FHIR lists, in a total, or on the forms menu, and cannot save one |
| `PasswordChange.cy.ts` | REST and FHIR, no browser (LE-680). A user who must change the password reads the session and is served nothing else until the password is changed; the same and a short password are refused; with the setting off the user is served as before. A colon in a new password is refused with the reason on each way to set one, and a password with other characters signs in (LE-688) |
| `PasswordReset.cy.ts` | The ways back to an account that must change its password, on the login pages and with the setting as shipped (LE-680): "Forgot password?" with its mail (read from `qa/api/mail-stub`), the link that `docs/runbooks/deploy.md` makes in the database, run as it is written there (needs Docker and the local facility stack), and the page that asks for a new password after signing in. Each link works once. A password that is made 91 days old in the database is asked for again, one of 85 days tells the days that are left, and one of the last three is refused on each way with the reason (LE-711) |
| `SecondStep.cy.ts` | A code after the password (LE-712), off as shipped and turned on for the spec. A Nurse sets up an authenticator app on the page and signs in with its code; the codes are computed in the test. The password alone is refused on REST and FHIR, a code works once, a recovery code works once, an administrator takes it away, and so do the statements of `docs/runbooks/second-step.md`, run as they are written there (needs Docker and the local facility stack). A role that must have it is led to the page and served nothing else, an account of a service is left out. Visitors, the health address and users without it are served as before. Until the login app is pinned with it, the spec uses this checkout's build |
| `OwnAlerts.cy.ts` | REST, no browser (LE-683). A Nurse, a Pharmacist and a Systems Administrator each read their own alerts: the list, `totalCount` and the pages, expired alerts when asked for, and themselves as the recipient; any other alert is not found. An administrator reads all of them |
| `Billing.cy.ts` | REST, as a Finance user: a price off the list, a quantity below 1 and a line with no service are refused; a bill paid part in cash and part by mobile money; a saved bill keeps its price when the list changes (LE-34, LE-654). End of day takings: a cashier reads their own and is refused another's, as JSON and CSV; the Facility in-charge reads all; a Nurse is refused. A saved payment cannot be removed, and only the Facility in-charge cancels one, with a reason (LE-693) |
| `Appointments.cy.ts` | REST, EMR.K states (LE-16): book each clinic service, check in, complete, miss, cancel, reschedule; a view-only role refused; a date on the OPD form books one Outpatient appointment, and one on the antenatal form an Antenatal Care appointment; each moves when edited and is cancelled when the form is deleted. Marking a client as deceased cancels a booking by hand. The answer about SMS reminders: a Registrar records and changes it, the earlier one is kept, a Nurse is refused. Nothing is sent |
| `SmsGateway.cy.ts` | REST, no browser (LE-16). The SMS gateway and the reminder job are off as shipped; with the `log` provider, which sends nothing, a test message is accepted and recorded with a masked number, a second one is too soon, and a text of one's own is refused; a Systems Administrator and a Nurse are refused. The settings are put back |
| `GatewayAddresses.cy.ts` | REST, no page. The gateway passes on only the addresses that the system needs (LE-679): a sample of the needed ones answers on the running server, and the gateway itself answers `404` for the others, signed in or not. The complete tables are in `qa/gateway/verify-addresses.sh` |
| `RestAddresses.cy.ts` | REST, no browser (LE-687). Who may use REST addresses: a visitor reads the session and nothing else; a Nurse, a Clinician and a Pharmacist read a form's schema and an administrator saves and removes one; the sync receiver updates the search index; addresses below a form resource's value are not served; settings and scheduled tasks for an administrator |
| `ExternalRecords.cy.ts` | Remote import and External records (LE-386, LE-387), with central's answers stubbed at the facility endpoints: a Records Officer imports with a reason (Cancel sends nothing; the progress dialog takes focus and reports progress; the import and history requests carry the reason) and lands on the chart; a Clinician without the import privilege sees the hint and no button; a Clinician sees the banner tag, the summary card and the read-only dashboard with its facility filter; the status bar neither takes focus nor closes on Escape; stale, offline, not retrieved, no remote history and unavailable-offline states; Refresh success and failure. Until both apps are pinned, it loads `packages/esm-liberia-remote-search-app/dist/` and `packages/esm-liberia-patient-chart-extension/dist/` into the page (build them first) |
| `MflSync.cy.ts` | MFL sync admin page (`/openmrs/spa/mfl-sync`, LE-323): status with no password field, test connection (ok and refused), dry run, Sync now with counts and run items, schedule save, a URL off the allowlist refused. Syncs from the MFL stub (`qa/api/mfl-stub/`), never the live MFL |
| `MflFacilitySwitcher.cy.ts` | Central facility switcher (LE-324), with `chooseLocation.locationTag = Health Facility` applied as an O3 temporary config: search by name and by MFL code, district and code shown, duplicate names told apart, retired facilities hidden, the session switched; without the setting the facility picker is unchanged |

`Visit`, `OPDConsultation` and `TBScreening` register a new patient in every `beforeEach`.

### Shared ANC enrolment setup

Use `enrolInAnc(patientUuid, dateEnrolled?)` from
[`cypress/support/anc-enrolment.ts`](cypress/support/anc-enrolment.ts) after authenticating
and registering a synthetic patient on the disposable demo stack. It resolves the active
`Antenatal Care` programme by exact name (no hard-coded UUID), creates an enrolment, and
reads it back to verify the patient, programme, date and active/non-voided status.
Missing or ambiguous programme metadata fails explicitly; the helper never creates metadata.

The optional date is a valid JavaScript `Date`; omitting it uses the time the helper executes.
Dates are normalized to seconds to match OpenMRS database precision:

```typescript
enrolInAnc(patientUuid);
enrolInAnc(patientUuid, new Date('2026-01-15T00:00:00.000Z'));
```

The helper yields the persisted enrolment, including its UUID for completion or cleanup.
It uses the current authenticated session without changing credentials or navigating.
It does not start a visit, select a form or automatically enrol patients in negative tests.
Call it explicitly in setup; starting a visit is not ANC programme enrolment.

ANC assessment visibility checks wait for a successful form-list response and check both
the returned forms and launcher links. Initial/Follow-up availability before and after
the initial save is checked in the existing contract/save scenarios, rather than repeating
clinical validation or saving another Initial in the same episode. Each clinical test
still uses a fresh synthetic patient and enrolment.

The lifecycle scenario in the same spec is temporarily `it.skip` (LE-610), explicitly
quarantined after [CI run 39599701038](https://github.com/IntelliSOFT-Consulting/liberia-emr/actions/runs/39599701038)
reported no second form-list request after REST-based enrolment and launcher reopening.
The ANC key-observations save scenario is also temporarily skipped (LE-610) after a
post-save launcher visibility failure; restore it after deployment to verify persistence
and the Initial-to-Follow-up transition. The other eight ANC scenarios remain enabled.
Green CI while these quarantines are present
does not verify lifecycle transitions or form-list refresh after enrolment changes.
After integration, revisit on a metadata-complete non-production instance with synthetic
patients: compare enrolment/completion through the Programs UI with REST fixture setup,
identify the expected cache invalidation, then remove `it.skip` and rerun the full lifecycle
without chart reload. Do not replace the refresh assertion with a test-only cache reset.

The quarantined scenario follows one synthetic patient through unenrolled,
enrolled, Initial saved, Follow-up available, completed, and re-enrolled states. It reopens
the Clinical forms launcher and checks each real backend response and visible links without
reloading or revisiting the chart. Enrolment/completion use REST with persisted read-back;
Initial is saved through the UI, then its synthetic encounter date is backdated through REST
and read back, because Encounter Date is hidden in the ANC form. The first visit/episode is
backdated and Initial is dated yesterday, before completion and today's re-enrolment.
Same-day re-enrolment remains outside
this scenario until episode attribution is agreed. Test enrolments and the patient are voided
afterwards. When re-enabled, missing ANC programme metadata fails the scenario explicitly.

The Labour and Delivery ANC pre-fill suite explicitly enrols its registered patient before
recording ANC Initial Visit. Other Labour and Delivery suites do not acquire an ANC
enrolment requirement; the pre-fill and edited-value persistence assertions stay unchanged.
ANC assessment tests void their synthetic enrolments and patients after each test; the
Labour/Delivery pre-fill suite does so after both shared-patient assertions have finished.

Family Planning clinical-decision-support setup verifies the counselled sections after
selecting For Commodities. Its existing bounded counselling-toggle workaround restores
that purpose if a re-render hides Method Record, before any clinical answers are entered.
Recovery is logged; it is not a substitute for testing the application's initial
conditional-section rendering.

The two `Mfl*` specs need the stack started with the MFL stub overlay and its material
([qa/api/README.md](../api/README.md#mfl-sync-mfl-mfl-stub)); they sync the stub's fixture in
`before()`. `CYPRESS_MFL_STUB_URL` (default `https://localhost:18443`) is where they switch stub
scenarios, and `CYPRESS_MFL_STUB_INTERNAL_URL` (default `https://mfl-stub:8443/mfl`) is the MFL
address the backend is given.

A suspended test uses `it.skip` with a comment saying why. Cypress reports it as pending,
and the job stays green, so read the `N passing, M pending` tail rather than the check
colour. No `CYPRESS_SKIP_*` variables are set in `ci.yml` at present. The live-backend registration test in `Registration.cy.ts` runs on every
CI run.

### Indicator reports

The app lists only the reports in `reportUuids` that the server has registered. On the demo
stack that is the EMR-Ops report today (`EmrOpsReportManager`, with its `indicators` data set
and CSV design; [docs/reporting/README.md](../../docs/reporting/README.md) §3.1), so the run
test runs it. The MOH indicator reports (LE-334) join the list without changing the spec.

## Running

```bash
cd qa/e2e
npm ci
CYPRESS_BASE_URL=https://localhost CYPRESS_USERNAME=admin CYPRESS_PASSWORD=Admin123 npm test
```

`npm run cy:open` opens the interactive runner instead.

| Setting | Source, in order | Notes |
| --- | --- | --- |
| Base URL | `CYPRESS_BASE_URL`, `BASE_URL`, `baseUrl` in `cypress.env.json`, then `http://localhost:8080` | Checked by `cypress.config.ts` before any spec runs |
| Host allowlist | `CYPRESS_BASE_URL_ALLOWLIST`, `BASE_URL_ALLOWLIST`, then `CYPRESS_BASE_URL_ALLOWLIST` / `baseUrlAllowlist` / `allowedBaseUrlHosts` in `cypress.env.json` | Comma-separated host names. Only `localhost`, `127.0.0.1` and `::1` pass without it |
| Credentials | `CYPRESS_USERNAME` / `CYPRESS_PASSWORD`, or `USERNAME` / `PASSWORD` in `cypress.env.json` | The run throws if either is missing |

`cypress.env.json` is gitignored and is for local development only. `admin`/`Admin123` is
the demo stack's training account ([demo-stack.md](../../docs/runbooks/demo-stack.md)).

## In CI

The `e2e` job in `ci.yml` runs on every CI run once `build-test` passes. It builds
`--demo` images with `build-distribution.sh` at `0.0.0-ci`, starts `db` and `backend` from
the facility compose files plus `docker-compose.demo.yml` with a throwaway self-signed
certificate, waits up to 30 minutes for `/openmrs/health/started`, then starts `frontend`
and `gateway` and waits up to 2 minutes for `https://localhost/openmrs/spa/`. Cypress runs
`npm test` with `CYPRESS_BASE_URL=https://localhost` and the demo credentials. Screenshots
and videos are uploaded as `cypress-artifacts` on failure; the stack is torn down with
`down -v` either way.

The stack also carries the MFL stub overlay (`qa/api/mfl-stub/docker-compose.mfl-stub.yml`), which adds a mail
relay that keeps every mail (`qa/api/mail-stub`):
the job runs the MFL API contract tests before Cypress. Cypress runs even when they fail.
Afterwards the job recreates the backend without MFL credentials and checks that the sync reports
itself unavailable ([qa/api/README.md](../api/README.md)).

`release.yml`'s `full-stack-tests` job has only a TODO `echo` for Cypress.

## Priority journeys — first go-live

Not yet covered by a spec, except parts of 1 (login, without choosing a location or logging
out) and 2 (registration, without asserting the MOH Health Record Number).

1. Log in, choose a facility location, log out.
2. Register a patient with an MOH Health Record Number.
3. Enrol the patient in Antenatal Care; confirm the programme and workflow state.
4. Record an ANC initial visit; confirm the encounter and observations persist.
5. Record serial partograph observations; confirm the chart plots them.
6. Record a delivery outcome and transition the ANC workflow to Delivered.
7. Record a postnatal visit.
8. Record a family planning method and a discontinuation.

## Offline

Facility instances are offline-first, so the offline path is a **primary** journey, not an
edge case: record clinical data with the network disconnected, reconnect, and confirm
nothing was lost. Test this by actually disconnecting the stack — a mocked offline mode
tests the mock.

## Rules

- No test writes to a production instance, ever. `cypress.config.ts` refuses any base URL
  host other than localhost unless it is allowlisted; never allowlist a production host.
- Tests run against the demo stack, whose data is synthetic by construction. Specs create
  patients there, so point them only at a stack you can throw away.
- A test that is flaky is deleted or fixed the week it is noticed. A suite people ignore is
  worse than no suite, because it also carries authority.
