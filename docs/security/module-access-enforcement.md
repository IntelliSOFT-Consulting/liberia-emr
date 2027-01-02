# Module access enforcement

Nine facility roles are limited to twelve modules. The server is the authority.
OpenMRS 3 display conditions only hide entry points. A typed URL still reaches
the page, and the API denies it.

The guard runs only when the authenticated user holds at least one of these
roles, including by inheritance: Registrar, Nurse, Physician Assistant, Lab
Technician, Pharmacist, Midwife, Finance, Systems Administrator, Facility
in-charge. Clinician, Records Officer, and Privilege Level: Full keep ordinary
OpenMRS checks unless they also hold one of those roles. A generic privilege
from another role does not bypass a matrix role. One rule applies to every user:
the encounter type's view privilege, described below.

## Why OpenMRS privileges are not enough

Registration stays on Patient, Person, identifier, and relationship privileges.
Billing stays on the cashier view and manage privileges. Appointments stays on
View Appointments, View Appointment Services, and Manage Appointments. Registration
and billing have no custom service advice. Appointments has none on the methods
the appointments module already authorizes. Recurring saves are the exception below.

The existing observation-backed Date of Referral registration field is intentionally
unavailable under LE-39 because the approved Registration privilege bundle cannot
safely support it. Supporting this field requires separate Registration workflow
work and is outside LE-39.

The other nine modules are not in that group. OpenMRS authorizes their encounters, observations,
and orders by operation (`Get Encounters`, `Add Observations`, `Edit Orders`), not
by module. Several forms share the Consultation encounter type (general
consultation, national ANC, national PNC, national family planning, immunization,
AEFI). A formless encounter is protected only when its type is dedicated
(labor and delivery and its stage types, immunizations, lab results, and the
other dedicated types in `ModuleRecordClassifier`). Drug and test orders are
recognized from order-type ancestry, including a `DrugOrder` or `TestOrder`
that has not yet been given its type. Concept text is not evidence.

Triage and Vitals stay outside the model. Appointment records are not encounters.
An order attached to a Vitals or Triage encounter does not reclassify that encounter. The order is
still Laboratory or Pharmacy and is decided on its own.

## Where a decision is made

`ModuleRecordClassifier` names the module from the form row stored with the
encounter, the encounter type, or the order type. A caller-supplied label that
disagrees with the stored form or type is ambiguous and denied. Moving a
protected record onto another module, onto Vitals, or onto an unrelated type
requires write on both the stored module and the resulting module.

`PersistedOwnership` reads that stored row with Hibernate flush mode manual.
REST updates the in-memory object before save, so a service getter at save time
would see the edit rather than the stored module.

`ModuleAccessGuard` advises EncounterService, ObsService, OrderService, and
DiagnosisService, ahead of core authorization:

* Reads are filtered. A matrix role that may read a module but was not given
  the generic privilege receives that privilege for the call, and the result is
  limited to modules that role may read.
* Creates require write on the resulting module. Updates require write on the
  stored module and the resulting module.
* Void, unvoid, discontinue, fulfiller status, transfer, and retrospective
  order saves are writes. Purge of a protected or ambiguous record is denied.
* `saveOrderGroup` is denied as a whole unless every order in the group and its
  nested groups is allowed. A group is returned whole only when every order in
  it could be read directly. The stored group is not trimmed.
* A diagnosis belongs to the encounter it was recorded in and is read or written
  with it. One with no encounter is denied. Users outside the matrix need Get
  Diagnoses for every diagnosis read.
* A protected encounter save also decides each nested observation, order, and diagnosis.
  One denial fails the save.

FHIR2 4.2.0 writes Encounter, Observation, MedicationRequest, and
ServiceRequest through `Session.saveOrUpdate`, so those DAOs are advised
separately. Observation update goes through `ObsService.saveObs`. MedicationDispense
create, update, and delete require Pharmacy write and a linked drug order.
An unlinked dispense is denied. MedicationRequest and MedicationDispense reads
proxy Get Orders or Get Medication Dispense for that call when the role may
already read Pharmacy. They do not proxy Get Encounters.

`ClinicalResponseFilter` applies the same read decision where the service
advice does not run: a visit representation (`VisitResource` returns
`visit.getEncounters()`), observations and orders embedded in an encounter
representation, and FHIR Encounter, Observation, ServiceRequest (ProcedureRequest in FHIR R3),
MedicationRequest, Immunization, MedicationDispense, and DiagnosticReport payloads. A nested
record without a uuid cannot be decided and is dropped. The direct obs resource
(`/obs` and `/obs/{uuid}`, not subresources such as `/obs/{uuid}/value`) is
also held: REST checks Get Observations again while it renders each result, after
the service call has released its proxy, and drops the result silently when that
check fails. The read proxy is therefore held until rendering finishes, and the
group members in the response are decided here. The service advice still decides
the results themselves. The direct order resource is filtered again only for a role with Read Module Orders:
see "Orders of a patient".
Appointments are not filtered; the appointments module authorizes them.
A FHIR Condition that is an encounter diagnosis is decided the same way. A
problem-list Condition is not a module record and is not decided here.

