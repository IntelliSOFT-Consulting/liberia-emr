# Patch sidecar — esm-form-engine-app blank answers

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-form-engine-lib`, bundled into `@openmrs/esm-form-engine-app` |
| Upstream PR | TODO. The fault is still in `@openmrs/esm-form-engine-lib` `5.0.1-pre.2871` (`handleChange` in `src/components/inputs/number/number.component.tsx`). |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`), which bundles library 4.2.2 |
| Why not configuration | A form gets the 0 from the engine and cannot tell it from a 0 that was typed. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release whose library has the rule. Then delete this file, `distribution/frontend/patch-form-engine-blank-answers.cjs`, its test, the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`, and its rule in `form-engine-reopened-rows.mjs` in `packages/esm-liberia-patient-chart-extension/src/immunizations/`. If patch 0016 goes first, change `fromDir` here. |
| Owner | Ken Omondi, until another is named |

## What goes wrong

**A cleared number is saved as 0 (LE-676).** The number field turns its text into a number with `Number(value)`, and `Number('')` is 0. The field looks empty, but the form holds 0: a weight or a laboratory value of 0 is saved, a mandatory field counts as answered, and expressions see 0. In an edit, clearing a saved value changes it to 0. The 0 also gets in front of what is typed next: `.5` typed after clearing became 5.

The fault is in the number field of the engine, so it affects every form, also in groups and repeating rows. A field that was never touched is not affected.

## What the patch does

An empty number field hands over `null`, the value it has in a new form. The rest of the engine already treats that as no answer: nothing is saved, a saved answer is voided, and a mandatory field blocks the save. With `null` the checks of a form give the same result as for a field that was never touched. `undefined` would not: `undefined < 25` is false, `null < 25` is true. A typed 0 is still saved as 0.

Text that is not yet a number, such as `-`, is empty for the browser and so for the form.

No form changes. Zeros already saved are not repaired.

## Limits

- The checks of some vital signs in the OPD form do not allow for an empty value (`myValue < 25 || myValue > 43`). An empty temperature or height is refused there, as it was before for a field that was never touched.

## Build safety

- The changed function must be found once in each of two files, `5708.js` and `main.js`. Anything else fails the build before any write.
- The lock string `__liberiaEmrBlankAnswers` makes a second run throw.
- The directory is renamed from `-liberia5` to `-liberia6`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-form-engine-blank-answers.test.cjs`.
- `blank-answers.test.ts` in the patient chart extension runs the real forms with these rules in the library.
