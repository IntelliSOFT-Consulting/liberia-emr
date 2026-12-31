# Patch sidecar — esm-form-engine-app visit date

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-form-engine-lib`, bundled into `@openmrs/esm-form-engine-app` |
| Upstream PR | TODO. The fault is still in `@openmrs/esm-form-engine-lib` `5.0.1-pre.2871` (`EncounterDatetimeAdapter` in `src/adapters/encounter-datetime-adapter.ts`). This patch assumes a server on UTC, so upstream needs another form of it: the zone of the server is not known to the browser. |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`), which bundles library 4.2.2 |
| Why not configuration | The engine turns the date into a moment after the form has handed it over. A form cannot change what is sent. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release that sends and reads a visit date without a time as a day. Then delete this file, `distribution/frontend/patch-form-engine-visit-date.cjs`, its test, the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`, and its rules in `form-engine-reopened-rows.mjs` in `packages/esm-liberia-patient-chart-extension/src/immunizations/`. If patch 0018 goes first, change `fromDir` here. |
| Owner | Ken Omondi, until another is named |

## What goes wrong

The visit date of a form has no time on screen, but the engine holds it as a moment: the day that was picked, with the clock time at which the form was opened, in the time zone of the browser. The server keeps Africa/Monrovia, which is UTC. Where the two zones are on different days, the day changes (LE-684):

- In Nairobi between 00:00 and 03:00, a visit date of 5 December is saved as 4 December.
- A visit saved in Liberia after 21:00 opens in Nairobi with the next day. Picking the right day there moves the visit to the day before.
- In New York from 19:00 (20:00 in summer), a picked date is saved as the day after.

A browser on Liberia's time is not affected. Neither is any other date question of our forms, in any zone: the engine sends those as a plain day such as `2026-12-05`, and the server returns them so.

## What the patch does

A visit date without a time holds the day and clock time of the server, whatever the zone of the browser, and is changed back when it is sent.

- The day that was picked is the day that is saved and the day that is shown again.
- The form opens with the day it is in Liberia. The checks that compare days (vaccine ages and intervals, contact schedule, gestational age, return dates) use that same day.
- A visit date that nobody changes is sent as before: not at all for a new visit, and the saved moment for a reopened one.
- On UTC both steps return the moment they were given, so nothing changes in Liberia, and saved visits show the same day as before.
- A visit date with a time (Emergency Assessment) stays an exact moment.

## Limits

- The zone of the server is assumed to be UTC. `form-dates.test.ts` fails if the compose files change it.
- West of UTC, the clock time that goes with a picked day is earlier than the real one. When today is picked again, the server can refuse the visit as earlier than the start of the patient's visit. A form opened there while Liberia is already on the next day shows the day before; if it is not changed, the server sets the right time.
- Between 00:00 and 03:00 in Nairobi, today's date cannot be picked: that day has not begun in Liberia.
- Visits already saved with the wrong day are not repaired.

## Build safety

- The adapter must be found once in each of two files, `5708.js` and `main.js`. Anything else fails the build before any write.
- The lock string `__liberiaEmrVisitDate` makes a second run throw.
- The directory is renamed from `-liberia6` to `-liberia7`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-form-engine-visit-date.test.cjs`.
- `form-dates.test.ts` in the patient chart extension runs every date question of our forms with this rule in the library, in browsers in Monrovia, Nairobi and New York.