### Records nested in other REST resources

Any other REST resource can show an encounter or a visit inside its own records: a condition, a queue entry, an
order, a bed request. `NestedRecords` decides each encounter, observation, order, and diagnosis found there, as
the same record read on its own (LE-702). This holds for every representation, and for a resource of a new module.
The emrapi module answers below any REST path, so an address is taken as one of emrapi wherever that name stands in it.

* The record that was asked for is not decided again. Its own service did that.
* An encounter in a list, such as the encounters of a visit, is left out when its module may not be read.
* A single encounter of another module keeps its uuid, date, patient, and voided mark for a user with Get Encounters.
  Its `display` is the date alone. Of its visit, the uuid, patient, and start and stop times are left, which the
  laboratory and medicines pages need. The encounter of a bed request (`dispositionEncounter`) also keeps the names of
  its location and providers, which the ward page shows. Everything else in it is left out. Without Get Encounters the
  encounter is left out.
* A nested record without a uuid is left out. So is an encounter under any name that has an encounter type.
  A form (`form`, or a name that ends in `Form`) has one too and is kept.
* The records of a response are loaded together, 500 at a time, so a long list costs a few queries. A response that
  names no such record is passed on as it is.
* Not read: definitions, accounts and settings, the endpoints of this module, and reports, which hold no such records
  or decide them themselves (`SensitiveValueFilter.NOT_COVERED`), the observation tree, and the content of files.
* A file, such as a photo or a PDF, is sent on while it is written. It is a file when its content type says so and it does
  not begin as JSON, XML, or a compressed answer does. Anything else is held and decided, whatever its content type is.
* An answer that starts again (`reset()`, `resetBuffer()`) is looked at again from its first byte.
* `HEAD` on a file tells the length that its handler gave.
* Only JSON is decided, and an answer is one JSON document. When anything follows the document, the answer is emptied.
* An XML or HTML answer that could hold such a record is emptied for a matrix role. The names are looked for anywhere in
  the text, so the word `border` in a style is enough (it holds `order`). An SVG drawing is sent as it is when its content
  type is `image/svg+xml` and it is one complete XML document with the SVG root element. What the drawing holds
  is not looked at, so do not draw records as SVG under `/ws/rest`. Serve an HTML page from an
  address outside `/ws/rest`.

### Alerts

A user reads their own OpenMRS alerts, and a user with Manage Alerts reads all of them. `OwnAlerts` advises the
reads of AlertService for every user, matrix role or not, so lists, totals, and pages hold the user's own alerts,
and any other alert is answered as one that does not exist. `OwnAlertResource` and `OwnAlertRecipientResource`
replace the two REST resources to show a user themself as the recipient. Scheduled jobs read all alerts. Creating,
changing, and deleting need Manage Alerts, as OpenMRS has it. REST has no way to mark an alert as read; the older
screens do that for the user's own alert.

### REST addresses

`RestAddresses` checks who may use an address under `/ws/rest`, before its controller is called and for every module
that serves one. The service behind the address still makes its own checks. Every address needs a signed-in user,
except reading the session (`GET /ws/rest/v1/session`) and signing out (`DELETE`). "Forgot password" is
`/ws/liberiaemr/passwordReset`, which is not a REST address. A few need a privilege as well:

| Address under `/ws/rest/v1/` | What needs it | Privilege |
|---|---|---|
| `clobdata`, `form/<uuid>/resource` | Creating, changing, deleting. Any signed-in user reads them, because the form engine does | Manage Forms |
| `providerattributetype` | Creating, changing, deleting | Manage Providers |
| `cleardbcache`, `searchindexupdate` | Every use. The sync receiver's role has it | Manage Search Index |
| `databasechange` | Every use | Get Database Changes |
| `taskdefinition`, `taskaction` | Every use, with Manage Scheduler, which OpenMRS asks for | Manage Global Properties |
| `cohort/<uuid>?purge` | Purging. The other changes stay on the checks of OpenMRS. The cohort module's `cohortm` is not affected | Purge Cohorts |

Each resource is served at one address. Addresses below a form resource's value (`form/<uuid>/resource/<uuid>/value/…`)
are not served, and are answered with 404. The module check answers that the module is down when a request did not
pass `RestAddresses`.

`SettingResource` replaces the settings resource. A setting whose name says that it holds a credential, by the same
rule as in the audit log, and the implementation id are shown to a user with Manage Global Properties and are not found for others. The server's
own code reads settings as before.

A call without a user is answered with 401, and one without the privilege with 403, both as a REST error. To open an
address to visitors, add it to `OPEN` with the reason. That needs a second reviewer.

### References in a request body

`RestReferences` reads each REST body after the REST module has parsed it and before the resource gets it. An object
inside the body that has a `uuid` is read as that uuid. So a page can send back a location, a form or a person as it read
it. A location is changed at the address of locations, a person at the address of persons. The rule is the same for every user.

