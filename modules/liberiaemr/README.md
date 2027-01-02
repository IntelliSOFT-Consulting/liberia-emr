# Liberia EMR Module

## Description
This module provides backend APIs and services to support custom functionality for the Liberia EMR instance. It is designed to run on top of OpenMRS.

## Key Features

### Conditional Forms Visibility
The module introduces a generic rules-based architecture for conditionally displaying or hiding forms in the OpenMRS 3 frontend dashboard. It acts as the backend for the O3 `customFormsUrl` configuration property.

#### API Endpoint
**GET** `/ws/rest/v1/liberiaemr/forms`

**Parameters:**
| Parameter | Type | Required | Description |
|---|---|---|---|
| `patientUuid` | String | Yes | The UUID of the patient to evaluate form visibility against. |

#### Rules Framework
The endpoint fetches all published forms and evaluates them against an extensible list of `FormVisibilityRule` components. For example, the `FormsGenderRule` checks the patient's registered sex/gender and completely hides all female-only forms (such as ANC, PNC, and Labor & Delivery forms) if the patient is male.

#### ANC form configuration

The MCH content package supplies `liberiaemr.forms.programEpisodeRules` in
[`gp-forms.xml`](../../content-packages/content-liberia-mch/configuration/backend_configuration/globalproperties/gp-forms.xml).
Its JSON array contains a `program` UUID, an `initialForms` UUID array and a
`followUpForms` UUID array for each configured programme. The ANC entry uses the
existing `${var.program.anc.uuid}`, `${var.form.anc-initial.uuid}` and
`${var.form.anc-followup.uuid}` variables, resolved when content is built.
The Nutrition Treatment programme has a second entry. A user without *Get Patient Programs* is not
offered the forms of either programme. An entry may also name a `privilege`: its forms are then offered
only to a user who holds it. Nutrition Treatment names *Edit Patient Programs*, because saving those
forms changes the enrolment.
Gender restrictions remain separately configured by `liberiaemr.forms.femaleOnlyUuids`;
episode eligibility does not grant module access or remove gender restrictions.

