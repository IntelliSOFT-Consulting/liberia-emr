# Metadata specification: Appointments (EMR.K)

Implements DAK process EMR.K, Appointment Scheduling, with the pinned community parts:
appointments module 2.1.0 (Bahmni) and `@openmrs/esm-appointments-app` 11.1.0. Statements about
them below were read from their source at those versions.

> Status: booking and all attendance states work. **SMS reminders are not sent**: the
> gateway and the rules for them exist, the gateway is off, and nothing uses it for clients. See §5.

## 1. Steps and states

| EMR.K step | Status or action | How |
| --- | --- | --- |
| Book | `Scheduled` | Appointments app, patient chart, or a next-visit date on a form (§4) |
| Reschedule | Stays `Scheduled`, new date | Edit the appointment. The app changes the same record; the module's audit table keeps the earlier version |
| Arrived, checked in | `CheckedIn` | **Check in** button. It starts a visit if none is active, then sets the status |
| Completed | `Completed` | **Check out** button, or **Change status**. ⚠ Both also end the client's active visit |
| Missed, no-show | `Missed` | Select the rows, **Change status**. Not automatic, see §3 |
| Cancelled | `Cancelled` | Cancel in the patient chart, or **Change status** |
| Walk-in | Appointment type `WalkIn` | Choose the type when booking. A client can also be seen with no appointment: start a visit and add them to the queue |

- The module also has `Arrived`, which the app does not offer. EMR.K "arrived" is `CheckedIn`.
- `Requested` and `WaitList` are not EMR.K states. `Requested` is taken off the edit form because
  such an appointment has no **Check in** button.
- **Allowed changes.** *Change status* and the buttons only move forward: Scheduled, then Checked
  in, then one of Completed, Cancelled or Missed. Going back to Scheduled needs the privilege
  `Reset Appointment Status`, which no LiberiaEMR role holds. The edit form does not apply these
  rules, so a user with `Manage Appointments` corrects a wrong status there.
- **Who can change a status.** It needs `Manage Appointments`: Nurse, Physician Assistant and
  Systems Administrator. ⚠ Registrar and Midwife can only view, following the approved access
  matrix, although EMR.K gives attendance to the registrar. For them **Check in** starts the
  visit and then reports that the check-in failed.

## 2. Services

`appointmentservicedefinitions/service_definitions-national.csv`. A service is what the client is
booked for; the location is chosen on each appointment from those tagged *Appointment Location*
(OPD and Maternity at each site).

| Service | Source |
| --- | --- |
| Outpatient Department, General Medicine service, Rehabilitation service | Already present |
| Antenatal Care, Postnatal Care, Family Planning | Added. The programmes of those names |
| Immunization | Added. The queue service of that name |

Duration, opening hours and daily limit are blank because no source gives them. Until they are
set, the user types the duration, any time of day is accepted, and the workload chart has no
limit line. The daily limit is only shown; the module does not refuse a booking above it.
Separate hours for each weekday cannot be set from the CSV.

The app **refuses** a booking that overlaps another one for the same client. EMR.K asks for a
warning; the app has no setting for this.

## 3. Marking missed and completed automatically

The module installs two daily tasks that run at midnight. Both are off
(`gp-appointments.xml`), and `validate-content.sh` fails if one is turned on.

| Setting | When on |
| --- | --- |
| `SchedulerMarksMissed` | Every past `Scheduled` appointment becomes `Missed`. **If the other setting is off, past `CheckedIn` appointments become `Missed` too** |
| `SchedulerMarksComplete` | Every past `CheckedIn` appointment becomes `Completed`. The visit is not ended |

Do not turn them on until all three are true:

1. The people who receive clients can check them in (§1). Otherwise a client who came, but whose
   appointment was left `Scheduled`, is recorded as missed.
2. The grace period is agreed (Component 7 says "to be agreed"). The task has none: an appointment
   is missed at the first midnight after it.
3. Both are turned on together, never `SchedulerMarksMissed` alone.

The app shows missed appointments day by day. A missed list across days with contact history
(EMR.K.FXNREQ.N3) is not available in the pinned versions.

## 4. Bookings from forms