- **Parts** are saved with their record: the observations, groups, orders, providers and diagnoses of an encounter, the
  names, addresses, attributes and identifiers of a person or patient, the lines and payments of a bill, and a few more. The list is
  `PARTS`. References inside a part are read in the same way. A part with a uuid belongs to the record that is saved; otherwise
  the answer is 400. An order is named by its uuid, and not by its number.
- **Anything that is not on the list** is a reference. A new module or page that saves something with its parent needs a line in
  `PARTS`, with the condition that says to whom a stored one belongs, and a case in `RestReferencesTest`.
- **A new client whose uuid is stored already** is answered with 400, "This client is stored already". A page sends it again when
  the first answer was lost. Somebody who is stored as a person only becomes a client when the person is sent by uuid.
- **Details of a person** that come with a user or a provider are answered with 400. Save them at the address of the person. In other
  references, values that were sent along are not compared with the stored ones: pages send back whole objects, with
  names in the language of the user and dates in several forms.
- Names with a path in them (`visit.location`) and numbers of the database are left out of nested objects.
- The `json` parameter that goes with the file of an observation holds other records as their uuid.

### Allergies

Allergies are not a module. The privileges of OpenMRS decide them, for every user (LE-690):

| Role | View | Add, correct, *no known allergies* | Remove | Privileges |
|---|---|---|---|---|
| Clinician, Physician Assistant, Nurse, Midwife | Yes | Yes | Yes | Get, Add and Remove Allergies |
| Pharmacist, Facility in-charge | Yes | No | No | Get Allergies |

* Add Allergies covers a correction as well: OpenMRS accepts it, or Edit Allergies, for both. The roles hold only one.
* The chart does not change the allergen of a saved entry. To correct a wrong one, the user removes the entry and adds
  the right one. So the roles that record allergies also hold Remove Allergies.
* To remove is to void. The entry stays in the database with who removed it, when, and why. REST offers no purge, and
  a FHIR delete voids as well.
* A correction changes the entry itself. The audit log keeps the change.
* `AllergyLists` asks for Get Allergies when the whole list is read, and for Add or Edit Allergies when it is saved,
  which is how REST records *no known allergies* (LE-697). REST and FHIR check the other reads and writes through OpenMRS.
  OpenMRS reads the list to refuse a second entry for the same allergen, so recording needs Get Allergies as well.
* REST shows the allergies of an encounter, or the allergy status of a patient, only when `v=custom:` names them. That
  needs Get Allergies too, and is answered with 403 without it. The default and full representations hold neither.
* For a role without Get Allergies the chart leaves out the Allergies page and the allergy line (`config-national.json`,
  *Display conditions* of the allergies app). These are Lab Technician, Registrar, Records Officer, Finance
  and Systems Administrator. Nothing else in their charts changes.
* A search for allergies names one patient (LE-703). See "A search names one patient".
* The buttons of the allergies app do not follow privileges. A Pharmacist or a Facility in-charge who presses one is refused, and told so.

### Roles that open forms

Physician Assistant and Facility in-charge open and save the forms of their modules, and hold no Get
Encounters. `Get Encounter Roles` marks a matrix role that opens forms (LE-662): the form engine lists the
encounter roles before it shows a form. For such a role:

* An encounter or a visit over REST is rendered with the encounters, answers, diagnoses, and orders of the
  modules that role may read. `ModuleAccessGuard.holdAnswers` adds the privileges that REST checks while it
  renders, only when the server dispatches to one of these two resources, and only until the response is
  written. The filter then decides each nested record, also when a custom representation leaves out the form
  or uses another name for the same records.
* The same response names the providers of each encounter, because the form engine needs them to open a saved form
  again (LE-708). A response for one order, or for the orders of one patient, names who ordered. Get Providers is
  added for that response alone. The list of providers, and a search in it, stay with the roles that hold it.
  Of a provider the response holds the uuid, the name, the display, and the name of the person.
* `FhirReadableRecords` serves the FHIR Encounter search that the engine makes each time it opens a form,
  to find the previous encounter. See "FHIR searches" below.

`Get Observations` without `Get Encounters` adds Triage and Vitals observations to the role's modules, and
nothing else. The Physician Assistant holds it for the vitals on the chart (LE-645), and the Facility in-charge for the
laboratory results (LE-694). An observation in an
encounter that belongs to no module stays closed. If one of the FHIR Encounter, Observation, or DiagnosticReport
reads cannot be advised when the module starts, that is logged as an error, and the response filter gives these
roles none of its records.

| Role | Encounters | Observations |
|---|---|---|
| Physician Assistant | Its modules | Its modules, Triage and Vitals |
| Facility in-charge | Its modules | Its modules, Triage and Vitals |

A role that holds Get Encounters is not affected by this section.

### Orders of a patient

`Read Module Orders` shows a matrix role without Get Orders the laboratory and medicine orders of a patient, if it
reads those modules (LE-668). The Physician Assistant and the Facility in-charge (LE-694) hold it. The Discharge Summary lists results and medicines
from the orders.

* It applies to `GET /order?patient=`, `GET /order/{uuid}`, and `GET /obs`, where a result names its order. It does
  not apply to a list over all patients, to a change, to a subresource, or to FHIR ServiceRequest.
