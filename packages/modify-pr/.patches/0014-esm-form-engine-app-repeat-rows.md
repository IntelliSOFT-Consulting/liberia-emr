# Patch sidecar — esm-form-engine-app repeating rows

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-form-engine-lib`, bundled into `@openmrs/esm-form-engine-app` |
| Upstream PR | None needed. `@openmrs/esm-form-engine-lib` `5.0.1-pre.2871` has the fix (`isBoundToAnotherField` in `src/adapters/obs-adapter.ts`). |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`), which bundles library 4.2.2 |
| Why not configuration | No configuration key or form setting controls how a saved answer is matched to its field. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release that bundles a library with the fix. Then delete this file, `distribution/frontend/patch-form-engine-repeat-rows.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. If patch 0011 goes first, change `fromDir` and `toDir` here. |
| Owner | Ken Omondi, until another is named |

## What goes wrong (LE-650)

Each saved answer has the path of its field: `rfe-forms-length` in the first row of a group, `rfe-forms-length_1` in the second. When a form is reopened, a field that finds no answer with its own path takes any answer with the same concept.

Twins on the Third Stage form, with baby 1's length left blank and 41 cm for baby 2:

1. On reopening, baby 1 also shows 41.
2. Changing baby 1 to 50 saves 50 on **baby 2's record**.

Any form with repeating rows and an optional answer is affected, and any two questions that share a concept. Release 1.0.0 has no form with repeating rows.

## What the patch does

The search by concept leaves out an answer whose path names another field of the form, or a repeat of the field itself. These still work as before:

- A repeat takes its question's answers under any row number. Rows are numbered again when a form is reopened, and each is filled from its own group only.
- An answer with no path, or with the path of a field the form no longer has, is found by concept.

Records already changed this way are not repaired.

## Build safety

- The function must be found once in each of two files, `5708.js` and `main.js`, with two calls in each. Anything else fails the build before any write.
- The lock string `__liberiaEmrRepeatRows` makes a second run throw.
- The directory is renamed from `-liberia2` to `-liberia3`, so browsers do not use a cached chunk.
- `node --test distribution/frontend/patch-form-engine-repeat-rows.test.cjs`. Set `FORM_ENGINE_DIST` to the npm package's `dist` to run it against the real bundle.
