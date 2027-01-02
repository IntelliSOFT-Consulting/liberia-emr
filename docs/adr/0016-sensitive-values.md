# 0016: Sensitive values: hidden by the server until a permitted user shows them

**Status:** Accepted for the approach by the product owner (30 December 2026), **pending the results of a
trial**. The list of sensitive values and the roles that may show them are not decided here.
**Ticket:** LE-669

## Context

Some answers in a record, such as the result of an HIV test, should not be on the screen each time a chart is
open. The product owner asked for a setting that:

- is off by default, can be switched on while the system runs, and can be set differently by a site;
- when on, shows such a value as hidden, and lets a user with enough permission show it;
- takes the list of sensitive values from configuration.

**This does not replace access control.** Who may open a record is still decided by roles, module access and
the view privilege of the encounter type, and those come first. Hiding only adds to them: it keeps a value off
the screen, and out of the browser, until someone who may already read the record needs it and says so.

Four facts shaped the decision. Each was checked in the source of the version we ship.

1. **Initializer 2.12.0 and a setting that someone changed** (`BaseFileLoader`, `ConfigDirUtil`,
   `GlobalPropertiesLoader`, run against an in-memory stand-in for the database):

   | Event | What happens to the property |
   | --- | --- |
   | Restart, file unchanged | The file is skipped. An administrator's change stays |
   | Anything in the file changes | Every property in the file is written again. The administrator's change is lost |
   | Two files set the same property, first load | Both load, in the order of their full path. The last name in the alphabet wins, not the site |
   | Later only the national file changes | Only that file loads. The national value replaces the site's |
   | The checksum folder is lost | As for a first load |
   | Two layers ship a file with the same name | The image keeps only the later layer's file (`distribution/backend/Dockerfile`) |

2. **The form engine loses answers that it cannot read** (form engine app 12.3.4, library 4.2.2-pre.2449). HIV
   Testing asks its later questions only when consent is *Yes*. Opened with a placeholder for consent and saved
   with nothing changed, the engine hides those questions and sends their recorded answers as voided. A
   read-only field does not help, because other questions depend on its value.
3. **REST confirms a kept copy from the real value.** Its `ETag` is worked out inside our filter, so it is the
   same before and after a value is hidden. A browser that kept a shown copy would be told "not changed".
4. **Text repeats values.** The display of an observation is "question: answer", and the display of a group, and
   its `valueString` in FHIR, list the answers of all its members.

## Options considered

**Where to hide**

| Option | For | Against |
| --- | --- | --- |
| In the browser (style only) | Small | The browser has the value. It is not hidden from anyone who looks |
| Change the entity as it is read | One place for REST, FHIR and modules | A changed Hibernate entity can be saved, which writes the placeholder over the value. Reports, sync and rules would read it too |
| Override the REST resources and the FHIR translators | Exact | About ten classes that follow two upstream projects, and none covers a representation or a module we did not think of |
| `ResponseBodyAdvice` or a message converter | Small | Works for Spring controllers. FHIR is served by a HAPI servlet and never passes through it |
| **Filter on the response, for REST and FHIR (chosen)** | Works on the bytes about to be sent, so it cannot reach the database. The module already applies access rules this way | Has to read JSON, and to ask the database what each record is |

**What a permitted user does**

| Option | Against |
| --- | --- |
| Show each value with a click | A chart has many. Each needs a request, and the screens belong to other apps |
| Always show to a role | Nothing is off the screen for the people who have it open most |
| **Show one patient for a few minutes (chosen)** | — |

**A form with hidden answers:** a read-only field (fact 2), or **the values are shown first (chosen)**.

## Decision

### 1. The switch

One property for each level. The first that is not blank decides:

| Property | Set by |
| --- | --- |
| `liberiaemr.sensitiveValues.enabled` | An administrator, at any time. No content package may ship it |
| `liberiaemr.sensitiveValues.enabled.site` | The site package |
| `liberiaemr.sensitiveValues.enabled.national` | The national package: `false` |