* `ModuleAccessGuard` decides each order from its type, as for the other roles. An order that belongs to neither
  module stays closed, also in an order group, an encounter, a visit, and the total.
* REST checks Get Orders again while it renders. `ModuleAccessGuard.allowOrders` holds that privilege, and Get
  Encounters on the order resource, for that response only. The response filter then decides each nested record.
* An order names the encounter it was placed in. If the role may not read that encounter, only its uuid and its visit
  are left. The order pages of the chart need the visit.
* It is not Get Orders. The laboratory work list on the home page asks for Get Orders and stays closed.

The privilege changes no write. What a role may write follows from its modules: the Facility in-charge holds Manage
Laboratory and Manage Pharmacy, which allow orders, results and dispensing. The buttons on the chart do not follow
privileges.

An app cannot tell from an empty list that the user may not read orders. It asks for Get Orders or Read Module Orders
as well as the privilege of the module.

### A search names one patient

A list of observations, encounters, diagnoses, conditions, orders, or allergies over REST or FHIR names one patient
(LE-699, LE-703). This holds for every role. One that names none is answered with 403 and "This search has to name one
patient". A change, one record by its uuid, and a list that holds no clinical record, such as patients or locations, are
not affected.

A patient is named by one reference: `patient=<uuid>` over REST, and `patient=`, `subject=` or `subject:Patient=` over
FHIR. One encounter names its patient as well, for REST `obs` and `medicationdispense` and for the FHIR resources that
can be searched by it, and so does one `_id` over FHIR. These do not name a patient:

* A blank value, or several patients in one parameter. No page needs a list of patients, so there is none.
* A property of the patient, such as `patient.identifier` or `patient.name`, which can find many.
* A modifier such as `:missing` or `:not`.

`ClientLists` decides the addresses of REST, also `/<resource>/search/<handler>` and the addresses of emrapi.
`ClientSearches` advises the FHIR DAOs, where every way to ask ends: GET, a POST to `_search`, an operation such as
`$lastn`, and each page of an earlier search. Records that are included in an answer follow the search that includes
them, so `Patient?_revinclude=Observation:patient` needs one `_id`. FHIR bundles of several requests are not served. The
server's own reads, such as the sync, scheduled jobs, and reports with SQL, are not searches of this kind.

REST reads allergies below their patient. A list of patients does not show their allergy status: no page asks for it.

`List Records of All Patients` lifts this for a user, who still reads only what the other rules allow. No role of the
distribution holds it, because no page needs it. Giving it to a role is a change to the access matrix. A super user is not
limited.

These pages list records of all patients, and keep exactly that list:

| Page | Request | Who |
|---|---|---|
| Laboratory work list | `order` with one `orderTypes` that is a type of test order, and `activatedOnOrAfterDate`. Otherwise only the properties that the page shows, the fulfiller status, the end date, the two `exclude…` flags, and paging | Manage Laboratory. OpenMRS also asks for Get Orders |
| Dispensing work list | FHIR `MedicationRequest` with `_revinclude=MedicationDispense:prescription`. Otherwise only `_lastUpdated`, `patient.name`, `patient.identifier`, and paging | Manage Pharmacy |
| Service queues | `queue-entry` with `isEnded=false`, `visit-queue-entry` without `isEnded=true`, and `queue/<uuid>/entry`, with the encounters, observations and diagnoses that the page shows | Get Queue Entries, by the queue module |
| Active visits | `visit` with `includeInactive=false`, with the encounters and observations that the page shows | Get Visits |
| Wards | emrapi `inpatient/request` and `inpatient/admission`, without discharged patients | Get Admission Locations or Get Beds |

`page-lists.properties` holds the representation that each page sends, for the server and for the check below. A list
over all patients may ask for a reference or for a part of that representation, and nothing else, at any level: not
`v=default` or `v=full`, and no property that the page does not send. Ended visits and queue entries are listed without their encounters. Every `v` of a request counts, also in
a form body. In another list, a custom representation that opens clinical records is refused. The open referrals, the
overdue antenatal contacts, and the indicator reports have addresses and privileges of their own.

A page that asks for more is answered with 403. `scripts/validate/page-lists.cjs` runs in CI and compares the apps that
`distro.properties` pins with that file, so an update that changes a request fails there. The message names the app, the
property, and the list. It also fails when it no longer finds or understands a request. Adding a property shows it to
every role that opens the page, and needs a second reviewer.

If a FHIR DAO cannot be advised when the module starts, that is logged as an error and the server starts. Until it is
advised, its searches are refused, and so is a search that includes other records or asks for a page. One record by its
uuid and a change are answered.

### FHIR searches

The total of a FHIR search, each page, and the links between pages hold only what the caller may read, for every
role and for every way to ask, `_summary=count` and `_count=0` included. `FhirReadableRecords` advises the FHIR
DAOs. While one of them reads, each query it makes is given the read decision as a condition (`ReadableRecords`),
so the database counts, sorts, and pages the readable records. No record is loaded to be left out, and a search
has no size limit. Which searches have to name a patient is decided before: see "A search names one patient".

