# Patch sidecar — esm-dispensing-app for the Manage Pharmacy role model

| Field | Value |
| --- | --- |
| Upstream repo | `openmrs/openmrs-esm-dispensing-app` |
| Upstream PR | **TODO** — not opened yet. The patient search and the list order are general and could go upstream. The privilege names are Liberia's own; upstream they would have to become configuration. |
| Component version patched | `@openmrs/esm-dispensing-app` `1.11.1` (pinned in `distribution/distro.properties`) |
| Why not configuration | The app fixes the worklist query and the two task privileges in code. No configuration key changes them. |
| Removal condition | The app reads its worklist without `Get Encounters`, and lets a distribution choose the privileges for dispensing, for quantity and for formulation. Then delete this file, `distribution/frontend/patch-dispensing-pharmacy.cjs`, its test, and the `COPY` + `RUN` lines in `distribution/frontend/Dockerfile`. |
| Owner | Ken Omondi, until another is named |

## What the patch must preserve

Check each of these by hand when `esm-dispensing-app` is bumped. The anchors only prove that the code still looks the same.

| Behaviour | Without the patch |
| --- | --- |
| The worklist is read from `MedicationRequest`, one row for each encounter | The query needs `Get Encounters`, which the Pharmacist does not hold |
| *Dispense* shows for `Manage Pharmacy` | It needs `Task: dispensing.create.dispense`, which no national role holds |
| Quantity opens for `Manage Pharmacy` (LE-31). Formulation and dose follow it only if `allowModifyingPrescription` is on; it is off | They need `Task: dispensing.create.dispense.allowSubstitutions`, which no national role holds, so only the full quantity can be dispensed |
| Search by patient identifier (a term with a digit) or name | The worklist ignored the search term |
| A refused dispense, pause or close shows the server's reason (`issue[0].diagnostics` of the answer), or the usual message when there is none | Only *Server responded with 422 ...* |
| Newest prescriptions first | `fhir2` 4.2.0 answers oldest first and cannot sort them |

The edit and delete task checks are not changed.

## What the server checks

`ModuleAccessGuard.authorizeDispense` requires write access to the Pharmacy module, `Manage Pharmacy`, for every dispense by a role in the access matrix. `DispenseRule` then accepts only what was prescribed: the same medicine, dose, route, frequency and units, and no more than is left. If `allowModifyingPrescription` is ever turned on, that class must change with it.

## Build safety

- Every anchor must occur the expected number of times. A changed bundle fails the build before any write.
- The directory is renamed to `-liberia4`, so browsers do not use a cached chunk. Change the suffix whenever the patch changes. `-liberia3` is taken by the picked-dates patch (LE-686), which runs later and must take the name from here.
- `node --test distribution/frontend/patch-dispensing-pharmacy.test.cjs`. Set `DISPENSING_DIST` to run it against the real bundle.