With separate names the order of files does not matter, and new content never undoes a choice (fact 1). A change
applies to the next request. Any value other than `false` means on.

Off, responses are the same bytes as today. Their headers are those of every REST and FHIR response, on or off:
`Cache-Control: no-store`, and no `ETag` or `Last-Modified` (LE-670).

### 2. The list

Each layer has its own property, `liberiaemr.sensitiveValues.rules.<layer>`, in JSON with content variables, as
for the programme form rules (`liberiaemr.forms.programEpisodeRules`):

- `questions` and `answers`: concepts. A listed question hides any answer to it. A listed answer is hidden for
  any question, and as a diagnosis or condition.
- `encounterTypes`, `visitTypes`, `programs`, `forms`: names. A listed encounter type or form also hides the
  questions and answers recorded in it.
- Orders and medicines later.

The server adds the lists together. A site can add to the national list. It cannot take from it, and the
national list cannot go missing unnoticed: without it the rules cannot be used. The build checks the rules
(`scripts/validate/sensitive-values.sh`).

### 3. Hiding

The server sends *Hidden: sensitive* in place of the value, and a fixed token in place of a uuid. A FHIR resource
also gets the standard security label `REDACTED`. The question stays, unless its whole encounter is listed. The
screen draws a blurred bar next to the words. There is nothing behind the bar.

The database says what a record is, not the response, because a representation can leave out the question. What
cannot be decided is hidden. A hidden record keeps only named fields, so a field added by a later version is
left out.

Everybody gets the hidden form, administrators too, until they show the values.

### 4. Showing

- A new privilege, *View Sensitive Values*. **No role holds it** until the MOH and the clinical team name them.
  As with every privilege, a super user has it.
- It covers one patient, one user and one session. It ends when the chart closes, at logout, when the user hides
  the values, or after `liberiaemr.sensitiveValues.revealMinutes` (5 for the trial).
- Each time is in the audit log: who, which patient, when. Never the value. If it cannot be logged, nothing is shown.
- When it ends the page loads again, because the apps of the chart keep what they read in caches of their own.
  Clinical responses are not kept by the browser: every REST and FHIR response is marked `no-store`, and the
  browser's "has this changed" question is not passed on (fact 3). We build without offline support, so there is
  no service worker cache.

### 5. A user without the privilege

Sees *Hidden: sensitive*, and a note in the patient banner. Never a blank, and never the words for "not recorded".

### 6. Saving

- The server refuses a save that carries the placeholder, **also while the switch is off**, because a page opened
  before the switch was turned off can still send one. This is the one difference from today.
- The server refuses a change to, or the deletion of, a record with hidden values that this user has not shown (fact 2).
- The screen covers a saved form that holds hidden answers, and asks the user to show them first.
- New records are saved as usual.

### 7. When something is wrong

Switched on with rules that cannot be used, every value is hidden, the banner says that an administrator is
needed, and the reason is in the log. Sign-in, lists of forms and concepts, and registration go on. A response
that cannot be checked is refused with a message, not emptied: an empty list looks like "not recorded".

### 8. The order of the response filters is fixed

Our response filters are outside the filters of the REST and FHIR modules, so that they work on the finished
response. OpenMRS 2.8.10 puts the filters of the module that starts last on the outside
(`Listener.performWebStartOfModules`, `WebModuleUtil.loadFilters`), and sorts modules by what they require or are
aware of (`ModuleFactory.getModulesInStartupOrder`). Since LE-670 our module names both,
so the order no longer follows from what other modules declare.

