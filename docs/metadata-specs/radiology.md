# Metadata specification: Radiology (imaging)

Requests for an X-ray or an ultrasound, what became of each, and the report (LE-716). DAK process: EMR.RAD. Traceability:
[traceability-radiology.csv](../dak/traceability-radiology.csv). No images are stored.

> Status: **first cut.** The list of examinations and all wording are proposals. The questions in section 8 are for the clinical
> lead and the MOH.

## 1. What it does

*Imaging* is a page of the patient chart, and *Imaging requests* is a list on the home page.

- **Request:** examination, side where it matters, clinical question, urgency, and for an X-ray the answer about a possible pregnancy.
- **Result:** done or not done. When done: time, where the film is kept, and the report, now or later.
- **Report:** findings, conclusion, limits of the examination, who read the images and when.
- The requester sees the tag *Report ready* in the chart. Nothing says that a report is normal, abnormal or critical.

## 2. Rules

The server checks each rule (`Imaging` in the `liberiaemr` module), and the page shows its words.

| Rule | Detail |
| --- | --- |
| A visit is open | A request is part of it. The result can come after the visit has ended |
| Side | Required for the examinations in the set `concept.imaging.sided-set` |
| Possible pregnancy | Required for the examinations in `concept.imaging.x-ray-set`, unless the client is recorded as male. **No age is used** (question 3). The answer is shown in the chart, on the work list and above the form of the person who does the examination. It stops nothing |
| The same examination again | Refused while the first request has no result, for the same side. *Both sides* includes each side. For *another part* the clinical question is compared too. When the open request is hidden, the message says so and does not name it |
| Cancelled | By whoever may request, with a reason, while no result is recorded |
| Not done | With a reason |
| Times | Not later than now. The examination not before the visit started, the report not before the examination |
| A report | Findings, conclusion, name and time are required. Limits are optional, and the page says *None stated* without them |
| A change | Needs a reason. The earlier version stays on the page with who, when and why. The first report of an examination recorded as done needs none, unless it changes the time of the examination. Another place of the film needs none then, and the first one stays in the earlier version. A report for the wrong client is changed to *Not done*, or to done without a report |
| Two people at once | Requests for one client are saved one after the other, and a merge of two records waits its turn as well. Whoever did not see the last result is refused and looks again |

Hidden sensitive values ([ADR 0016](../adr/0016-sensitive-values.md)): a request with a listed question or answer shows its urgency and state
only, and takes no result until a permitted user shows the values. Text that somebody typed is not searched.
Whoever requests the same examination again is told that a hidden request stands in the way, and can guess from that what it is for.

## 3. Work list

It holds each request without a result, and each examination that is done without a report: emergencies first, then the oldest. An urgency that
cannot be read counts as an emergency. **It has no pages and no limit**, so nothing is on a later page. It is read again every minute. When that
fails, it says that requests can be missing. An examination that is done without a
report stays on it until somebody reports it. A client who has died stays on it, with a tag. It does not show the clinical question or a report.

There is no list across facilities at central.

## 4. Where it is kept

One request is one **Imaging Record (request and report)** encounter, without a form. The result is one group of observations in that encounter, so a report
cannot belong to another request. The time of the group is the time of the examination, and the time of the findings is that of the report. A
change voids the group with the reason and adds a new one that names it as its previous version. There is no new table.

| Question | Variable (`concept.imaging.`) | Answers |
| --- | --- | --- |
| Examination | `examination` | X-ray: chest (CIEL 12), abdomen, pelvis, skull, cervical, thoracic and lumbar spine, shoulder, upper arm, elbow, forearm, wrist, hand, hip, thigh, knee, lower leg, ankle, foot, another. Ultrasound: abdomen, pelvis, pregnancy, kidneys and bladder, breast, another |
| Side | `side` | Left, right, both |
| Clinical question | `clinical-question` | Text |
| Urgency | `urgency` | Emergency (CIEL 1882), Routine |
| Possible pregnancy | `pregnancy` | Not pregnant, possibly, pregnant, not applicable, unknown (CIEL 1067) |
| Result | `result` | Group: `outcome` (done, not done, cancelled), `reason`, `findings`, `conclusion`, `limits`, `reporter`, `film-place` |

The OCL exports of the reference application were searched: they have CIEL 12 for a chest X-ray. Their hip X-rays (161332 to 161334) are for
two views and are not used. ⚠ The full CIEL and the MOH's collections were not searched, so the other terms are local. An examination is added in
`radiology-opd-ipd.csv` and its sets, without code. The name of that file matters: files without an order load by name, and this one needs the answers in
`queue_priority_and_status-national.csv`.

