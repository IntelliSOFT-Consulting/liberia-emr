# Patch sidecar — picked dates in the community apps

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-patient-chart`, `openmrs/openmrs-esm-patient-management` (appointments) and `openmrs/openmrs-esm-dispensing-app` |
| Upstream PR | TODO, not reported yet. This patch assumes a server on UTC, so upstream needs another form of it: a plain day, or the zone of the server. |
| Component version patched | `12.3.4`: `esm-patient-programs-app`, `-conditions-app`, `-orders-app`, `-medications-app`, `-tests-app`, `-chart-app`, `-banner-app`, `-task-list-app`; `esm-appointments-app` `11.1.0`; `esm-dispensing-app` `1.11.1` (pinned in `distribution/distro.properties`) |
| Why not configuration | The apps turn the date into a moment themselves. No setting controls it. |
| Removal condition | Per app: bump it to a release that sends and shows a date without a time as a day, and delete its entry in `apps`. When none is left, delete this file, `distribution/frontend/patch-picked-dates.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. If the order patches (0010) or the dispensing patch (0013) go first, change `from` here. |
| Owner | Ken Omondi, until another is named |

## What goes wrong

A date that is picked without a time is midnight in the browser's time zone, and the apps send and read that moment. The server keeps Africa/Monrovia, which is UTC. A date picked in Nairobi is 21:00 of the day before on the server, at any hour (LE-686). A browser on Liberia's time is not affected.

West of UTC the day is saved right, but a date that was picked in Liberia is shown as the day before.

## What the patch does

A picked date is sent as midnight on the server, as a browser in Liberia already sends it, and is shown as that day.

| App | Dates sent | Also shown right |
| --- | --- | --- |
| Programs | enrolment, completion | form, both lists |
| Conditions | onset, end | form, both lists |
| Orders, tests | scheduled date of an order; the encounter date of drug orders that start on an earlier day | form, when an order is changed |
| Medications, orders | start date of a drug order, later or earlier than today | form, when an order is changed; list |
| Chart, banner | date of death ("Mark patient deceased") | banner |
| Tasks | due date | form, details, overdue mark |
| Appointments | date the appointment was issued | form |
| Dispensing | date of dispensing | form, history |

- A date with a time stays the exact moment. The form of a new enrolment opens with the present time, and keeps it unless another day is picked.
- A program enrolment, condition or appointment that is edited sends a date that nobody changed as it was saved.
- Just after midnight in Nairobi today's date has not begun in Liberia, and the server refuses a future date. The present moment is sent then, which is still the day before in Liberia. Scheduled orders and due dates may be in the future, so they keep the picked day.
- On UTC every step returns what it was given.

## Limits

- The zone of the server is assumed to be UTC. `form-dates.test.ts` fails if the compose files change it.
- Records already saved with the wrong day are not repaired. In Nairobi they still show the day that was picked. Correct them from a computer on Liberia's time.
- An old scheduled order from Nairobi that is changed there is sent with the day that Nairobi shows.
- A task keeps the day that the server holds. Before this patch, each edit in Nairobi moved it a day back.
- West of UTC, midnight on the server can be before the start of the patient's visit, and the server can then refuse a drug order for that day. An enrolment that starts "now" and is completed the next day can be refused in the same way in the evening.
- West of UTC, lists that this patch does not touch, such as the start of a drug order in the orders list and the time of death in the registration form, show the evening before. They do so today for dates picked in Liberia.

## Not patched

- Visit notes: the date is hidden unless the retrospective entry flag is on. Even then the app never sends a past date, so the note is saved with the present time. That is another fault.
- The FHIR immunization form (vaccination and next dose date) has the fault, but only a form of the demo content opens it.
- Stock (operation date, expiry date, role scopes, reports): has the fault, but reads and shows these dates in many places. It needs its own change.
- Fast data entry (session date) has the fault. So do the periods of the community reports app and the dates of the cohort builder, which are not saved in a patient's record.
- Not affected: birth date (sent as a plain day), allergies, vitals, attachments, billing, laboratory results (no date is picked), and dates with a time: visits, queues, appointments, procedures, and the date of death in the registration form.

## Build safety

- Every text must be found exactly as often as in the pinned app. Anything else fails the build with the name of the app and the text, before any app is written.
- The lock string `__liberiaEmrPickedDates` makes a second run throw.
- Each directory gets the next `-liberiaN` suffix, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-picked-dates.test.cjs`. Set `PACKED_APPS` to a directory with the unpacked npm packages of these apps, one directory per app, to run it on the real bundles too.