| Option | For | Against |
| --- | --- | --- |
| **Declare it: `config.xml` requires `webservices.rest` and is aware of `fhir2` (chosen)** | OpenMRS promises this order at every start. One line | Does not cover a module that is started again while the server runs |
| Require `fhir2` | Stopping it also stops our module | Our module would then need `fhir2` to start, which it does not otherwise |
| Add the filter to the server itself (`web.xml`) | Always outside | We would have to change the OpenMRS WAR |
| **Check on each request, and correct (chosen as well)** | Covers a module that is started again | A comparison of about 20 names for each request |

The check moves our filters back outside and logs an error. If it cannot, it logs that, and records are refused
with a message until the server is restarted. Sign-in, definitions and the administration of the server go on. The
status endpoint shows an administrator what happened. `FilterOrderTest` works the order out with the classes of
OpenMRS and the modules of the distribution, in some hundreds of start orders.

### 9. What still gets the real value

Everything that uses OpenMRS services or the database: calculations on the server, the reporting ETL, sync,
reports, scheduled tasks. Rules that run in the browser get the placeholder. **Such a rule must treat hidden as
"cannot tell", never as "none".**

## Coverage

*Trial*: the server's responses for it are hidden and tested with synthetic records. The screens themselves still
have to be checked on a running system. *Same mechanism*: goes through the same filter, not tested by itself.
*No*: not covered.

| Screen or path | Coverage |
| --- | --- |
| Visit summary and past visits: encounters, observations, diagnoses | Trial |
| Results viewer (`obstree`) and the Tests tab (FHIR Observation) | Trial. The trial's list has no laboratory test, so its own values do not appear there |
| HIV Testing opened for editing | Trial |
| Reads of `obs`, `encounter`, `visit`, FHIR Observation, Encounter and Condition | Trial |
| Our observation and history widgets; vitals; e-partograph | Same mechanism. A number becomes text, so a graph has a gap |
| Immunisation sequence rules | Same mechanism. They stop with an error when a hidden value is in the history |
| Programmes, conditions, queues, ward, appointments that carry a visit | Same mechanism |
| Order basket, medicines, dispensing, laboratory orders | No. Orders and medicines are a later list |
| Lists of forms, and a filter by encounter type | No. The names there are definitions, not the patient's |
| Printed encounters and other documents | No |
| External records from other facilities; sync conflict review; possible matches | No |
| Indicator reports, cohorts, the ETL tables | No, on purpose |
| Audit log viewer | No |

## Limits

- **Free text.** A note that names the condition is not hidden. No rule can find it.
- **Medicines, orders and dispensing** can tell as much as a result.
- **Print-outs and downloads** leave the system. They need a rule of their own before go-live.
- **The audit log** keeps former values of changed records, for the ICT Unit.
- **Sync conflict review, external records and notifications** show or send values by other ways.
- **Searches.** A search that filters by a hidden value still finds the record.
- **Hiding says that there is something to hide.** With a short list, the marker itself is a hint.

## Consequences

- No REST or FHIR response is kept by the browser, so none is answered with "not changed" (304). The number of
  requests is the same as before, because REST responses already had to be confirmed each time and FHIR reads
  already said `no-store`. A repeated REST answer is sent whole. Forms and pictures are the largest of these. The
  files of the frontend are served elsewhere and stay cached.
- With the switch on, each covered response is read and looked up once more. The trial measures the cost.
- A user who may record a listed form but not show sensitive values cannot correct it afterwards.
- A new screen in the browser that decides from recorded answers must handle the placeholder.
- Two constants, the words and the token, are the same in the module and in the chart extension.

## Questions for the clinical team and the MOH

1. Which questions, answers, encounter types, programmes, tests and medicines are sensitive? The trial's list is
   an example only.
2. Which roles may show them? May someone who records an HIV test correct it without that permission?
3. How many minutes?
4. Should a user give a reason? The trial does not ask. A reason is free text, so it can itself hold the value.
5. What should the marker say? *Hidden: sensitive* tells the reader that there is something.
6. Must the *question* stay visible, or is it a hint too?
7. Should a facility be able to switch it off when the national setting is on?
8. Do print-outs and referral letters show these values?