Encounters and observations are what sync already sends and what the audit log already records. **Nothing else writes them:** every other way to
save, change or delete one is refused for every user (`DoseWrites`, as for the [medication chart](medication-chart.md)). Merging two records of a client moves them along.

## 5. Who

| Role | Reads | Requests (*Request Imaging*) | Records and reports (*Report Imaging*) |
| --- | --- | --- | --- |
| Clinician, Physician Assistant | Yes | Yes | Yes |
| Nurse, Facility in-charge, Systems Administrator | Yes | No | No |
| Others | No | No | No |

The approved matrix has no imaging row, and there is no radiographer role. A request repeats what the consultation found, so the records belong to
General Consultation. The two roles that request are those that order tests. They also report by default, because without a reporting role a request
would wait for nobody, and both can already write such a finding in a consultation. A role for radiographers needs General Consultation and *Report Imaging* (question 1).
At central the page is read only.

## 6. Options compared

Read from source on 1 January 2027.

| | Order basket by configuration | Community imaging apps | FHIR (`fhir2` 4.2.0) | Form and work list | **Own page, one encounter (chosen)** |
| --- | --- | --- | --- | --- | --- |
| Fits the pins | Yes: `orderTypes` of `esm-patient-orders-app` 12.3.4 | No, see below | Partly | Yes | Yes |
| Safety | No clinical question, side or pregnancy question, and none can be added. Only the examination and the priority are required | Differs; none asks about pregnancy before an X-ray | No rules | Cannot tell requesting from reporting. Two people can replace each other's answers | All rules on the server, in one transaction |
| Report and work list | None | Yes | None | To be built | Built |
| Offline at the facility | Yes | Yes | Yes | Yes | Yes: needs the facility server, not the internet |
| Sync | This order type is not proven | Own tables are not sent | As for orders | Sent | Sent |
| Access | The order rules know laboratory and medicines only | Own rules | As for orders | One right for all | Two privileges, in the module rules |
| Upgrades | Follows O3 | Follows other projects | Follows `fhir2` | Follows the form engine | Small; core services only |
| Size | Small, but incomplete | About 3,500 to 9,000 lines | More than the chosen one | About 1,500 lines | About 1,500 lines without tests |

- **`@openmrs/esm-radiology-app` 3.0.1-pre.121** still has the configuration of the seed application. **`@rwandaemr/esm-radiology-app` 3.1.2** needs framework 7.
- **`@kenyaemr/esm-imaging-orders-app` 4.0.8** is the most complete. It needs framework 9 (10 is pinned) and REST resources of that project for procedures and images.
- **`openmrs-module-radiology`** is at 0.1.2-SNAPSHOT for OpenMRS 2.0.
- **`fhir2` 4.2.0**: ServiceRequest reads test orders only, which the access rules treat as laboratory work.

An order would fit later exchange with other systems better. The records here have coded questions, so they can be turned into orders when a second order type is proven in sync and access.

## 7. Limits

- The DAK document also asks for scheduling, exposure and repeats, image quality, and that the requester confirms seeing a critical finding. None is built: questions 4 to 7.
- No printout, no attachment and no link to images. There is no message outside the chart when a report is ready.
- An answer about a possible pregnancy that comes after the request has no place. The request is cancelled and made again while it has no result (question 4).
- The times are shown in the time zone of the computer.
- Checks: `ImagingTest` (module; one transaction on H2), `src/imaging/imaging.test.ts` (chart package), `src/open-imaging/open-imaging.test.tsx` (reports package), and `qa/e2e/cypress/e2e/Imaging.cy.ts`.

## 8. Questions ⚠

For the MOH:

1. Who requests, who does the examination and who reports? Should there be a radiographer role, and what else may it read?
2. Should a Nurse request, and should a Midwife read and request an ultrasound in pregnancy? Midwives see nothing of this page now.

For the clinical lead:

3. From which age to which age is the pregnancy question asked? Now it is asked for everyone not recorded as male, with *not applicable* as an answer.
4. A possible pregnancy before an X-ray needs the clinician's decision in the DAK document. Who records it, and when? Now the answer informs only.
   Where does an answer go that is learnt or changes after the request, such as when the person who does the X-ray asks again?
5. What is a critical finding, who marks it, and how does the requester confirm having seen it? Until then the page marks nothing as critical and **does not replace the way the requester is told now**.
6. Are exposure, repeated images and image quality recorded, and how?
7. Is a report checked by a second person before it counts as ready?
8. Is the list of examinations right, and which need a side? Are *Emergency* and *Routine* enough?
9. May a colleague correct a report that somebody else wrote, and for how long? Now every holder of *Report Imaging* may, at any time.
