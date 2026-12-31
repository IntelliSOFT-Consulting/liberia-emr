# Patch sidecar — esm-form-engine-app refused values

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-form-engine-lib`, bundled into `@openmrs/esm-form-engine-app` |
| Upstream PR | TODO for faults 1 and 3 below. Fault 2 is fixed in `@openmrs/esm-form-engine-lib` `5.0.1-pre.2871` (`processObsGroup` in `src/processors/encounter/encounter-processor-helper.ts`). |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`), which bundles library 4.2.2 |
| Why not configuration | A form cannot tell the engine to look at a field again when another field changes. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release whose library has the three rules. Then delete this file, `distribution/frontend/patch-form-engine-refused-values.cjs`, its test, the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`, and its rules in `form-engine-reopened-rows.mjs` in `packages/esm-liberia-patient-chart-extension/src/immunizations/`. If patch 0015 goes first, change `fromDir` here, and the `wasDeleted` part of the `validateForm` rule. |
| Owner | Ken Omondi, until another is named |

## What goes wrong (LE-675)

On the Immunization form a user chose a vaccine that was already given, chose its route, and then changed the vaccine to an allowed one. The form showed the route and saved without an error, but the route was not in the record. Three faults in the engine make the form save something other than what it shows:

1. **A refused value is dropped for good.** `onAfterChange` in `form-field-renderer.component.tsx` hands a value over for the save (`transformFieldValue`) only if it has no errors at that moment. `evaluateFieldDependents` in `fieldLogic.ts` does the same for a calculated value. When another field changes and the reason goes away, nothing hands the value over. `validateForm` checks the shown value again, finds it valid, and lets the save go on without it. If an earlier value was valid, that older value is saved in its place. A disabled field is not checked at the save at all, so it also sends the older value.
2. **Answers entered while a check is loading are lost.** A group is sent from its own copy of its fields. When a calculation ends, `updateFormField` puts back the copy from the moment it began. On the Immunization form, a route and a return date entered before the history had loaded were not saved, for an allowed vaccine too.
3. **A new row that is removed is still sent.** `removeNthRow` clears the row but not its answers, so a vaccine row added by mistake and removed before the save was recorded. If the removed row had a blank mandatory field, the save was refused without a message.

The faults are in the engine, so they affect every form with checks between fields (fault 1), questions in a group (fault 2) or repeating rows (fault 3).

## What the patch does

1. A refused value takes the place of an earlier one and is marked. At the save, a marked value that passes its checks is handed over, and its old message is removed. One that is still refused blocks the save, on a disabled field too. An empty answer is handed over at once.
2. Before the save, each group takes its fields from the form's list of fields.
3. The answers of a removed new row are dropped, and its fields are not checked.

Handing over every visible field at the save was considered. It would also send values nobody entered, such as the visit date shown by default, which the engine leaves out so that the server sets the time.

No form and no eligibility rule changes. Visits already saved without a route are not repaired.

## Limits

- The message under a field that has become valid stays until the user presses Save.
- A question with a comment or a date of its own (`showComment`, `showDate`) loses that comment or date if its value was refused first. Only the demo cookbook form uses them.
- An answer in a group that is hidden after it was entered is still sent by this patch alone. [Patch 0018](0018-esm-form-engine-app-blank-answers.md) leaves it out (LE-677).

## Build safety

- Each changed function must be found once in each of two files, `5708.js` and `main.js`. Anything else fails the build before any write.
- The lock string `__liberiaEmrRefusedValues` makes a second run throw.
- The directory is renamed from `-liberia4` to `-liberia5`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-form-engine-refused-values.test.cjs`.
- `refused-values.test.ts` in the patient chart extension runs the real Immunization form with these rules in the library. So do `reopened-visit.test.ts` and `dose-dates.test.ts`.
