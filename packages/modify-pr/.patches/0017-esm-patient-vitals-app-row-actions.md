# Patch sidecar — esm-patient-vitals-app row actions

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-patient-chart` (`packages/esm-patient-vitals-app`) |
| Upstream PR | **TODO** — not opened yet. The rule is general and could go upstream. |
| Component version patched | `@openmrs/esm-patient-vitals-app` `12.3.4` (pinned in `distribution/distro.properties`) |
| Why not configuration | No configuration key hides or limits the row menu of the Vitals and Biometrics tables. |
| Removal condition | Bump `@openmrs/esm-patient-vitals-app` to a release that offers *Edit* and *Delete* only on encounters the vitals form saved. Then delete this file, `distribution/frontend/patch-vitals-row-actions.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. |
| Owner | Ken Omondi, until another is named |

## What goes wrong (LE-346)

Both tables list readings by concept, whatever form saved them, and every row has *Edit* and *Delete*. Both act on the row's encounter. On a row from an antenatal, Triage or OPD visit:

- **Delete** removes the whole visit record, not only the reading. The message speaks of vitals and biometrics.
- **Edit** opens the vitals form filled with that encounter's readings and saves into the same encounter. A changed value is replaced, a cleared one is removed even if its own form requires it, and other measurements, such as a pulse, are added where that form does not show them. The checks and warnings of that form do not run.

## What the patch does

The menu shows only when the encounter has the configured vitals encounter type (`vitals.encounterTypeUuid`), and either no form, as the vitals form saves it, or the configured vitals form (`vitals.formUuid`). Any other reading is corrected on the form that saved it.

A FHIR Observation has only a reference to its encounter, so the menu asks REST for the type and the form, once for each encounter on the page. There is no menu until the answer is there, or when it cannot be had.

This changes what the page offers. It does not change what the server accepts.

## Build safety

- The menu must be found once in each of two files, `3703.js` and `main.js`. Anything else fails the build before any write.
- The lock string `__liberiaEmrVitalsRowActions` makes a second run throw.
- The directory gets the suffix `-liberia1`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-vitals-row-actions.test.cjs`. Set `VITALS_DIST` to the npm package's `dist` to run it against the real bundle.