`NextContactDateEventListener` in `modules/liberiaemr` books an appointment when an observation of
CIEL 5096 *Return visit date* is saved (`liberiaemr.nextContactDateConceptUuid`). The forms that
record it are in §4.1. Any later form that records this concept books too.

- Service: the form's own (§4.1). Status `Scheduled`, type `Scheduled`, 30 minutes, 08:00 when the form
  gives only a date, at the encounter's location if it is tagged *Appointment Location*. A form saved at
  any other place, such as an inpatient ward, gives an appointment with no location, for staff to fill in.
- **Editing the date moves the appointment.** Core saves an edited observation as a new one, so
  each edit used to add another appointment and leave the old one in place. The appointment is
  moved only while it is still `Scheduled`; one that was attended, missed or cancelled stays, and
  the new date is booked separately. An edit that keeps the date changes nothing.
- **Merging two records keeps the next visit.** It is booked again for the record that is kept,
  because the module does not show appointments of the merged-away one.
- A date before today books nothing: the form was entered late.
- ANC Follow-up Visit records it too since v1.3 (LE-346), and books the same way as ANC initial.
- Antenatal Follow-up Attempt records it when a woman is re-booked (LE-671,
  [antenatal-followup.md](antenatal-followup.md)).

Known limits:

- Clearing the date, or deleting the form, does not cancel the appointment. Cancel it by hand.
- If staff moved the appointment by hand first, a later edit of the form date books a second one.
- Two forms with a next-visit date for the same day give two appointments at 08:00, each for the
  form's service. The module saves both; only the app refuses an overlap (§2).
- If the service of an encounter type is changed in the setting later, an edit does not find the
  appointments already booked for the earlier service, unless that was Outpatient Department.

### 4.1 Which service a form books

Decided by the product owner on 1 January 2027: each form books its own service.
`liberiaemr.appointmentServiceByEncounterType` (`gp-appointment-services.xml`) names it by the
**encounter type** of the form, so it holds for every version of a form. An encounter type that is not
listed, a service that is missing or retired, or a setting that cannot be read gives
`liberiaemr.defaultAppointmentServiceUuid`, Outpatient Department, as before.

| Form (versions that book) | Date | Service |
| --- | --- | --- |
| ANC Initial Visit (1.2 to 1.6) | Return date | **Antenatal Care** |
| ANC Follow-up Visit (1.3 to 1.5) | Return date | **Antenatal Care** |
| Antenatal Follow-up Attempt (1.0) | New date agreed | **Antenatal Care** |
| Family Planning (2.0 to 2.3) | Repeat pregnancy test due | Outpatient Department, for now: see below (question 1) |
| OPD Consultation (1.0 to 2.4) | Follow-up date | Outpatient Department |
| Sick Child Assessment (1.0) | Follow-up date | Outpatient Department. There is no child health service |
| Nutrition Admission (1.0) | Next visit | Outpatient Department. There is no nutrition service |
| Discharge Summary (1.0, 1.1) | Follow-up date | Outpatient Department. The ward does not say which clinic |
| Cervical and Breast Cancer Screening (1.0) | Next screening date | Outpatient Department, on purpose: sensitive |

- **Sensitive forms.** The service is on the appointment lists, which roles outside the clinic also
  read. HIV, cancer screening and sexual health therefore never book a service that tells the reason.
  The HIV and SRH forms, like the NCD form, save a local date and book nothing at all.
- **Family Planning stays on Outpatient Department for now**, although the service exists. The date is a
  repeat pregnancy test, 21 days later, not a method review ([mch.md](mch.md), open item 24), and the
  service name would show on the same lists. To switch it on, in one reviewed change:
  1. In `gp-appointment-services.xml`, add the pair
     `"${var.encountertype.mch-family-planning.uuid}":"${var.appointmentservicedefinitions.family-planning.uuid}"`.
  2. In `scripts/validate/appointment-services.sh`, take `Family Planning Visit` off `DEFAULT`, and in its
     tests take out the case `family-planning-mapped`.
  3. Change the table above. Reminders do not change: the service is not on their list (§5.3).
- **No postnatal or immunization booking comes from a form.** The postnatal forms have no next-visit
  date, and the immunization form saves its return date on another concept.
