# Metadata specification: referral to another facility

First part of DAK process EMR.L (LE-648): one form, *Referral* v1.0, for a client sent to another
facility and for the feedback that comes back. Implemented in
`content-packages/content-liberia-national/`, because several programmes refer.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: data elements LBR.REF.DE and EMR.L.NDE1 to NDE3, traced in
[`../dak/traceability-referral.csv`](../dak/traceability-referral.csv).

## 1. Form

The form has its own encounter type, *Referral*. Variables are under `concept.national.referral-*`
unless written as CIEL.

| Question | Saved as | Required |
| --- | --- | --- |
| Date of referral | encounter date | Yes |
| Urgency: routine, emergency | `urgency`; the queue priorities Routine (local) and Emergency (CIEL 1882) | Yes |
| Direction: up, down, sideways | `direction` | Yes |
| Receiving facility | `receiving-facility`, text | Yes |
| Contact person; contact phone number | `contact-person`, `contact-phone` | No |
| Reason for referral | CIEL 164359, text | Yes |
| Clinical summary | `clinical-summary` | No |
| Treatment given before referral | `treatment-given` | No |
| Transport: ambulance, other facility vehicle, client or family | `transport` | No |
| **Feedback:** accepted, yes or no | `accepted`; CIEL 1065, 1066 | No |
| Date the client arrived | `arrival-date` | No |
| Received by: name, position | `receiver-name`, `receiver-position` | No |
| Actions taken or services provided | `services-provided` | No |
| Outcome and feedback | `outcome`, text | To close |
| Date the referral was closed | `closed-date` | To close |

- Name, record number, age and sex are on the chart and are not asked. The referring provider is the
  person who saves the form.
- The transport answers are the three ways of travelling that the DAK process describes.
- Arrival and closing cannot be in the future or before the referral. Closing cannot be before arrival.
- *Not accepted* does not block an arrival date: an emergency can arrive without being accepted.
- A move to another service in the same facility is not a referral. The form says so.

### Receiving facility is text

The pinned form engine can search locations, but that is not reliable here:

- a facility holds only its own locations. The Master Facility List is loaded at central only
  ([ADR 0009](../adr/0009-mfl-facility-locations.md), decision 2);
- on an ordinary question the engine saves the location's UUID as text, so the chart would show a
  code instead of a name.

The form asks for the name as written on the Master Facility List. Nothing checks it, so spellings will
differ and referrals cannot yet be counted by facility. A new form version can offer a list once
facilities hold one.

## 2. Closing the loop

Feedback is **a section of the same form**, not a second form.

- **It always belongs to the right referral.** A client can have two open referrals. A second form has
  no link to the first, so staff would have to say which one it answers.
- **No visit is needed.** News often comes days later by phone or on a returned slip, when the client is
  not there. A new form needs an active visit, and starting one would count an attendance that did not
  happen. Editing uses the visit the referral was made in, even after it has ended.
- **Editing has no time limit.** `encounterEditableDuration` is not set, and its default is no limit.

To add feedback: chart, **Visits**, **All encounters**, find the Referral, **Edit this encounter**.

The DAK says the receiving facility enters acceptance and arrival. Facilities do not see each other's
open records today, so the **referring** facility enters what it is told.

A referral is **open** until it has an outcome and a closing date. The form asks for both together. A
client who never went has no arrival date, but the referral can still be closed. Nothing closes a
referral automatically. The DAK's follow-up times are only *Proposed* and are not built.

Limits:

- Whoever adds feedback is added to the encounter as a second provider. Each answer keeps its own
  author and date.
- The person adding feedback can also change the referral itself. OpenMRS keeps the earlier answer.
- Open referrals across clients are listed on the home page (section 3). Feedback is still added in the chart.

## 3. Open referrals list

The home page has an **Open referrals** dashboard (LE-667): one list across clients, so that staff can see
which referrals still need feedback.

**Open** means a *Referral* encounter that is not voided and does not hold **both** an *Outcome and
feedback* and a *Date the referral was closed*. Voided answers do not count.

- It leaves the list when the feedback closes it, and returns when either answer is removed or voided.
- *Not accepted*, an arrival date or any other feedback alone does not close it.
- A client with two open referrals is listed twice.
- A voided client is left out. After a merge, the referral is listed under the record that was kept.
- A client who has died stays, marked *Deceased*, until someone closes the referral.

| Column | From |
| --- | --- |
| Client, identifier | preferred name and preferred identifier; the name opens the chart at Visits |
| Date of referral, days open | encounter date; whole days up to today on the server |
| Urgency, receiving facility | the form |

The reason for referral, the clinical summary and the contact are **not** shown; they are in the chart.
The list sorts by days open (longest first, the default) or by urgency. It has no reminder, limit or
colour for age.

**Who sees it.** The same rule as the chart, asked of the same code
([module-access-enforcement.md](../security/module-access-enforcement.md), *A list read with SQL*). The
link is shown to holders of `Manage General Consultation`. A Clinician may read referrals but does not
hold it, so has no link.

