# Metadata specification: Appointments (EMR.K)

Implements DAK process EMR.K, Appointment Scheduling, with the pinned community parts:
appointments module 2.1.0 (Bahmni) and `@openmrs/esm-appointments-app` 11.1.0. Statements about
them below were read from their source at those versions.

> Status: booking and all attendance states work. **SMS reminders are not sent**: the
> gateway, the rules and the job exist, and both switches are off. See §5.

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

### 3.1 Cancelling after a death or the end of a pregnancy

Decided by the product owner on 1 January 2027, ⚠ **interim until the Ministry of Health confirms it** (§5.7, question 10).
Such an appointment would be listed as missed, and staff would call the family. The system therefore cancels it.

| Recorded | Cancelled |
| --- | --- |
| A death, anywhere that §5.2 lists, or the client is marked as deceased in registration | Every future `Scheduled` appointment of the client, of any service, also those booked by hand |
| The end of a pregnancy, as in §5.2, on or after the day of the booking | Future `Scheduled` **Antenatal Care** appointments only. Never Postnatal Care or another service |
| *Transferred out*, *Lost to follow-up*, antenatal programme completed | Nothing |

Rules:

- **Only what was booked before the record was entered.** An appointment that staff book afterwards stays: they may plan
  a new pregnancy, or know that the record is wrong. An appointment from a form still counts as booked before when
  the record was entered up to ten minutes earlier, because a form books in the background after it is saved.
- **In doubt, nothing is cancelled.** A missed cancellation is better than a pregnant woman who drops off the list. So the end
  of a pregnancy counts only if it was on or after the day of the booking, and if there is no antenatal visit on a later day.
  A delivery before the booking can be that of an earlier pregnancy, entered late. Completing the antenatal programme
  never counts alone: staff also complete an enrolment that was left open from an earlier pregnancy. What does count is a
  delivery, a loss, a labour or postnatal record, or the start of the labour or postnatal programme.
- **Once.** If staff put a cancelled appointment back to `Scheduled`, it stays, until something new is recorded. Correcting
  the date or a comment of the same record is not new.
- Never an appointment that has started or is over, and never one that is `CheckedIn`, `Completed`, `Missed`, `Requested` or
  already `Cancelled`.
- **A record made by mistake.** When it is voided, or the client is no longer marked as deceased, the system restores what it had
  cancelled for it, also bookings by hand, because the appointment's history says exactly which those are. It restores
  nothing that staff cancelled, that staff changed since, that is over, or when staff have booked the client for the same service
  again. The same happens when an antenatal visit on a later day shows that she is pregnant. **Staff should look at the client's appointments after correcting such a record**, and tell the client.
- **No reason is shown.** The appointment says only *Cancelled*. Its history says *Changed automatically by the system*. The
  log has two counts and no client.

`AppointmentCleanup` is called by the scheduled task *LiberiaEMR Appointment Clean-up* every ten minutes, on every server,
whether or not reminders are on. It reads the records with the same code as the reminders (`ReminderOutcomes`).

**Why a task and not a listener.** A death can be recorded as an answer, a programme state, an enrolment or a mark on the
client, so a listener would have to follow four kinds of records, and would miss whatever is written to the database
without an event or while it fails. The task looks at what is there. It makes up for what it missed, and saving a form
takes no longer. The price is up to ten minutes' delay. A reminder is not affected: it checks the records itself (§5.2).

**At the same time as others.** The task and the form bookings (§4) take turns. Each appointment is a transaction of its own:
its row is locked, and the appointment and the records are read again before it is changed.

**Volumes.** The list of future appointments reads the whole appointment table, because the module has no index on the
date. The records are read for 500 clients at a time, by the indexes of core. On MariaDB 10.11 with 200,000 appointments, 4,000
of them in the future, 400,000 encounters and 4 million observations (made-up data), a run took about one second.

Known limits:

- When somebody was marked as deceased, or a programme was closed with a death, is not stored. The last change of the
  person or the enrolment is used. Editing either later can therefore cancel, once, an appointment that staff had booked on purpose.
- A record counts from when it was first entered. One that was entered elsewhere before the booking, and arrives
  later, cancels nothing. Today no such records arrive at a facility: sync goes from the facility to central.
- A pregnancy that ended before the booking, when whoever booked did not know it, cancels nothing. Staff cancel by hand.
- A record of an earlier pregnancy that is entered late **with the day of entry** instead of its own, or a postnatal enrolment
  opened late with that day, looks like the end of this one, and cancels. Staff can put the appointment back.
- After two records are merged, what comes from the other record as an answer counts as new, and cancels. A delivery that
  is known only from an encounter keeps its own time. Appointments of the merged-away record are left alone; the module
  does not show them.
