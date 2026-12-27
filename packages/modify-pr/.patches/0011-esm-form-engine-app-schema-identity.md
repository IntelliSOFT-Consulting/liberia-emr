# Patch sidecar — esm-form-engine-app stable form schema

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-patient-chart` (`packages/esm-form-engine-app`) |
| Upstream PR | **TODO** — not opened yet. The proposed change is below. |
| Component version patched | `@openmrs/esm-form-engine-app` `12.3.4` (pinned in `distribution/distro.properties`). `13.0.1` and `13.0.2-pre.13438` have the same code. |
| Why not configuration | The form content is correct. The app makes the engine reload the form, and any section or page whose `hideWhenExpression` depends on an answer is affected. Of the current forms that is Family Planning (seven sections); triage, AEFI and immunization hide sections by age only, which a reload does not change. No configuration key controls this. |
| Removal condition | Bump `@openmrs/esm-form-engine-app` to a release whose `useFormSchema` returns the same object between renders. Then delete this file, `distribution/frontend/patch-form-engine-schema-identity.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. If the checkbox patch (0007) goes first, change `fromDir` and `toDir` in this patch. |
| Owner | TODO |

## What goes wrong

1. `useFormSchema` (`src/hooks/useFormSchema.tsx`) returns `{ ...data?.data, encounterType }`, a new object on every render.
2. `useFormJson` in the engine library has that object in its effect dependencies, so every render of the app loads the form again, asynchronously.
3. The reloaded form gives new `formFields`. The effect in `useEvaluateFormFieldExpressions` depends on them. It evaluates the `hide` of every page and section again, with the form's **initial** values, and writes the result into the form on screen.
4. The answers and the question-level state are untouched. A section that an answer had opened disappears, and the answer stays selected. It comes back only when that answer is given again.

The app renders again when the first answer marks the workspace as having unsaved changes. If the next answer opens a section before the reload has finished, the section is lost. It also renders again when the visit or window state changes, and when `/o3/forms/<uuid>` answers after a form was first shown from the SWR cache. The last two can happen at any time while the form is open.

## What the patch does

In `FormRenderer` (chunk `999.js`), `_=w.schema` becomes a `useMemo` whose dependency is the schema's JSON text. The object stays the same while its content is the same. The text is used, not the SWR `data`, because every fetch gives a new response object.

## Build safety

- The anchor must occur exactly once. A drifted minify fails the build before any write.
- The lock string `__liberiaEmrStableSchema` makes a second run throw.
- The directory is renamed from `-liberia1` to `-liberia2`, so browsers do not use a cached chunk.

## Upstream change

In `useFormSchema`, load the schema with `useSWRImmutable` and memoise the result:

```tsx
const schema = useMemo(() => ({ ...data?.data, encounterType: data?.data.encounterType.uuid }), [data]);
```

The library (`openmrs-esm-form-engine-lib`) should also not evaluate page and section visibility from initial values once the user has answered: `useEvaluateFormFieldExpressions` should use the current form values when `formFields` changes after the form has mounted.