**Where.** Each facility lists the referrals recorded at its own locations, as the indicator reports do,
and any saved with no location. Central has no such list, as it has no patient queues.

**Why this way.** Three options were compared:

| Option | Result |
| --- | --- |
| A row report in the reports app | No. The report data is refreshed every 30 minutes at a facility, so a closed referral would stay listed. Reports are aggregates only (ADR 0010) and need `Export National Report`, which no clinical role holds |
| Patient lists | No. A list holds clients, not referrals: no urgency, destination or days open, and a client appears once. Someone, or a job, would have to add and remove them. No clinical role holds the privilege today |
| A read-only endpoint and a page | **Chosen.** One query on the live records, always current, with the chart's access rule. Nothing is stored |

## 4. Other referral fields

| Where | What it records | Relation to this form |
| --- | --- | --- |
| OPD Consultation Form | Outcome *Referred*, destination (required), reason | Unchanged. It records the result of the visit. Fill in this form as well. The two are not linked, so the destination and reason are typed twice |
| Registration, *Referral Details* | A client referred **to** this facility | Unchanged. This form is for clients sent out |
| Triage | The sign *External referral* | Unchanged |
| Mother PNC (national) | *Referral Complication*, text | Unchanged |
| Cancer screening | Follow-up action *Referral* | Unchanged. Use this form for the details |

This form does not reuse the OPD destination concept. It is described as a *facility or service*, and it
is in a package that loads after the national one. Count referrals by the *Referral* encounter type;
adding the OPD outcome would count the same client twice.

## 5. Printed letter

**Not included.** The `patientdocuments` module already shipped can print a saved form as a PDF from the
encounter list (*Print this encounter*). Two things are missing:

1. No role holds `App: Print encounter forms`. Granting it is an access decision, and it covers every
   form, not only this one.
2. The national print settings hold only the logo. The client's name, identifier, facility and date are
   off until they are switched on in `jsonkeyvalues/patientdocuments-national.json`.

That is the smallest option. The page would still show the empty feedback section, and would name the
person who printed it but not the referring provider. It has no space for a signature. A proper letter
needs a custom stylesheet or a small module change.

## 6. Concepts

⚠ **Terminology owner.** CIEL 164359 was read from the SOAP export that `content-common` ships. CIEL
1065, 1066 and 1882 are already in use. Those exports have no fitting term for the concepts in
`concepts/referral-national.csv`, so they are local and unmapped: direction, urgency, receiving
facility, contact, clinical summary, treatment before referral, transport, acceptance, arrival,
receiver, services provided, outcome and closing date. CIEL 1272 *Referrals ordered* lists services,
not facilities, and does not fit.

## 7. Access

⚠ The approved module matrix has no referral row. The form and its encounter type belong to **General
Consultation**. No role or privilege changed.

| Role | Referral form |
| --- | --- |
| Nurse, Physician Assistant, Facility in-charge, Systems Administrator | Read and write |
| Clinician | Outside the matrix; ordinary OpenMRS checks |
| **Midwife** | **None. Cannot open, write or read a referral** |
| Registrar, Lab Technician, Pharmacist, Finance | None |

**Midwives refer women in labour, and the DAK names them for this process.** Until the MOH decides, a
midwife must ask one of the roles above to record it, or use the paper slip.

The alternative is the **ANC** module, which Nurse, Midwife, Physician Assistant, Facility in-charge and
Systems Administrator all write. It was not chosen because midwives would then read the clinical summary
of every referred client, including general outpatients, whose consultations they cannot open today. The
change is one word on two lines of `ModuleRecordClassifier`, and it applies to referrals already saved.

## 8. ⚠ Open items

For the MOH:

1. Who may write and read referrals (as Q56 to Q58 and Q111 ask for other forms)? **Midwives cannot
   today.** Should referral have its own row in the matrix?
2. Which roles may print, and what must the letter show?
3. Should facilities hold the Master Facility List, so that the receiving facility can be chosen?

For the clinical team and facilities:

4. Are *up*, *down* and *sideways* understood as a higher, lower and same level of care?
5. Must the clinical summary, treatment given, transport or contact be filled in, always or only for an
   emergency? All are optional.
6. Is the contact person at the receiving facility, as the form says, or someone else?
7. Is a list of outcomes wanted? It is free text, so it cannot be counted.
8. Who follows up open referrals, and after how long? The list shows days open and nothing more.
9. Must OPD staff fill in this form each time the outcome is *Referred*?
10. Must the diagnosis on referral be coded? It goes in the clinical summary today.
11. Is a referral number needed? Registration asks for one on arrival, but the DAK does not list one.
12. Should a referral of a client who has died stay on the open list until it is closed, as it does now?

## 9. Not covered

Electronic sending to another facility, clients referred in, internal moves between services, back-up
contraception, bookings, and the referral completion indicator.
