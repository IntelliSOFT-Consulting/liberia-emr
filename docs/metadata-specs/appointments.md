# Metadata specification: Appointments (EMR.K)

Implements DAK process EMR.K, Appointment Scheduling, with the pinned community parts:
appointments module 2.1.0 (Bahmni) and `@openmrs/esm-appointments-app` 11.1.0. Statements about
them below were read from their source at those versions.

> Status: booking and all attendance states work. **SMS reminders do not**: only the gateway for
> them exists, and it is off. See §5.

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
record it are ANC initial, Family Planning, OPD consultation, Sick Child Assessment, Cancer
Screening and Nutrition Programme Admission. Any later form that records this concept books too.

- Service: `liberiaemr.defaultAppointmentServiceUuid`, Outpatient Department, for every form.
  Status `Scheduled`, type `Scheduled`, 30 minutes, 08:00 when the form gives only a date, at the
  encounter's location if it is tagged *Appointment Location*. A form saved at any other place, such
  as an inpatient ward, gives an appointment with no location, for staff to fill in.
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
- Mother PNC and Newborn PNC record it since v1.2 (LE-700). There it is optional, and a blank date books
  nothing ([mch.md](mch.md), *Return date on the postnatal forms*). Their service should be Postnatal Care,
  which exists (§2). They book it once forms have their own service; until then they book the default.

Known limits:

- Clearing the date, or deleting the form, does not cancel the appointment. Cancel it by hand.
- If staff moved the appointment by hand first, a later edit of the form date books a second one.
- Two forms with a next-visit date for the same day give two outpatient appointments.
- Bookings are not sent to the clinic's own service (for example Antenatal Care). On the Family
  Planning form the date is a repeat pregnancy test, not a method review
  ([mch.md](mch.md), open item 24), so form and service do not map one to one.

## 5. SMS reminders: a gateway, but no reminders yet

**The gateway exists and is off.** The `liberiaemr` module can send an SMS through a provider that a setting
chooses: Orange, Africa's Talking, Twilio, Infobip, or another described by a template
([ADR 0017](../adr/0017-sms-gateway.md), [runbook](../runbooks/sms-gateway.md)). Only an administrator's test
message uses it. No message goes to a client.

**What a reminder still needs:**

- The consent of the client, recorded and checked. The gateway sends nothing unless its caller says that
  consent was given.
- A scheduled task that finds the appointments, checks consent, writes the text and calls the gateway once for
  each. EMR.K allows the message only with the client's agreement and without the service name.
- A decision which server sends, the facility or central. Appointments are not synced, so central does not have
  them today. The options are in the ADR.
- The hours in which messages may go out. Orange's terms for Liberia allow none from 22:00 to 06:00.

**The appointments module's own reminders stay off.** It has a task and two switches
(`sms.enableAppointmentReminderSMSAlert`, `sms.enableAppointmentBookingSMSAlert`), both fixed to off.
They do not use our gateway, and turning them on would not send reminders:

- Sending is done by Bahmni's separate *communication* module and an SMS service behind it.
  Neither is in this distribution.
- It reads the phone number from a person attribute named `phoneNumber`. Ours is *Telephone
  Number*.
- The reminder task stops at the first client with no phone number, so later clients are skipped.
- There is no consent check. The standard text contains the client's name, identifier and the
  service, and adds the provider's name.
- Dates are written in the time zone `sms.timezone`, whose default is `IST`.

Until reminders exist the date is written on the client's card, as EMR.K describes. The acceptance test "a
reminder fires on a test number" stays open.

## 6. Tests

- `NextContactDateEventListenerTest`: one date gives one appointment, before and after edits.
- `validate-content.sh`, section *appointment settings*: the four switches are off and defined
  once, and form bookings use an active service.