* The guard decides an encounter from its type and form alone. All pairs of a stored type and a stored form are
  put to `ModuleRecordClassifier`, and the condition names those that the caller may read. No role, type, or form
  is named a second time, so a new form needs no change here. `ReadableRecordsTest` compares the condition with
  the guard for every role and record.
* The types, the forms, and the privileges are read again for each response.
* A caller who may read every record is not given a condition: a super user, or a user outside the matrix who
  holds the view privileges that the encounter types name.
* The response filter still decides every record that is sent.

| FHIR resource | Decided by |
|---|---|
| Encounter | Module and view privilege of its type and form. FHIR also lists a visit as an Encounter. The matrix roles read their visits over REST, so these searches leave them out. |
| Observation, Immunization | Encounter, order, and the groups around it, and the view privilege |
| Condition | An encounter diagnosis follows its encounter. A problem-list entry is not a module record and is not decided. |
| DiagnosticReport | All the results and orders that it names. Its encounter decides the module of one that names neither, and of one with a conclusion, which is free text. The view privilege of the encounter type always applies. A matrix role without Get Encounters reads none, and a search that would include reports is answered without them. |
| ServiceRequest, MedicationRequest | The module of the order type. The view privilege does not apply to orders. |
| MedicationDispense | Pharmacy |
| AllergyIntolerance, EpisodeOfCare, and the others | Not decided. They are not module records. A search for allergies names one patient. |

A group whose members were recorded in encounters of different modules, or one more than three groups deep, may be
counted and then left out by the response filter. No form stores either.

If a DAO asks in a way that the condition does not reach, for example after an upgrade of the FHIR module, that is
logged as an error. The response filter still decides each record, and a role without Get Encounters is refused.

`/metadata`, which says what the FHIR server supports, holds no record. The filters leave it alone in every format,
for that exact path.

### Temporary privileges belong to one request

OpenMRS keeps the temporary (proxy) privileges in the user context, and has one of those for each browser
session. A browser sends many requests of one session at the same time. `RequestUserContext` therefore stands in
for it during each request, whatever its address (LE-714): a temporary privilege lasts for the request that added it
and is seen by no other. Everything else, such as signing in and out, the location and the language, is passed to the
context of the session. `NoStoreFilter`, the first filter of this module, begins it. Code that adds one asks
`ModulePrivileges.own`, never `Context.hasPrivilege`, so that it always adds and removes its own copy.

### When the user leaves during a request

A response is decided for the user it was rendered for. If another request of the session signs that user out,
or signs in somebody else, before the response is written, the filters answer 401 without a body. This holds for
every response that is decided after it is rendered, a change included: a save may have been stored although it is
answered with 401. A request that signs in or out itself, and a visitor who is not signed in, are not affected.

### Custom representations

A custom representation names one property at a time, with its own properties in brackets. A path such as `a.b`
or `a[0]` in `v=custom:` is answered with 400 for every user. No app of the distribution uses one. In a visit or an encounter the filter also leaves out a property with such a name.

### An encounter search by text

`/encounter?q=` is decided before it is counted and cut into pages, for matrix roles and for a user who may not
view some encounter type. One that finds more than 10,000 encounters is answered with 400. It names no patient, so it is
for a user with List Records of All Patients only.

A save keeps every record with the encounter for which it was stored: the answers with their groups and earlier
versions, and the diagnoses, conditions, allergies, orders, and providers. A new encounter takes new records only, and a
stored encounter keeps its client and its recorders; whoever corrects a form gets a row of their own.
`EncounterContents` checks the stored rows, for every user except a super user (LE-708). FHIR writes are checked in the
same way: an Encounter (a visit too), Observation, Condition, and AllergyIntolerance keep their client. Merging two
clients still moves their records.

Call-scoped privileges, added only after the module decision allows the call
and removed before it returns:

* Get/Add/Edit Encounters, Observations, and Orders, so a matrix allow is not
  then rejected by the generic check the role was not given. The order basket
  nests new orders in an encounter of the unprotected Order type. Each order is
  decided on its own module, and that decision carries the save. Such an encounter
  without orders, or with observations, still needs Add Encounters.
* Edit Observations while a user who opens forms, and holds Edit Encounters and Add Observations, saves a correction to
  a stored encounter, also outside the matrix and for Triage (LE-708). It is not added for a result, which is an
  answer to an order or in a laboratory encounter. An answer that is changed on its own still needs the privilege.
* Get Diagnoses for a permitted diagnosis read, and Edit Diagnoses while a permitted
  encounter save stores its diagnoses. A direct diagnosis write is not given it.
* Get Order Types, because `OrderService.saveOrder` calls `getOrderTypeByUuid`.
* Edit or Delete Medication Dispense, on the FHIR dispense call.
* Get Care Settings, while an order or medication request is bound, and Get
  Order Frequencies for a Pharmacy write. Get Providers for one orderer lookup,
  and for the cashier lookup during a bill POST.