- An appointment from a form that was deleted while the appointment was cancelled is restored too, if the record is then
  voided.
- A date that is edited on a form after the record was entered books a new appointment, which stays.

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
  the new date is booked separately. An edit that keeps the date changes nothing. A date that is edited several
  times in a row still moves the one appointment, wherever the earlier edits had left it.
- **Merging two records keeps the next visit.** It is booked again for the record that is kept,
  because the module does not show appointments of the merged-away one.
- **Clearing the date, or deleting the form, cancels the appointment** that the form made, if it is still
  `Scheduled` **and the system changed it last**. If staff changed it last, such as its provider or comment, they have
  made it their own, and it stays: cancel it by hand if it is not needed. Never a booking by hand: forms book as the system's own user. Never another form's: an
  appointment is cancelled only if the client's other forms need fewer of them for that time and service.
  In doubt it stays.
- **Restoring the form restores the same appointment**, unless staff or the clean-up (§3.1) had cancelled it, or its day
  is over.
- A date before today books nothing: the form was entered late.
- ANC Follow-up Visit records it too since v1.3 (LE-346), and books the same way as ANC initial.
- Antenatal Follow-up Attempt records it when a woman is re-booked (LE-671,
  [antenatal-followup.md](antenatal-followup.md)).
- Mother PNC and Newborn PNC record it since v1.2 (LE-700). There it is optional, and a blank date books
  nothing ([mch.md](mch.md), *Return date on the postnatal forms*).

Known limits:

- If staff moved the appointment by hand first, a later edit of the form date books a second one, and
  clearing the date does not cancel it.
- An appointment whose form was deleted, or whose date was cleared, before this was built (January 2027)
  is still Scheduled. Cancel it by hand.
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
| Mother PNC (1.2), Newborn PNC (1.2) | Return date, optional | **Postnatal Care**, on the record of the mother or of the baby |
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
- **No immunization booking comes from a form.** The immunization form saves its return date on another concept.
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

## 5. SMS reminders: built, and off

**No message goes to a client** until an administrator of a facility server turns on both the gateway and the
job, and there is an account with a provider. The parts:

| Part | State |
| --- | --- |
| Gateway: sends an SMS through a provider that a setting chooses | Built and **off**. [ADR 0017](../adr/0017-sms-gateway.md), [runbook](../runbooks/sms-gateway.md) |
| Rules: the client's answer, the decision whether a reminder may go, and its text | Built, interim. §5.1 to §5.4 |
| Job: finds the appointments and calls the other two | Built and **off**, interim. §5.5 |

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
| `CARE_ENDED` | A record says that the client has died, or, for Antenatal Care, that the pregnancy is over. See below |
| `NO_PHONE` | No number, or two different ones |
| `CHECK_FAILED` | Something could not be read |

**`CARE_ENDED`.** Several forms record a death or the end of a pregnancy and neither mark the client as deceased
nor cancel the appointment themselves. The clean-up does that (§3.1), within ten minutes. A family must not get a
reminder in between, or for an appointment that the clean-up leaves, so one record is enough, whoever wrote it. The count
does not say which it was. A record made by mistake is voided, and then no longer counts.

| What is recorded | Where | Stops |
| --- | --- | --- |
| Died | Any coded answer *Deceased* (CIEL 159) or *Maternal death*: antenatal follow-up attempt, OPD, discharge summary, emergency, HIV care, kangaroo care | Every service, whatever the date |
| A cause of death | Any answer to the cause of death question | Every service, whatever the date |
| The Death Notification form | Any saved one that is not voided ([vital-records.md](vital-records.md)) | Every service, whatever the date |
| Died, in a programme | A state (nutrition, NCD, kangaroo care) or an outcome | Every service, whatever the date |
| *She has delivered*, *Pregnancy loss* | Antenatal follow-up attempt | Antenatal Care, from the earlier day |
| Labour, delivery, partograph or postnatal record | Any encounter of these types, and the older postnatal form | Antenatal Care, from the earlier day |
| Birth outcome, stillbirth included. The day is the date of birth of that baby where the form asks it | Third stage of labour, Birth Record, or any other form | Antenatal Care, from the earlier day |
| Labour or postnatal programme started | Programmes | Antenatal Care, from the earlier day |
| Antenatal programme completed, with no other antenatal enrolment that is open or was started later | Programmes | Antenatal Care, from the day of the booking |
| *Transferred out*, *Lost to follow-up* | Antenatal follow-up attempt | Antenatal Care, from the day of the booking. A later booking means that she came back |