Browser tests require the deployed episode-rule configuration, ANC programme and
its terminology dependencies, and published ANC Initial/Follow-up forms. Starting a
visit alone is not enrolment. See the [E2E prerequisites and lifecycle coverage](../../qa/e2e/README.md#shared-anc-enrolment-setup).

#### ANC episode lookup tests

`ProgramEpisodeFormRuleLookupTest` exercises the unmodified rule methods through real
OpenMRS services and Hibernate queries against the transactional in-memory test database.
It creates isolated programme/form metadata; it needs neither the local demo stack nor
an OCL export. The existing `ProgramEpisodeFormRuleTest` separately covers the visibility
truth table and configuration parsing, without duplicating those checks here.

Coverage includes active/completed/voided enrolments, latest uncompleted selection,
previous-episode encounters, the midnight boundary, voided encounters, patient/type
isolation and earlier form versions sharing the initial encounter type.

Controller-level regression cases in the same suite verify that active ANC enrolment
does not override gender restrictions or module-access filtering, OPD/Labour/Partograph
forms do not acquire an ANC enrolment requirement, and completed-episode encounter
records remain readable and unchanged when Initial disappears from the launcher.
These exercise the actual registered visibility rules and controller, not HTTP/browser
rendering. Run alongside `FormsGenderRuleTest`, `ModuleAccessPolicyTest`,
`ModuleAccessGuardTest`, `ModuleAccessLifecycleTest`, `FormWorkflowSupportTest` and
`ClinicalJsonTest` for the existing access/filtering regression checks.

The existing Labour/Delivery browser assertions (including ANC pre-fill, edited-value
persistence and Partograph prerequisites) remain in `qa/e2e/cypress/e2e/LabourDelivery.cy.ts`;
there is no standalone Partograph E2E spec on this branch. Backend launcher checks do
not verify Partograph monitoring or clinical UI behaviour. The browser regression run is
deferred to the PR environment with complete MCH metadata.

Tests prefixed `currentBehavior` characterize unresolved policy, not clinical acceptance:
an earlier encounter on the same day currently counts after re-enrolment, the latest
uncompleted enrolment wins, and legacy future-dated records can influence the lookup.
OpenMRS save services reject new future-dated enrolments and encounters; separate tests
verify that rejection. Legacy future-date fixtures deliberately bypass save validation
through Hibernate. Revisit the characterization expectations once episode/date policy is
agreed rather than treating a green test as approval of those semantics.

Run both suites from the repository root with JDK 17:

```bash
mvn -f modules/liberiaemr/pom.xml \
  -Dtest=ProgramEpisodeFormRuleTest,ProgramEpisodeFormRuleLookupTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

### Open referrals
**GET** `/ws/rest/v1/liberiaemr/openreferrals`

One row for each open referral at this facility
([referral.md](../../docs/metadata-specs/referral.md) section 3), read from the live tables.

| Parameter | Meaning |
|---|---|
| `sort` | `daysOpen` (default) or `urgency`. Equal urgency is ordered longest open first |
| `direction` | `desc` (default: longest open, or emergency, first) or `asc` |
| `startIndex`, `limit` | The page. `limit` is 20 by default and at most 100 |

The answer holds `available`, `totalCount`, `startIndex`, `limit` and `results[]`: `encounterUuid`,
`patientUuid`, `name`, `identifier`, `deceased`, `referralDate`, `daysOpen`, `urgency` (`EMERGENCY`,
`ROUTINE` or null) and `destination`. No clinical text is sent.

- `403`: the caller could not open a referral in the chart.
- `503`: `liberiaemr.facility.locationUuid` is not set or names no location. The indicator reports use the
  same setting.
- At central: `available: false` and nothing else.

### Overdue antenatal contacts
**GET** `/ws/rest/v1/liberiaemr/overdueantenatal`

One row for each woman at this facility whose next antenatal contact is overdue
([antenatal-followup.md](../../docs/metadata-specs/antenatal-followup.md) section 2), read from the live tables.

| Parameter | Meaning |
|---|---|
| `direction` | `desc` (default: longest overdue first) or `asc` |
| `startIndex`, `limit` | The page. `limit` is 20 by default and at most 100 |

The answer holds `available`, `totalCount`, `withoutDate` (open pregnancies with no return date), `attemptForm`
(`uuid` and `name`, or null when the form is not on this server), `startIndex`, `limit` and `results[]`:
`patientUuid`, `name`, `identifier`, `phone` (null without `Get People`), `dueDate`, `daysOverdue`,
`lastContactDate`, `attempts` and `lastAttempt` (`date`, `method`, `reached`, `result`). No clinical text is sent.

`403`, `503` and central: as for the open referrals. `403` means that the caller could not open the antenatal
contacts or the follow-up attempts in the chart.

### Appointment reminders

`ReminderDecisions` says whether one client may be reminded of one appointment, and why not. `ReminderText`
writes the message. `ReminderAnswerHistory` keeps the earlier answer when the answer on the registration form
is changed, and `ReminderAnswerMerge` keeps the cautious one when records are merged. `ReminderSender`, called by a scheduled
task, sends the reminders of a facility server through the SMS gateway. It is off by default. Rules, settings and counts:
[appointments.md](../../docs/metadata-specs/appointments.md), section 5.

`AppointmentCleanup`, called by a scheduled task on every server, cancels future appointments after a death or the end of a
pregnancy, and restores them when that record is voided (section 3.1). `ReminderOutcomes` reads the records for both.

### End of day takings
**GET** `/ws/rest/v1/liberiaemr/takings` and `/ws/rest/v1/liberiaemr/takings/export` (CSV)

The payments of one day, read from the billing module's tables
([billing.md](../../docs/metadata-specs/billing.md#end-of-day)). Nothing is stored.

| Parameter | Meaning |
|---|---|
| `date` | `yyyy-MM-dd` on the server's clock. Today by default. A later day is `400` |
| `cashier` | The UUID of one cashier's user. Without it, all that the caller may read |

The answer holds `available`, `date`, `today`, `readAt`, `scope` (`own` or `all`), `mayCancel`, `facility`, `currency`,
`cashier`, `cashiers[]`, `total`, `groups[]` (cash point, cashier and mode), `byMode[]`, `byCashier[]`,
`payments[]`, `voided[]` and `refunds[]` with their totals. A voided payment has `voidedAt`, `voidedBy` and
`voidReason`. No client is named.

To cancel a payment, the page calls the billing module:
`DELETE /ws/rest/v1/billing/bill/{bill}/payment/{uuid}?reason=...`. It needs `Cancel Cashier Payments` and a reason
([module-access-enforcement.md](../../docs/security/module-access-enforcement.md#saved-payments)).

- `403`: the caller does not take payments, or asked for another cashier without `View All Cashier Takings`.
- At central: `available: false`, and `404` for the file. Bills are not sent there.

### Medication chart
The prescriptions of an admitted client and the doses recorded on the ward
([medication-chart.md](../../docs/metadata-specs/medication-chart.md)).

| Request to `/ws/rest/v1/liberiaemr/medicationchart/{patient}` | Does |
|---|---|
| **GET** | `now`, `utcOffset` in minutes, `admitted`, `admittedSince`, `leftAt`, `mayRecord`, `medicines[]`, `doses[]` since the admission, `reasons[]`, `routes[]`, `allergies` |
| **POST** `/dose` | Records one: `order`, `time` (ISO 8601 with its offset), `given`, then `amount` or `amountText` and `route`, or `reason` and `reasonText`. `seen[]`: the records of this medicine on the screen. `confirmed[]`: those the user confirmed |
| **POST** `/dose/{uuid}/correction` | The same with `why`, or `{"remove": true, "why": "..."}` |

A refusal has `error` and `code`: `400 INVALID`, `403 FORBIDDEN`, `404 UNKNOWN`, `409 CLOSED` (the prescription, the stay or the
record does not allow it) and `409 EARLIER`, with the records to confirm in `earlier[]`.

### Imaging
Requests for an X-ray or an ultrasound, and the reports ([radiology.md](../../docs/metadata-specs/radiology.md)).

| Request to `/ws/rest/v1/liberiaemr/imaging` | Does |
|---|---|
| **GET** `/open` | The work list: `available`, `results[]`, all of them, emergencies first and then the oldest |
| **GET** `/patient/{patient}` | `now`, `mayRequest`, `mayReport`, `hasVisit`, `asksPregnancy`, the answers to choose from, and `requests[]` with `result` and `earlier[]` |
| **POST** `/patient/{patient}/request` | `examination`, `question`, `urgency`, and `side` and `pregnancy` where they belong |
| **POST** `/patient/{patient}/request/{uuid}/result` | `outcome` (`DONE`, `NOT_DONE`, `CANCELLED`), `seen` (the uuid of the result on the page, or null), `why` for a change. `DONE`: `time`, `filmPlace`, and the report as `findings`, `conclusion`, `limits`, `reporter`, `reportedAt`. Otherwise `reason` |

A refusal has `error` and `code`, as for the medication chart, without `EARLIER`.

### National Sync Status
Backs the national sync status page (`packages/esm-liberia-sync-status-app`): which
facilities are sending, and what is waiting at central.

**GET** `/ws/rest/v1/liberiaemr/syncstatus`

Needs an authenticated session **and** the `View Sync Status` privilege (declared in
`content-common` `privileges-common.csv`); otherwise `403`. Unlike the password-reset
endpoints, it is under `/ws/rest` so the REST authentication filter applies.

It does not read central's sync database — dbsync records no sender on a queued or failed
record. It asks central's Prometheus instead, reusing what monitoring already scrapes from
the broker, the receiver and the certificate exporter. A facility is `silent` on the same
condition as the `SyncFacilitySilent` alert in `distribution/monitoring/rules-central.yml`
(nothing routed for three days, once there were three days to be quiet in), minus the
alert's `label_replace` and its one-hour `for:` hold.

| Variable | Meaning |
|---|---|
| `LIBERIAEMR_SYNC_MONITORING_URL` | Prometheus base URL. Both compose files default it to `http://prometheus:9090`; empty turns the feature off. Falls back to the `liberiaemr.sync.monitoringUrl` global property. |
| `LIBERIAEMR_INSTANCE_ROLE` | `facility` answers with the facility view below instead of the national one. Set by each compose file. |

The response is never an error for a monitoring failure: `enabled: false` when no address is
set, `available: false` when monitoring cannot be reached (4-second timeout), otherwise
`facilities[]` (`code`, `recordsReceived`, `receivedLastDay`, `silent`, `certificateExpires`),
`central` (`recordsWaiting`, `recordsRetrying`, `conflicts`, `deadLetters`, `receiverUp`,
`brokerUp`) and the firing `alerts`.

At a facility the answer keeps `enabled: false`, since there is no national view, and adds a
`facility` section read from the facility's own Prometheus: `senderRunning`,
`databaseReachable`, `connectedToCentral` (the sender's own broker check, through the capture
exporter), `recordsWaiting` (captured, not yet sent), `recordsRetrying`, `initialLoad`,
`lastCaptured` and `captureStalledSeconds`, with the firing facility `alerts`. A value the
sender is not reporting, because it is stopped, is `null` rather than 0. Without the `sync`
profile the facility's Prometheus does not exist, its name does not resolve, and the answer
is just `enabled: false`; if it exists but does not answer, `available: false`.
### Health
**GET** `/ws/liberiaemr/health`

Tells the module check ([distribution/monitoring](../../distribution/monitoring/README.md#module-check)) that this
module is started and that every one of its filters, and `RestAddresses`, ran on this request: `200 {"status":"UP"}`, otherwise
`503 {"status":"DOWN"}`. It says nothing more, needs no account and reads nothing from the database. It is for
callers on the server's own network: a request that came through the gateway gets `404`.

A filter added to `config.xml` also goes into `FilterMarks`, and marks the request first thing in its `doFilter`.
`FilterOrderTest` fails when one of the two is missing.
### A password that must be changed
An administrator marks an account with the OpenMRS user property `forcePassword` ("Force Password Change" on the
user page). A user who must change the password is asked to at sign-in. The login app shows the page for it
([its README](../../packages/esm-liberia-login-app/README.md#a-password-that-must-be-changed)).

With the global property `liberiaemr.passwordChange.enforced` set to `true`, the web services wait for the new
password: `PasswordChangeFilter` answers `403` with the code `liberiaemr.passwordChangeRequired` to everything but
the session, signing out and `POST /ws/rest/v1/password`. This holds for a session and for a request that brings its
own user name and password, so do not mark an account that a service uses.

The national content package sets it to `true` (`gp-security.xml`). In the module alone it is `false`: the server then refuses nothing, but the login app asks marked users all the same,
and a refused password gets a clear reason for everybody. It needs a pinned login app that has the page: an older one shows such a user the location page without
locations.

- A mark that is set while the user is signed in counts from the next sign-in, so that it does not interrupt work that is
  under way. The session remembers that the user signed in without it.
- It ends when the user changes the password with the old one, or chooses another one through the reset link. A password
  that an administrator sets for somebody else leaves it as it is.
- Saving one's own account does not change it.
- The reason why a password is refused comes back as a REST error, `400` with the code `liberiaemr.passwordRefused`.

The way back for an administrator is in the
[deployment runbook](../../docs/runbooks/deploy.md#passwords-that-must-be-changed).

#### The age of a password, and the last passwords
With `liberiaemr.password.expiryDays` above `0`, a password that is older must be changed at the next sign-in, just as if
the account were marked. Nothing is stored on the account. `GET /ws/rest/v1/session` tells the login app:

- `passwordTooOld: true`, together with `forcePassword` in the user properties, so an older login app asks as well;
- `passwordDaysLeft`, from `liberiaemr.password.noticeDays` before the end.

Where the legacy pages are on, they lead to their own page for a new password.

With `liberiaemr.password.history` above `0`, that many last passwords are refused, the present one included, wherever
`UserService` is given a password. The reason comes back as for any refused password; the reset link answers in the same form
and can still be used. The comparison comes after OpenMRS has accepted the change, so a wrong old password is answered as
before.

`PasswordAge` keeps the hashes that OpenMRS made in `liberiaemr_password`, no more of them than the setting says, and only
while one of the two settings is on. A password that was put into the database by hand is noted at the next sign-in, and
counted from then. Both settings are `0` in the module alone; the national content package sets 90 days and 3.

Passwords that would end together get days of their own instead: those from before the limit, those that a shorter limit
would end, and those that ended while the server was off or its clock was wrong (`PasswordAge.settle`,
`liberiaemr_password_state`). A fault in these tables is logged as an error; see the
[runbook](../../docs/runbooks/deploy.md#password-age).

`GET /ws/rest/v1/liberiaemr/passwordaccounts` lists every account that can sign in, with the age of its password and whether it
is in `liberiaemr.password.serviceAccounts`. It needs Edit User Passwords. What to do with it is in the
[deployment runbook](../../docs/runbooks/deploy.md#password-age).

#### A code after the password
Off unless `liberiaemr.secondStep.enabled` is `true` (LE-712). How to run it is in the
[runbook](../../docs/runbooks/second-step.md).

**What comes from the OpenMRS authentication module** (2.6.0) is the place where a sign-in can be checked, the secrets, the QR
code and the comparison of a code. `SecondStepFilter` names our `SecondStepScheme` in its setting `authentication.scheme`
while the second step is on. Our scheme asks only a user who signs in and has set it up, at whatever address. The classes are looked up by name
(`SecondStepCodes`), so our module starts without it, and is also built for OpenMRS 2.6.9, which the authentication module
does not support. Without it nobody can set up a second step. If it is missing while the setting is on, or the setting cannot be read, sign-ins are answered
with `503` (`RequestUserContext.authenticate`, which every sign-in goes through); pages and addresses without a sign-in go on.

**Signing in.** `GET /ws/rest/v1/session` with the password alone answers `authenticated: false` and
`secondStep: {outcome: "required", serverTime}`. The same request with the header `X-Totp-Code` signs in. The header takes a code
or a recovery code. Nothing is kept between the two requests. The other outcomes are `wrong`, `late` (right within ten minutes, so a clock is
wrong or the code is old; it is not taken later either), `used`, `locked` (with `minutes`) and `unavailable` (no readable key). REST and FHIR requests with a user name
and password follow the same rule.

| `/ws/rest/v1/liberiaemr/secondstep` | |
| --- | --- |
| `GET` | one's own: `available`, `enrolled`, `recoveryCodesLeft` |
| `POST /start` | a new secret as a key and a QR code, for 15 minutes. `{password}` for the first one, and the fifth wrong password ends the session; `{code}` when one is set up already |
| `POST /confirm` `{code}` | sets it up, and answers with ten recovery codes. `expired` when another phone was set up or taken away since the start |
| `POST /recoverycodes` `{code}` | ten new ones; the earlier ones end |
| `DELETE /{user uuid}` | takes it away from somebody else. Needs Edit Users and every privilege of that account. Writes `SecondStepReset` to the audit log first |

**Roles that must have it.** `liberiaemr.secondStep.roles` names them; empty as shipped. Such a user reads `required: true` in
`secondStep` of the session. `SecondStepFilter` answers `403` with the code `liberiaemr.secondStepRequired` to everything but what
[a password that must be changed](#a-password-that-must-be-changed) leaves open and the first three rows above, and leads the legacy
pages to the page of the login app. It counts from the next sign-in. The accounts in `liberiaemr.password.serviceAccounts` are left out, and
so is everybody while the second step cannot be set up on the server.

**Key.** `LIBERIAEMR_SECOND_STEP_KEY`, or the path in `LIBERIAEMR_SECOND_STEP_KEY_FILE`: 16 or 32 bytes in Base64. The secret
of each user is encrypted with it (AES-GCM) and bound to that user. `SecondStep` writes its two tables past Hibernate, so the audit log does
not see them.

#### A colon in a password
The REST and FHIR modules (3.5.0 and 4.2.0) read the user name and the password of a sign-in from one text that a colon
divides, and split it at every colon. A password with a colon was therefore saved, but could not sign in. `PasswordCharacters`
refuses it wherever `UserService` is given a new password: one's own, an administrator's for somebody else, a new user, and
the reset links. A password that is already stored is left alone.

All other characters can be used: accents, other alphabets, emoji and spaces at either end. The two modules read UTF-8, so
a client has to send UTF-8. The login app does.

### Sensitive values (trial)
Hides the values that content lists as sensitive in REST and FHIR responses, until a permitted user shows them.
Off by default. The design, what it covers and its limits are in
[ADR 0016](../../docs/adr/0016-sensitive-values.md); the content side is in the national
[`globalproperties/README.md`](../../content-packages/content-liberia-national/configuration/backend_configuration/globalproperties/README.md).

| Request to `/ws/rest/v1/liberiaemr/sensitivevalues` | Does |
|---|---|
| **GET** `?patient={uuid}` | `enabled`, and when on: `permitted`, `minutes`, `secondsLeft`, `problem` when the rules cannot be used, and `warnings` for a user with Manage Global Properties |
| **POST** `{"patient": uuid}` | Shows this patient's values in this session; `201`, `403` without View Sensitive Values, `503` when it cannot be audited |
| **DELETE** | Hides them again |

`SensitiveValueFilter` stays outside the filters below it in `config.xml`. A resource that holds definitions and no
patient's values is named in its `NOT_COVERED` list; anything else under `/ws/rest` is covered.
### Identity review queue
Backs the `Possible matches` page (`packages/esm-liberia-sync-status-app`, ADR 0005 band 2):
pairs of records at central that the National ID rule could not settle, decided by a person.
Central only; a facility answers `enabled: false`.

| Request | Does |
|---|---|
| **GET** `/ws/rest/v1/liberiaemr/identity/reviews` | Open reviews, oldest first (up to 200, with the `total`), and decisions of the last 30 days |
| **GET** `/ws/rest/v1/liberiaemr/identity/reviews/{id}` | One review with both records: name, sex, date of birth, National ID, identifiers, facility, CPI code |
| **POST** `/ws/rest/v1/liberiaemr/identity/reviews/{id}/decision` | `{"decision": "SAME_PERSON" or "DIFFERENT_PEOPLE", "reason": "..."}`; `201` with the review, `400` without a reason, `409` when decided already |

Every call needs the `Review Identity Matches` privilege, held by no role until the MOH names
the queue's owner. Same person aliases the record under review's person to the other's; different
people on linked records separates the record under review, its aliases moving to its primary.
No CPI is deleted or minted, and every change is a `cpi_event` with the reviewer's user id.

### MOH Master Facility List sync
Caches the MOH Master Facility List (a DHIS2 instance) as OpenMRS locations: counties,
districts and facilities, matched on the `MFL UID` location attribute. The design is
[ADR 0009](../../docs/adr/0009-mfl-facility-locations.md); the REST contract is
[`docs/architecture/mfl-sync-api.md`](../../docs/architecture/mfl-sync-api.md), served
under `/ws/rest/v1/liberiaemr/mfl`. Reads need `View MFL Sync` and changes `Manage MFL Sync`,
both from `content-liberia-national`, which also creates the location attribute types the
sync writes.

The task `LiberiaEMR MFL Sync` pulls the whole MFL daily at `liberiaemr.mfl.schedule.time`
(default `02:00`, Africa/Monrovia), while `liberiaemr.mfl.enabled` is true. Every run is
recorded, with its per-location changes, in `liberiaemr_mfl_sync_run` and
`liberiaemr_mfl_sync_run_item`.

| Variable | Meaning |
|---|---|
| `LIBERIAEMR_MFL_USERNAME` | The MFL account. Unset, or without a password, means the sync is unavailable on this instance. |
| `LIBERIAEMR_MFL_PASSWORD_FILE` | A path read verbatim for the password; preferred. |
| `LIBERIAEMR_MFL_PASSWORD` | The password, when no file is used. |
| `LIBERIAEMR_MFL_ALLOWED_HOSTS` | Comma-separated hosts the credentials may be sent to; default `dhis2.moh.gov.lr`. `liberiaemr.mfl.url` is editable over REST, so this list is checked when it is saved and before every request. |

There is no global property for the credentials or the allowed hosts: global properties are
readable over REST.

### SMS gateway
Sends one SMS through the provider that `liberiaemr.sms.provider` names. Off by default; the
appointment reminders use it. The decision is [ADR 0017](../../docs/adr/0017-sms-gateway.md); settings, accounts and the REST
addresses are in the [runbook](../../docs/runbooks/sms-gateway.md).

A job calls one method, outside a long transaction:

```java
SmsResult result = Context.getRegisteredComponent("liberiaemr.SmsGatewayService", SmsGatewayService.class)
        .send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, key, phoneNumber, text, consent));
```

- `key` names this one message for ever, for example the appointment's uuid and the date it reminds of. At most one
  message is sent for a key.
- `consent` is `SmsConsent.given()` only when the caller has checked it for this message, now. Anything else, or null,
  sends nothing.
- `TRY_LATER`, and `NOT_SENT` with a `getNextAttempt()`, mean: offer the same key again from that time, with consent
  checked again. Every other status is final, except `NOT_SENT` once its reason is gone.

An adapter implements `SmsProvider` and is listed in `SmsProviders`. It answers `UNKNOWN` whenever the message may have
gone out.

### Audit log viewer
Backs the ICT Unit's audit log page (MOH ICT SOP control B3, `docs/runbooks/audit-log.md`):
a read-only view of `auditlog_audit_log`, the table the auditlog module writes (control C1).
Every call needs **Get Audit Logs**, the auditlog module's own privilege, which the national
`ICT Auditor` role holds; otherwise `403`. Nothing here writes.

| Call | Returns |
|---|---|
| `GET /ws/rest/v1/liberiaemr/auditlog` | One page, newest first: `{totalCount, startIndex, limit, results[]}` |
| `GET /ws/rest/v1/liberiaemr/auditlog/{uuid}` | One entry with its values and child entries; `404` if unknown |
| `GET /ws/rest/v1/liberiaemr/auditlog/types` | `{results: [{type, name}]}`, the audited classes, for the type filter |
| `GET /ws/rest/v1/liberiaemr/auditlog/export` | The same filters as CSV, streamed, newest first |

Filters, all optional, the same on the list and the export:

| Parameter | Meaning |
|---|---|
| `from`, `to` | `yyyy-MM-dd` (a whole day, `to` inclusive) or `yyyy-MM-ddTHH:mm:ss`, server time |
| `user` | The user who made the change: username, system ID or user UUID |
| `type` | A class name (`org.openmrs.Location`) or its simple name (`Location`) |
| `action` | `CREATED`, `UPDATED`, `DELETED`, or several comma-separated |
| `topLevelOnly` | `true` leaves out child entries (a person's name, saved with the person) |
| `startIndex`, `limit` | Paging for the list: `limit` 1 to 200, default 50 |

A list entry is `{uuid, dateCreated, action, type, typeName, identifier, user: {uuid,
username, systemId} | null, parentUuid, hasValues, childCount}`. The detail adds `changes`
(`[{property, previous, current, redacted}]`) to an update, `lastState` (`[{property,
value, redacted}]`) to a delete when `auditlog.storeLastStateOfDeletedItems` is on, and
`children`, each with its own values. A create records no values.

The export's `limit` defaults to and is capped at 50,000 rows. `X-Total-Count` says how many
matched, `X-Row-Cap` the cap applied, and `X-Truncated` whether the file stops short.

**Without the auditlog module** this module still starts: config.xml is only *aware of*
auditlog. Every call then answers `503`, after the privilege check (a non-superuser cannot
hold a privilege the absent module has not created, so still gets `403`).

**Credential material is never returned**, whatever `auditlog.exceptions` says. Rows of
`LoginCredential` (password hashes and salts) and of this module's `PasswordResetToken` are
left out of every list, count, detail and export. A property whose name ends in a secret
word (`password`, `salt`, `token`, `apiKey`, …) shows `[redacted]`, and so does every value
of a global property named like one (`liberiaemr.email.password`); password *policy* global
properties such as `security.passwordMinimumLength` stay readable.

It reads the table through JDBC with bound parameters, not the auditlog module's
`AuditLogService`, which has no user filter or count, and which this module could not link
against without requiring auditlog. Liquibase adds three indexes to the table (date, type,
parent entry), skipped and retried on each start until the table exists.

### Opened records
Who opened a client's record (LE-717, [ADR 0018](../../docs/adr/0018-opened-records.md)). `ViewLogFilter` notes each
answer that REST, FHIR or an older page gives to a signed-in user, and `ViewLogWriter` writes the lines on a thread of its
own to `liberiaemr_view_log`: one for each user, client and sitting, and one for each record whose encounter type has a
view privilege.

**POST** `/ws/rest/v1/liberiaemr/viewlog/search` needs **Get Audit Logs**, otherwise `403`. All of the body is optional:
`{client, user, from, to, startIndex, limit}`, with `client` a UUID or a whole identifier, also one of before a merge; the lines of merged records are included. It answers
`{startIndex, limit, hasMore, writing, results[]}`, newest first. A line is `{uuid, user, patientUuid, encounterUuid, record,
module, roles, location, facility, ways[], answers, first, last}`. A line with an encounter is given only to a caller who
holds the view privilege of its type. There is no total, and nothing tells that a line was left out. Each call is written to
the audit log first; if that fails the answer is `503`. There is no address that changes or removes a line.

| Setting | Default | |
|---|---|---|
| `liberiaemr.viewLog.sittingMinutes` | `15` | Minutes without an opening that end a sitting; 240 at most |
| `liberiaemr.viewLog.retentionDays` | empty | Lines older than this are removed once a day; empty, or less than 90, removes none |

### Password Reset Flow
The module introduces a secure, automated password reset flow for users. It integrates with an external SMTP server (e.g., Gmail) to send time-limited password reset tokens to registered users.

#### Configuration
The relay is **deployment state, not content**. It is configured from the environment —
`distribution/env/facility.env` (gitignored; copy `facility.env.example`), passed through to
the backend by `distribution/compose/facility/docker-compose.yml`:

| Variable | Meaning |
|---|---|
| `LIBERIAEMR_SMTP_HOST` | SMTP server host. Unset means no reset mail is delivered. |
| `LIBERIAEMR_SMTP_PORT` | SMTP port. `587` uses STARTTLS, `465` uses SSL. |
| `LIBERIAEMR_SMTP_USER` | SMTP username. Leave empty for an unauthenticated local relay. |
| `LIBERIAEMR_SMTP_PASSWORD_FILE` | **Preferred.** Path to a file read verbatim, so no character of the secret is interpreted by a substitution tool. Same shape as the alert webhook's `url_file`. |
| `LIBERIAEMR_SMTP_PASSWORD` | Simpler fallback for a dev box. |
| `LIBERIAEMR_SMTP_FROM` | The "From" address shown to the recipient. |
| `LIBERIAEMR_FRONTEND_URL` | Base URL of the SPA the reset link points at. No trailing slash (one is stripped anyway). |

Each falls back to a global property of the same name (`liberiaemr.email.host`, …) when its
variable is unset, which is there for a developer changing a value on a running instance.
`liberiaemr.passwordReset.tokenExpiryHours` (default `2`) is a global property only.

**The SMTP password is never seeded from versioned content.** An earlier revision shipped
`globalproperties-email.xml` carrying the literal `YOUR_APP_PASSWORD` into the database via
Initializer. That made a versioned file the obvious place to "fix" a broken relay — leaking a
live credential into git history the first time anyone did — and, because Initializer
reapplies its files on every boot, it would also have overwritten a real password at each
restart. The file is gone; do not reintroduce one.

#### How a user is matched

By the **core `users.email` column**, via `UserService.getUserByUsernameOrEmail`. Set it on
the user in the admin UI; an account with no email cannot be reset through this flow.

That method matches either username *or* email, so the module re-checks the returned user's
`getEmail()` against the requested address: posting a bare username finds nothing, and cannot
be used to discover that the username exists. Retired users are never matched.

Earlier revisions matched an `Email` **Person Attribute** instead. No such attribute type
exists in this distribution's content, so that lookup matched nobody — the flow was a no-op
for every real user. Do not reintroduce it without also shipping the attribute type.

#### REST Endpoints
The module exposes the following endpoints (bypassing standard OpenMRS REST authentication, but protecting against enumeration/abuse):

1. **Request Password Reset Link**
   - **URL:** `POST /ws/liberiaemr/passwordReset/request`
   - **Payload:** `{"email": "user@example.com"}`
   - **Response:** `200 OK` (Always returns success to prevent enumeration if payload is valid).
2. **Confirm Password Reset**
   - **URL:** `POST /ws/liberiaemr/passwordReset/confirm`
   - **Payload:** `{"token": "uuid-token", "newPassword": "NewStrongPassword1!"}`
   - **Response:** `200 OK` on success, or `400 Bad Request` if token is invalid/expired or if the password fails complexity rules. A colon in the password is refused with its reason, before the token is looked at.

#### Security Considerations
The password reset implementation adheres strictly to security best practices:

1. **User Enumeration Prevention:** 
   If a password reset is requested for an email address that does not exist in the database, the API will silently log the attempt and return a successful `200 OK` response to the frontend. This ensures that malicious actors cannot use the password reset endpoint to enumerate or guess which email addresses are registered in the system. The frontend will uniformly state: *"If an account exists with that email, a reset link has been sent."*
2. **Anonymous Access & Privilege Escalation:**
   The password reset API endpoints (`/ws/liberiaemr/passwordReset/*`) are exposed to anonymous users. To securely query the database and update passwords without a logged-in session, the `LiberiaEMRServiceImpl` briefly elevates privileges using `Context.addProxyPrivilege()`:
   - Requesting a link requires `Get Users` and `Get Global Properties`.
   - Confirming a reset requires `Edit Users`, `Edit User Passwords`, and `Get Global Properties` (needed to validate OpenMRS password complexity regex rules).
   All elevated privileges are strictly removed in `finally` blocks to prevent privilege leaking.
3. **Audit Logging — and what is deliberately NOT logged:**
   Password reset attempts (successful, failed, or "email not found") carry an `AUDIT:` prefix in the OpenMRS logs, for monitoring and compliance.

   **The raw token is never written to a log.** It is a bearer secret: whoever holds it can set that account's password until it expires, with no access to the mailbox it was sent to. Audit logs are retained for at least three months under the MOH ICT SOP and are shipped to the SIEM, so a token written there would outlive the token itself in a store readable by far more people than the victim's inbox — anyone with log or SIEM read access could replay a still-valid one against `/confirm` and take the account over. The three audit lines of a confirmation instead carry a truncated SHA-256 **fingerprint**, which correlates them to one attempt and cannot be presented to the endpoint.

   For the same reason `/confirm` returns a fixed message on every failure rather than the exception text, so an anonymous caller cannot tell "no such token" from "expired" from a persistence-layer stack trace.
4. **Token Invalidation:**
   Reset tokens are stored in the database and are strictly single-use. They are voided immediately upon a successful password change, or if a user requests a new token, voiding all previous pending tokens for that user.

## Building from source

Java 8 target, Maven 3.x. `mvn clean package` in this directory produces
`omod/target/liberiaemr-<version>.omod`. CI builds and tests it in its own `backend-module`
job, and again in `.github/workflows/modules.yml`.

## Versions and publishing

On `main` the pom carries the next `x.y.z-SNAPSHOT` (`release:prepare` sets it after each release) — the **development stream**. Three things consume it, and
they take three different versions on purpose:

| Where | Version | When |
|---|---|---|
| Repsy, snapshot | the pom's `-SNAPSHOT`, e.g. `1.0.1-SNAPSHOT` | every merge to `main` that touches `modules/**`, re-deployed over itself |
| Repsy, release | the tag, e.g. `1.2.0` | a pushed `liberiaemr-x.y.z` tag; the pom already carries the version |
| The backend image | the distribution version being built | every image build; `distribution/backend/Dockerfile` stamps it |

The image stamp is what keeps a release image from shipping a `-SNAPSHOT` omod, which
IMPLEMENTATION.md §6/§11 forbids — and it makes the omod traceable to the distribution
release that carries it. `build-distribution.sh` refuses a SNAPSHOT or `latest` `--version`,
so a release build always has a concrete one to stamp with. A bare `docker build` with no
`--build-arg` keeps the pom's own version, which is right for a local experiment.

Publishing goes to <https://repsy.io/intellisoftdev/liberiaemr> (Maven endpoint
`https://repo.repsy.io/mvn/intellisoftdev/liberiaemr`). It needs `REPSY_USERNAME` and
`REPSY_PASSWORD` in the `repsy-publish` GitHub environment. Publishing is deliberately kept
out of `ci.yml`: that workflow carries the required **CI gate** status check, and a publish
that fails on a credential or a registry outage must never be able to block a PR merge.

Each publish uploads the module under `org.openmrs.module:liberiaemr-omod` **twice**, as a
`.jar` and as a `.omod`. They are the same archive; which one a consumer wants depends on how
it pins:

| Pinned as | Resolves | Example |
|---|---|---|
| `omod.liberiaemr=<version>` | the `.jar`, which the OpenMRS SDK renames to `.omod` | the ecosystem default — what most of `distro.properties` uses |
| `omod.liberiaemr.type=omod` | the `.omod` directly | the `serialization.xstream` pin in `distro.properties` |

Only the `.jar` is a normal Maven artifact. `maven-openmrs-plugin` writes the `.omod` as a
side file in `target/` and never attaches it, so `deploy` would ship the jar alone;
`omod/pom.xml` attaches it explicitly with `build-helper-maven-plugin`. Nothing else in the
build depends on that attachment, so a reordered plugin or a changed `finalName` would
quietly go back to publishing one artifact — hence the `Check the .omod was published` step
in `modules.yml`, which fails the publish if no `.omod` was uploaded.

### Cutting a release

The module has its own version line and its own tags. A distribution release does **not**
publish it, and it does not need one:

```bash
./scripts/release/prepare-module.sh 1.1.0
```

That runs `mvn release:prepare` locally — version commits plus a `liberiaemr-1.1.0` tag,
none of it pushed. Open a PR for the commits, **merge it with a merge commit — not a squash,
and not a rebase**, then push the tag; the tag push is what publishes to Repsy.

Squashing or rebasing would rewrite the commit the tag points at, so CI refuses to publish from a tag
that is not reachable from `main`. The full sequence, the failure table and the abort path
are in [docs/runbooks/release-module.md](../../docs/runbooks/release-module.md).

Repsy credentials never leave the `repsy-publish` GitHub environment — `release:perform` is
not used, and no maintainer needs them locally.

## How it reaches production

**A hand-built `.omod` is never dropped into a running container.** IMPLEMENTATION.md §8 is
explicit that a mutable checkout does not reach production: the deployable unit is the
immutable, versioned backend image.

A stage of `distribution/backend/Dockerfile` builds this module from the source in the commit
being built and copies the resulting `.omod` into `/openmrs/distribution/openmrs_modules/`,
beside the OMODs `scripts/build/resolve-modules.sh` resolves from `distro.properties`. So:

```
scripts/build/build-distribution.sh --version x.y.z   # module is built and shipped inside
```

The module is deliberately **not** pinned in `distro.properties` — it has never been
published to `mavenrepo.openmrs.org`, and building from the tag's own source leaves no
coordinate that can drift. `distro.properties` records that decision at the end of the file.

Because this module carries a liquibase changeset and its own global properties, `modules/`
is part of the path filter that keeps CI's clean-database gate (`.github/workflows/ci.yml`).

### For local development only

An OpenMRS SDK server (`mvn openmrs-sdk:run`) or a dev container picks the module up from
`~/.OpenMRS/modules`. That path is for development boxes, never for a facility or central
instance.