* Get Visits for `getVisit`, `getVisitByUuid`, and `getActiveVisitsByPatient`
  during a bill POST. Visit listing is not advised. Finance is not given Get
  Visits.
* Manage Cashier Metadata for a cash-point get, and for binding `cashPoint` on
  that same bill POST. The approved billing bundle grants View Cashier
  Metadata, not cash-point create, retire, or purge. Saving a bill still
  requires Manage Cashier Bills.

Get Locations, Get Concepts, and Get Order Frequencies are not standing grants.
Authenticated already holds Get Locations and Get Order Types. Get Beds and
Get Admission Locations are proxied for a protected encounter save because bed
management reads the assignment on update. They are not kept after the save.

The forms launcher hides a protected form the user cannot write. That listing
performs no clinical write.

## The view privilege of an encounter type

An encounter type may name a view privilege (`View privilege` in the encounter type CSV). The module
applies the encounter type's view privilege consistently, for every role and in addition to the module
decision:

* `EncounterViewPrivilege` decides an encounter, its observations and group members, and its diagnoses.
  `ModuleAccessGuard` uses it for the encounter, observation, and diagnosis reads, and
  `ClinicalResponseFilter` for REST and FHIR payloads, including every REST resource that shows an
  encounter inside its records.
* A type that names no view privilege is not affected. When the caller holds every privilege that the
  types name, the response is returned byte for byte.
* The privilege is checked with `Context.hasPrivilege`, so super users, daemon threads, and a proxy for
  that privilege pass. Nothing is cached between calls: a change to a type applies to the next read.
* Reads that core makes inside another service call, such as while it saves an encounter, are left whole.
  Who may save is still decided by the type's edit privilege and the module.
* An order is decided on its own module. The encounter it names follows this rule.
* A nested record without a uuid is decided from the record around it, and dropped when that is not
  enough. An XML or damaged document is emptied, as for a matrix role.
* The total of a FHIR bundle comes from the query, which has this condition too. See "FHIR searches".

A list of observations costs one more query for each 500 encounters, not one for each observation.

To limit an encounter type, name the privilege in its CSV row. No code changes.

## Private consultations

A private consultation (LE-351, [gbv.md](../metadata-specs/gbv.md)) is a module of its own, `PRIVATE_CONSULTATION`, with one
privilege, *Manage Private Consultation*. The encounter type names the same privilege to view and to edit, so the rule
holds for users outside the matrix as well.

* **No job role holds the privilege.** The additional role *Private Consultation Provider* holds it and nothing else.
* An administrator adds that role to the account of a named, trained provider, who keeps the clinical role. The role alone
  opens nothing, not even a patient. Take it away when the provider changes work. Review the list of holders regularly.
* Only a super user can add the role. OpenMRS lets a user give a role only when they hold all its privileges, and no
  administrator role holds this one. Another administrator is answered *You must have privilege 'Manage Private Consultation' in
  order to assign it*, also when they save another change to an account that has the role. Nothing is saved then.
* `PatientMergeEncounters` lets a merge move the encounters that the user may not read, for every encounter type with a view
  privilege (HIV and SRH as well). The user is shown none of them. Who may merge has not changed.
* A merge holds both clients from its start, so a dose, an imaging result or a print of a notification that is being saved is moved too. When a
  merge fails because of another save at the same moment, nothing is merged: repeat it.
* `VisitVoids` refuses to delete a visit that holds an encounter, over REST (400) and FHIR (422), with one answer for every such
  visit. Remove or move its encounters first. A super user may delete it. An empty visit is deleted as before.
* A client in whose record something was recorded can be deleted only by a super user. Anyone else gets the same answer for
  every such client, and nothing is deleted. To restore a deleted client, restore the client first and then each visit.
* The forms menu leaves out a form whose encounter type names an edit privilege that the user does not hold.
* Central does not return these encounters, or anything recorded in them, to another facility
  ([ADR 0007](../adr/0007-pulled-record-scope.md)).
* The Sync conflicts page shows a reviewer without the privilege which fields of such a record differ, and *Not shown* in place
  of the values. The reviewer decides with the provider at the facility.

Giving the privilege to a job role is a change to the access matrix, and needs the decision of the Ministry.

## A list read with SQL

SQL does not pass through the services, so a list that needs one query asks `EncounterListAccess` first
which forms of the encounter type the caller may read, and puts them in the query. The answer comes from
`ModuleAccessGuard` and the type's view privilege, so a role is never named again. A user outside the
matrix needs Get Encounters and Get Observations. The open referrals list (LE-667) and the overdue
antenatal contacts list (LE-671) use it.

## What each module uses