- **Bookings from before this change** are Outpatient ones and stay so. When the date is changed on the
  form, the same appointment moves and gets the form's service; provider and location stay. It is not
  moved when another form of the client booked an Outpatient visit for the same time and only one is
  left: it may be the other form's, so the new date is booked separately.
- **Who can book.** Nothing changes: the listener books, not the user. A Midwife, who may only view
  appointments, gets the booking by saving the form.
- **What else differs by service.** Nothing today. No service has hours, a duration or a daily limit
  (§2), and the module's save checks only that there is a client and a service. Queues, patient flags and
  indicator reports do not read the service of an appointment.

Questions for the Ministry of Health:

1. Should the Family Planning form book the Family Planning service? Its date is a repeat pregnancy test,
   and staff outside the clinic would see the name on the lists. Until this is decided it books
   Outpatient Department.
2. Should there be services for child health, nutrition and NCD?
3. Should the postnatal forms have a next-visit date?

## 5. SMS reminders: the gateway and the rules exist, sending does not

**No message goes to a client.** Three parts are needed:

| Part | State |
| --- | --- |
| Gateway: sends an SMS through a provider that a setting chooses | Built and **off**. Only an administrator's test message uses it. [ADR 0017](../adr/0017-sms-gateway.md), [runbook](../runbooks/sms-gateway.md) |
| Rules: the client's answer, the decision whether a reminder may go, and its text | Built, interim. §5.1 to §5.4 |
| Scheduled task that finds the appointments and calls the other two | Not built. §5.5 |

### 5.1 Interim rules

Decided by the product owner on 1 January 2027. ⚠ **Interim, until the Ministry of Health confirms them.**
Sources: EMR.K, and EMR.A.NDE7 *SMS consent*, which is proposed. Liberia has a Personal Data Protection and
Privacy Act, approved on 9 March 2026. What it asks of consent must be confirmed.

1. The client is asked once, at registration: *May we send you appointment reminders by SMS?* Yes, No or
   Not asked. No answer counts as Not asked, and means no message.
2. Staff can change the answer at any later visit. Who changed it, and when, is kept.
3. *Is this phone shared?* is asked too. The message is the same whatever the answer.
4. The message holds the facility, the date and the time. No name, service or reason.
5. No reminder for HIV or another sensitive visit.
6. No reminder for a client under 18.

The questions, their answers and how the history is kept: [registration.md](registration.md).

### 5.2 May this reminder be sent?

`ReminderDecisions` in `modules/liberiaemr` answers for one client and one appointment. The first rule that
is not met gives the reason. Anything missing or unreadable is a no.

| Reason | When |
| --- | --- |
| `APPOINTMENT_NOT_SCHEDULED` | The status is not Scheduled, or the appointment is voided |
| `APPOINTMENT_NOT_AHEAD` | It has started or is over |
| `DIFFERENT_PATIENT` | It is not this client's |
| `PATIENT_VOIDED`, `PATIENT_DEAD` | The record says so |
| `SERVICE_NOT_ALLOWED` | The service is not on the list (§5.3), or there is none |
| `BIRTH_DATE_UNKNOWN` | There is none, or it is after the appointment |
| `UNDER_18` | On the day of the appointment, in Liberia's time zone |
| `AGE_UNCERTAIN` | The birth date is estimated and gives an age under 23 |
| `REFUSED`, `NOT_ASKED` | The client's answer. With two answers, both must be Yes |
| `NO_PHONE` | No number, or two different ones |
| `CHECK_FAILED` | Something could not be read |

An estimated birth date counts from 23, not 18: guessed ages are often rounded to a multiple of five. The
margin is ours (question 5).

### 5.3 Services

`liberiaemr.reminders.allowedServiceUuids` (`gp-appointment-reminders.xml`) lists the services that may be
reminded. A new service is not reminded until it is added.

| Service | On the list | Why |
| --- | --- | --- |
| Antenatal Care, Postnatal Care, Rehabilitation service | Yes | The name says what the visit is, and it is not named as sensitive |
| Immunization | Yes | In practice only for adults: a child is under 18 |
| Family Planning | No | Sensitive, for now |
| Outpatient Department, General Medicine service | No | Any visit can be booked there, also a sensitive one |

Bookings from the antenatal forms are Antenatal Care ones (§4.1), so they may be reminded. Those made before
that change are Outpatient ones and are not, until the form moves them. The other forms book services that are
not on the list.