*The earlier day* is that of the last antenatal visit or that of the booking, whichever comes first. So a record from
before the booking also counts when it is after the last visit. This is wider than for cancelling (§3.1), because a
reminder too few does less harm than one after a loss. One consequence: a woman who is booked by hand
for a new pregnancy is not reminded before her first antenatal visit if an earlier pregnancy ended after her last one.
Records on the baby's chart do not count for the mother. What is written only as free text or as a diagnosis, such as an
abortion, is not found.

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

Bookings from the antenatal forms are Antenatal Care ones and those from Mother PNC are Postnatal Care ones (§4.1),
so they may be reminded. A baby's are not: a client under 18 gets no message. Antenatal bookings made before that
change are Outpatient ones and are not, until the form moves them. The other forms book services that are
not on the list.

### 5.4 The message

`liberiaemr.reminders.messageTemplate`: *You have an appointment at {facility} on {date} at {time}.*

- `ReminderText` fills in these three and refuses any other wording: a missing or unknown part, a letter
  outside plain English, or a text too long for one SMS of 160 characters. Then nothing can be sent.
- The facility is the one this server belongs to, never the clinic or ward that was booked: *Maternity*
  would name the service. A long name is cut.
- Date and time are Liberia's: *Mon 11 Jan 2027*, *9:05 AM*. A form booking without a time is at 8:00 AM.
- The fixed words are free text. Whoever changes them must not write a service into them.

### 5.5 The job that sends

Decided by the product owner on 1 January 2027, ⚠ **interim until the Ministry confirms**: the facility server
sends, one day before the appointment, in the daytime, and the job is off until there is a provider account.

`ReminderSender` is called by the scheduled task *LiberiaEMR Appointment Reminders* every ten minutes. Settings of
an administrator, in Liberia's time. A value that is not valid stops the job; it is not replaced by a guess.

| Setting | Default | Meaning |
| --- | --- | --- |
| `liberiaemr.reminders.enabled` | `false` | Only `true` turns it on. The gateway has a switch of its own |
| `liberiaemr.reminders.daysBefore` | `1` | 1 to 7 |
| `liberiaemr.reminders.sendFrom`, `.sendUntil` | `09:00`, `17:00` | The sending window. Within 06:00 to 22:00, because Orange's terms for Liberia allow no message at night. The last one starts before 21:55 |
| `liberiaemr.reminders.minimumHoursBefore` | `12` | The latest useful time: nearer to the appointment than this, the reminder is dropped. 0 to 12 |

**Who is due.** Everybody with a Scheduled appointment on the target day. Each call makes the list anew. Right before
each message the appointment and the client are read again, and §5.2 decides.

**Never twice.** The gateway sends at most one message for a key, here `reminder:<appointment uuid>:<date>`. The key
is in the database, so a restart, a second run or two threads change nothing.

| Case | What happens |
| --- | --- |
| Moved to another day | A reminder for the new day, none for the old one. If the old one had gone out, the client gets a second message, because the first is now wrong |
| Moved to another time on the same day | No second message. It would use the same key |
| Cancelled, missed, voided | None |
| Several appointments of one client that day | **One message**, for the first that may be reminded: the client comes once, and each message costs. Staff tell the client about the others |
| The client says No, or the number is corrected | It counts from the next call, also for a message that had to wait |
| The provider says "later", or a limit is reached | Offered again inside the window. After it, given up |
| The outcome is not known, or the provider refused | Never offered again |
| The server was off | Made up for on the same day, while the window is open. Never on the day of the appointment |
| Booked today for tomorrow | Reminded today, even if the booking was an hour ago (question 4) |

**Where it runs.** Only where `LIBERIAEMR_INSTANCE_ROLE` is `facility`. Central never sends, whatever its settings say.
Appointments are not synced. What would happen if they were is out of scope: every server that holds an
appointment would then hold it as its own, so this must be decided before they sync.

**Half set up.** When the job is on but something is missing, nothing is sent. The state names what is missing, and
the log says it once a day. When the job is off, a call reads its settings from the cache and stops.

**Counts.** `GET /ws/rest/v1/liberiaemr/sms/reminders`, with *Manage SMS Gateway*, gives the settings, what is missing, and
for each of the last seven days how many clients were due, how many messages the provider accepted, how many
may have been sent, and the others by reason. No name, number or appointment. The reasons are those of §5.2, those of
the gateway, and:

| Reason | When |
| --- | --- |
| `TOO_LATE` | Nearer than `minimumHoursBefore` |
| `WINDOW_ENDED` | The window closed first |
| `SWITCHED_OFF` | The job or the gateway was turned off while the list was being sent |
| `LIMIT_REACHED`, `TRY_LATER` | Still waiting for the gateway's limit or the provider when the window closed |
| `TEXT_NOT_USABLE` | The appointment is at a place outside this facility, or the text cannot be written |