| Module | Mechanism |
|---|---|
| Registration | Existing patient, person, identifier, and relationship privileges. No advice. |
| Billing | Existing cashier privileges, plus the bill-POST visit, provider, and cash-point lookups above. Bill JSON is not rewritten. Billing setup, saved payments and the end of day takings are described below. |
| TB, ANC, PNC, Family Planning, Labor and Delivery, Immunization, General Consultation | Encounter and observation advice. Ownership is the form and encounter type. Family Planning also owns Cervical and Breast Cancer Screening (LE-352), which has no row in the approved matrix. |
| Private consultations | Encounter and observation advice, for the additional role only. See "Private consultations". |
| Laboratory | Test-order ancestry, lab-result encounters, and observations linked to a test order. |
| Pharmacy | Drug-order ancestry, FHIR MedicationRequest reads, and MedicationDispense writes linked to a drug order. |
| Appointments | Existing View Appointments and View Appointment Services for read. Manage Appointments for create, status change, and reschedule. Recurring saves are advised because that service has no privilege check. |

## Printed birth and death notifications

Who may open the record of a birth or a death may print its notification, also with read access only (LE-709). The list
and the print ask `EncounterListAccess`, as the working lists do.

Each print is an observation group in the encounter of the record. `VitalNotifications` writes it itself and not through
ObsService, because a print is not a clinical write. It writes the number, the record and the reason, and the server sets
the user and the time. It can add such a group and nothing else. No role has a new privilege.

`PrintHistoryWrites` refuses these four concepts in every other save, void or purge of an observation or encounter, over
REST, FHIR or a page, for every user. OpenMRS still moves, voids and restores them with their encounter or patient.

## Billing setup

Billable services, prices, payment modes, exemptions, and cash points are written only by a user
whose own roles hold `Manage Cashier Metadata`. `BillingMetadataWriteInterceptor` checks each
database write of these records. This applies to every user, not only to the nine roles.

- Daemon threads are allowed, so Initializer loads the content packages at startup.
- A cashier's bill refers to these records and does not change them, so it is not affected.
- No national role holds `Manage Cashier Metadata`, the Systems Administrator included. Setup changes
  through the content packages, or by a System Developer account. Granting the privilege to a role is
  a change to the access matrix.
- It covers the setup records only, not bills or their lines. Payments have the rule below.

## Saved payments

A saved payment stays as it was recorded (LE-693). `PaymentWriteInterceptor` checks each database write of a payment,
so the rule is the same for every page, service and request.

| Action | Who |
|---|---|
| Record a payment, in full or in part | `Manage Cashier Bills`. The amount is more than 0. The server writes the user and the time |
| Cancel (void) a payment | `Cancel Cashier Payments`, held by the Facility in-charge, with a reason. The server writes who and when |
| Delete a payment, change its amount, mode, cashier, user or date, or change or undo a cancellation | Nobody |
| Void a bill that has payments | `Delete Cashier Bills` of the billing module, which no national role holds, and also `Cancel Cashier Payments` and a reason |
| Delete a bill that has payments | Nobody |

- The privilege must be in the user's own roles. One lent to a call does not count.
- A bill without payments follows the billing module's own privileges.
- Super users and daemon threads keep what OpenMRS and the billing module allow. Use such an account only for
  technical work. The audit log records what it does.
- `BillPaymentStatus` puts a paid bill back to `POSTED` when a cancelled payment leaves it short, so that it can be
  paid again.
- The audit log has a row for each payment that is recorded, cancelled or deleted, with the changed values. Who and
  when are in the row itself.

## End of day takings

The takings of a day (LE-34) are read with SQL by `TakingsStore`, which decides before the query and limits the
query itself. The page, the CSV file and every total come from the same rows, and nothing is stored.

| The user's own roles hold | Takings they read |
|---|---|
| `View All Cashier Takings` | Every cashier's at the facility, or one that they choose |
| `Manage Cashier Bills` only | Their own. Naming another cashier is refused |
| Neither | None |

`View All Cashier Takings` is a separate privilege, held by the Facility in-charge. Finance and the Systems
Administrator read their own. Giving it to another role is one word in that role's row, with the review that a
change of roles needs.

## Doses on the medication chart

A dose given or not given on the ward (LE-710) is a *Medication Dose Record (given or not given)* encounter of the Pharmacy module. It is read with the
prescription that it names. The page, its rules and who records are in
[medication-chart.md](../metadata-specs/medication-chart.md).

| Action | Who |
|---|---|
| Read the chart | Whoever reads the medicine orders of a patient: a matrix role that reads Pharmacy and holds Get Orders or Read Module Orders, and another user with Get Orders, Get Encounters and Get Observations |
| Record, correct, remove a dose | The same, with `Record Medication Doses` in the user's own roles. Nurse and Midwife hold it |
| Write a dose in any other way | Nobody. `DoseWrites` refuses it in EncounterService, ObsService and the FHIR DAOs, for every user |

- Merging, voiding and restoring a patient move the doses along. So does voiding or restoring a whole visit, which only a
  super user may do when it holds doses. Others are answered with 400, before anything in that visit changes.
- At central the chart is read only.
- The names of hidden sensitive medicines are left out, and they take no dose (ADR 0016).

Giving `Record Medication Doses` to another role is one word in that role's row, with the review that a change of roles needs.

## Imaging requests and reports

An imaging request with its result (LE-716) is one *Imaging Record (request and report)* encounter of the General Consultation module. The page, its rules and the
open questions are in [radiology.md](../metadata-specs/radiology.md).