### 5.4 The message

`liberiaemr.reminders.messageTemplate`: *You have an appointment at {facility} on {date} at {time}.*

- `ReminderText` fills in these three and refuses any other wording: a missing or unknown part, a letter
  outside plain English, or a text too long for one SMS of 160 characters. Then nothing can be sent.
- The facility is the one this server belongs to, never the clinic or ward that was booked: *Maternity*
  would name the service. A long name is cut.
- Date and time are Liberia's: *Mon 11 Jan 2027*, *9:05 AM*. A form booking without a time is at 8:00 AM.
- The fixed words are free text. Whoever changes them must not write a service into them.

### 5.5 For the task that will send

```java
ReminderDecision decision = decisions.decide(appointment.getPatient(), appointment);
if (decision.isAllowed()) {
    String text = reminderText.forAppointment(appointment); // throws when it cannot be written safely
    gateway.send(new SmsRequest(SmsPurpose.APPOINTMENT_REMINDER, "reminder:" + appointment.getUuid() + ":" + date,
        decision.getPhoneNumber(), text, SmsConsent.given()));
}
```

- Decide right before sending, not when the list is made: the client may have changed the answer.
- After a merge of two records with different answers, the merged one says No or Not asked, never Yes
  ([registration.md](registration.md), section 3). The caller has nothing to do for this.
- Count the reasons. Never log one next to a client or an appointment: `REFUSED` is the client's answer.
- One reminder for each appointment and date: the gateway sends at most one message for a key.
- Still to decide: which server sends. Appointments are not synced, so central does not have them today. The
  options are in the ADR.
- Still to decide: the hours in which messages may go out. Orange's terms for Liberia allow none from 22:00 to
  06:00.

### 5.6 Why not the module's own reminders

The appointments module has a reminder task and two switches (`sms.enableAppointmentReminderSMSAlert`,
`sms.enableAppointmentBookingSMSAlert`). Both stay off, and neither uses our gateway. It needs Bahmni's
*communication* module, which is not in this distribution. It checks no consent, its standard text holds the
client's name, identifier and service, it reads the number from an attribute we do not have, it stops at the
first client without a number, and it writes dates in the zone `sms.timezone`, by default `IST`.

Until reminders are sent, the date is written on the client's card, as EMR.K describes. The acceptance test
"a reminder fires on a test number" stays open.

### 5.7 Questions for the Ministry of Health

1. Are the six rules in §5.1 right? What do the Act and the Ministry ask of consent: the wording, whether a
   spoken answer is enough, how long it is valid, and how a client can stop the messages?
2. **Immunization clients are children, so there are no immunization reminders.** May a parent or guardian
   agree for a child, and whose number is then used? May a client under 18 agree, for example a pregnant one?
3. Which services are sensitive? Is Family Planning to stay out? Is antenatal care acceptable?
4. When is a reminder sent: how many days before, and at what time of day?
5. Is 23 a good limit when the birth date is estimated?
6. If the phone is shared, is the neutral message acceptable, or should there be none?
7. Is the English wording right, and are other languages needed?
8. When two records of a client are merged and only one has a Yes, the client is asked again. Is that right?
9. Records of one person at two facilities stay separate. Must a No at one facility count at the other?

## 6. Tests

- `NextContactDateEventListenerTest`: one date gives one appointment, before and after edits, for the form's
  service; bookings from before the change; two forms for one day; a setting that cannot be used.
- `appointment-services.sh`: every encounter type and service in the setting exists and is active, every
  published form that books has been decided on, and no sensitive form is listed.
- `validate-content.sh`, section *appointment settings*: the four switches are off and defined
  once, and form bookings use an active service.
- `ReminderDecisionsTest`: every reason, ages around 18 with exact and estimated birth dates, servers in three
  time zones. `ReminderTextTest`: the text, its length and the wordings that are refused.
- `ReminderAnswerHistoryTest`: what is kept when the registration form changes an answer.
- `ReminderAnswerMergeTest`: the answers after a merge, in both directions.
- `validate-content.sh`, the same section: the service list, the wording and the two questions.
- `Appointments.cy.ts`: the answers over REST on a running server, and that a date on an antenatal form
  books Antenatal Care and moves when it is edited.
