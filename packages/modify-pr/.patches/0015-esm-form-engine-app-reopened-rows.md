# Patch sidecar — esm-form-engine-app reopened rows

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-form-engine-lib`, bundled into `@openmrs/esm-form-engine-app` |
| Upstream PR | TODO for rules 1, 4 and 5 below. Rules 2 and 3 are fixed in `@openmrs/esm-form-engine-lib` `5.0.1-pre.2871` (`src/hooks/useInitialValues.ts`, `src/adapters/obs-adapter.ts`). |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`), which bundles library 4.2.2 |
| Why not configuration | A form cannot make the engine calculate a row, and its checks cannot wait for a history request. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release whose library has all five rules. Then delete this file, `distribution/frontend/patch-form-engine-reopened-rows.cjs`, its test, the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`, and `form-engine-reopened-rows.mjs` in `packages/esm-liberia-patient-chart-extension/src/immunizations/`. If patch 0014 goes first, change `fromDir` here. If this one goes first, change `fromDir` in patch 0016, and the `wasDeleted` part of its `validateForm` rule. |
| Owner | Ken Omondi, until another is named |

## What goes wrong (LE-663)

An Immunization visit saved with two or more vaccines could not be corrected. Five faults in the engine cause it:

1. **Later rows are not calculated.** `getInitialValues` calculates the fields of the first row. `hydrateRepeatField` only loads the answers of the others. Their hidden checks (`td_gate_1`, `hpv_gate_1`, `already_captured_gate_1`) stay empty, and the form refuses a vaccine that was not checked. A change of vaccine or date does not calculate them either, because a field is linked to what it uses the first time it is calculated.
2. **Later rows are often missing.** When the concepts arrive after the encounter, the answers are loaded twice at once, for two lists of the form's fields. The first load takes the saved rows, for the list that is not shown.
3. **An unchanged answer is saved again.** A saved answer to a calculated question (route, return date) is sent as a new answer, so the row holds it twice.
4. **A removed saved row is still validated**, so a vaccine that is not allowed blocks the save after its row is removed.
5. **A new row takes the number of a removed one**, and shows the removed vaccine.

Fault 2 affects every form with repeating rows: Third Stage of Labor (babies), and the other diagnoses on the OPD, Admission and Discharge forms. Only the Immunization form has calculated fields in a repeating row.

## What the patch does

1. Each later row is calculated from its own answers, in the order of its questions, by the engine's own function for the first row. A calculation that fails leaves its field empty, so the save is still refused.
2. The answers are loaded once, when the engine holds the list of fields it will show.
3. In an edit, an unchanged saved answer is left alone. A new visit is not changed.
4. The fields of a removed saved row are not validated.
5. A new row's number is above those of the removed rows.

No form and no eligibility rule changes. Answers already stored twice are not repaired.

## Build safety

- Each changed function must be found once in each of two files, `5708.js` and `main.js`. Anything else fails the build before any write.
- The lock string `__liberiaEmrReopenedRows` makes a second run throw.
- The directory is renamed from `-liberia3` to `-liberia4`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-form-engine-reopened-rows.test.cjs`. Set `FORM_ENGINE_DIST` to the npm package's `dist` to run it against the real bundle.
- `reopened-visit.test.ts` in the patient chart extension runs the real Immunization form with rules 1, 3 and 4 in the library.