| Action | Who |
|---|---|
| Read | A matrix role that reads General Consultation, and another user with Get Encounters and Get Observations |
| Request, cancel | The same, with `Request Imaging` in the user's own roles. Clinician and Physician Assistant hold it |
| Record done or not done, report, correct | The same, with `Report Imaging` in the user's own roles. Clinician and Physician Assistant hold it |
| Write one in any other way | Nobody: `DoseWrites`, as for doses. Visits and merges behave as there too |

At central the page is read only and there is no work list.

## Critical laboratory results

A result outside its critical limits raises an alert (LE-720), when it is switched on. The rules are in [critical-results.md](../metadata-specs/critical-results.md).

| Action | Who |
|---|---|
| See the alert in the chart | Whoever may open that result: each one is asked for through the services, with every rule in this document |
| Confirm it | The person who ordered the test, with the same right. A role in `liberiaemr.criticalResults.secondGroup` after the time in `liberiaemr.criticalResults.minutes`, or at once when that person has no account that reads results |
| Read a confirmation by itself | Nobody but a super user: its encounter type names a view privilege that no role holds |
| Write one in any other way | Nobody: `DoseWrites`, as for doses |

No role has a new right. At central nothing is confirmed.

## Frontend

Display conditions are presentation. Matrix roles hold Get People, so a module
privilege shows the entry and its absence hides it. An account without Get
People (Clinician, Records Officer) keeps the previous shell. System Developer
keeps it. The partograph, TB, and immunization Add actions do not yet check
the write privilege. That check is in this branch's e-partograph and
patient-chart extension source, and it becomes active after those packages
are published and `distro.properties` pins the published versions. The pinned
modules remain `1.0.0-pre.53` and `1.0.1-pre.53`. The dispensing app 1.11.1
has no config key for its worklist query or for the Dispense button privilege
(`Task: dispensing.create.dispense`, and
`Encounter?_query=encountersWithMedicationRequests`). The distribution patch
reads MedicationRequest and shows Dispense for Manage Pharmacy. The quantity
field of that form opens for Manage Pharmacy too, in place of
`Task: dispensing.create.dispense.allowSubstitutions` (LE-31). Product, dose,
route and frequency stay locked by configuration, and the server accepts only
what was prescribed (`DispenseRule`, for a FHIR or REST save). Edit and delete
still use their upstream task privileges.

## Limits

* `EncounterService.getAllEncounters(Cohort)` returns a map and is not filtered.
  Known callers are emrapi inpatient ADT and htmlformentry. No protected-module
  exposure was shown from those callers.
* An order create without an order type, and without a DrugOrder or TestOrder
  class, is ambiguous and denied. OpenMRS would fill the type in later.
* Reporting SQL and labonfhir jobs that do not enter these services are outside
  the guard.
* Metadata administration, purge, and cashier refunds are not implied by a
  module write.
* If the session flushes the caller's edit before the guarded save, that edit
  is what the guard treats as stored. Ordinary REST and FHIR updates do not
  flush first.
* A Clinician who does not hold a matrix role is not guarded. Hiding a button
  does not deny that API.
* A matrix role without Appointments write is denied on recurring appointment
  saves. Appointments 2.1.0 does not check `AppointmentRecurringPatternService`.
  A user who holds no matrix role keeps that upstream behavior.
* `VisitService.saveVisit` and `VisitService.endVisit` open a thread-local scope for
  that call only, and only for a matrix role whose own roles hold `Add Visits` (new
  visit) or `Edit Visits` (existing visit). A proxied visit privilege does not open
  it. Check-in stores the queue number by saving the existing visit, and core's visit
  validator then calls `getEncountersByVisit` to keep the visit's encounters inside
  its start and stop dates. While the scope is open, that call runs with
  `Get Encounters` proxied and returns every encounter, unfiltered, to the validator,
  so the date check applies to Registrar like anyone else. The proxy is released when
  that call returns. It is not held for REST rendering, and the visit in the response
  is filtered as usual. The scope is cleared before the save returns, including when
  it throws. A direct encounter read, including the same method outside that save,
  still fails closed.
* Nested encounter, visit, and FHIR filtering is proven on the JSON walker and
  the policy tests, not by an HTTP call against a running backend.

## A new form version

A version bump makes a new form, and the old one keeps its records. When a form gets a new version,
freeze the old one as `var.form.<form name>.v<major>-<minor>.uuid`, add it to
`liberiaemr-uuids.properties`, and list it in `ModuleRecordClassifier` with the module and encounter
type of the current version. `scripts/validate/form-access.sh` checks every form variable, every form
the newest release shipped, and that each rule agrees with the form and its encounter type. It cannot
see a version that came and went between two releases and was never frozen.

## Upgrade

Initializer 2.12.0 replaces a role's privileges and inherited roles from the
CSV. It does not merge them. Privileges added by hand to Nurse, Clinician,
Midwife, Pharmacist, or Lab Technician are removed on the next load. User role
assignments are not changed. Load the content against a copy of a facility
database before applying it to that facility.