The counts are kept in memory. After a restart the open day is counted again, and earlier days are gone. The log
keeps one line a day with the totals, without reasons. An appointment that is cancelled after its reminder leaves the
count; the gateway's records keep the message.

**For developers.** The scheduler runs the task as the daemon: no user, every privilege, a session of its own. So
it uses no proxy privileges. Reading and deciding are one short transaction for each appointment, and it is over
before the gateway waits for the provider. The appointments module's own searches are not used: one
stops at the page size of REST, without a warning, and the other goes by the end of the appointment.

### 5.6 Why not the module's own reminders

The appointments module has a reminder task and two switches (`sms.enableAppointmentReminderSMSAlert`,
`sms.enableAppointmentBookingSMSAlert`). Both stay off, and neither uses our gateway. It needs Bahmni's
*communication* module, which is not in this distribution. It checks no consent, its standard text holds the
client's name, identifier and service, it reads the number from an attribute we do not have, it stops at the
first client without a number, and it writes dates in the zone `sms.timezone`, by default `IST`.

Until the job is turned on, the date is written on the client's card, as EMR.K describes. The acceptance test
"a reminder fires on a test number" stays open.

### 5.7 Questions for the Ministry of Health

1. Are the six rules in §5.1 right? What do the Act and the Ministry ask of consent: the wording, whether a
   spoken answer is enough, how long it is valid, and how a client can stop the messages?
2. **Immunization clients are children, so there are no immunization reminders.** May a parent or guardian
   agree for a child, and whose number is then used? May a client under 18 agree, for example a pregnant one?
3. Which services are sensitive? Is Family Planning to stay out? Is antenatal care acceptable?
4. Is one day before, between 09:00 and 17:00, right? Should a client who booked today for tomorrow be reminded
   at all? Is one message enough for several appointments on one day?
5. Is 23 a good limit when the birth date is estimated?
6. If the phone is shared, is the neutral message acceptable, or should there be none?
7. Is the English wording right, and are other languages needed?
8. When two records of a client are merged and only one has a Yes, the client is asked again. Is that right?
9. Records of one person at two facilities stay separate. Must a No at one facility count at the other?
10. **Decided for now** by the product owner (1 January 2027): when a death or the end of a pregnancy is recorded, the
    appointment is cancelled automatically (§3.1). Does the Ministry confirm this? Is it right that a death also
    cancels bookings by hand, that the end of a pregnancy cancels only Antenatal Care, and that *Transferred out* and
    *Lost to follow-up* cancel nothing? A delivery or loss from before the booking cancels nothing, because it can belong to an
    earlier pregnancy. Is there a rule that tells the two apart?
11. Is it right that each facility sends its own reminders? Who pays, and is there one account or one for each
    facility?

## 6. Tests

- `NextContactDateEventListenerTest`: one date gives one appointment, before and after edits, for the form's
  service; bookings from before the change; two forms for one day; a setting that cannot be used; a date that is
  removed, edited, edited twice or restored, with its events in either order, and what must not be cancelled, such as
  an appointment that staff changed last.
- `AppointmentCleanupTest` (§3.1): what each kind of record cancels and what it does not, bookings made afterwards, records
  that are corrected or voided, merged records, and changes at the same time. The appointment rows are in tables made
  for the test.
- `ReminderOutcomesTest`: each record that ends care, with real records, and what does not.
- `appointment-services.sh`: every encounter type and service in the setting exists and is active, every
  published form that books has been decided on, and no sensitive form is listed.
- `validate-content.sh`, section *appointment settings*: the four switches are off and defined
  once, and form bookings use an active service.
- `ReminderDecisionsTest`: every reason, ages around 18 with exact and estimated birth dates, servers in three
  time zones. `ReminderTextTest`: the text, its length and the wordings that are refused.
- `ReminderAnswerHistoryTest`: what is kept when the registration form changes an answer.
- `ReminderAnswerMergeTest`: the answers after a merge, in both directions.
- `ReminderSettingsTest`: the window, never at night, and values that are refused.
- `ReminderSenderServiceTest`: the job with a fixed clock, the real gateway and its table, and the provider `log`:
  never twice, a moved and a cancelled appointment, a later attempt, limits, central, half set up, and what is logged.
  The appointment rows are in a table made for the test.
- `validate-content.sh`, the same section: the service list, the wording and the two questions, and that the job is off.
- `SmsGateway.cy.ts`: the job is off on a running server, and its state needs the privilege. Sending is not tested
  there, because it depends on the time of day.
- `Appointments.cy.ts`: the answers over REST on a running server, and that a date on an antenatal form
  books Antenatal Care, moves when it is edited, and is cancelled when the form is deleted. Marking a client as
  deceased cancels a booking by hand when the clean-up runs.
