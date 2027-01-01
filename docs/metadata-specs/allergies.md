# Allergies: metadata specification

**Ticket:** LE-697 · **Recorded in:** the Allergies page of the chart (`@openmrs/esm-patient-allergies-app`
12.3.4, community, unchanged)

Who may read and record allergies is in
[module-access-enforcement.md](../security/module-access-enforcement.md), section *Allergies*.

## 1. Lists

The form shows the members of four CIEL sets. It does not search other concepts or the formulary.

| List | Set | Members, besides *Other* |
| --- | --- | --- |
| Medicines | CIEL 162552 | ACE inhibitors, ARBs, aspirin, cephalosporins, codeine, erythromycins, heparins, morphine, NSAIDs, penicillins, statins, sulfonamides |
| Foods | CIEL 162553 | Beef, caffeine, chocolate, dairy food, eggs, fish, milk protein, peanuts, shellfish, soy, strawberries, wheat |
| Other allergens | CIEL 162554 | Adhesive tape, bee stings, dust, latex, mold, pollen, ragweed |
| Reactions | CIEL 162555 | 21, among them anaphylaxis, angioedema, bronchospasm, hives, itching, rash |

- Severity is CIEL 1498 *Mild*, 1499 *Moderate* or 1500 *Severe*.
- *Other* is CIEL 5622. With it the user types the name. An allergen outside the lists, such as one
  medicine of a class or a medicine whose class is not listed, is recorded this way.
- The variables are `concept.ciel.<number>`. `config-national.json` names all eight for the app.

## 2. Where the concepts come from

CIELAllergySet, one of the shared OCL exports that `scripts/build/lift-common-content.sh` fetches into
`content-common` at build time. Production and central images load it, and so do demo images from
`content-demo`. The sets are therefore not in git, and **must not be added to a concepts CSV**: that
would load them twice.

`scripts/validate/allergy-lists.sh [--ocl <exports>]` checks this. In CI it checks the configuration and
that the export is still fetched. The image build repeats it against the fetched exports and stops if a
set, a member or a severity is missing.

## 3. Limits

- Nothing compares an allergy with a medicine that is prescribed or dispensed
  ([pharmacy.md](pharmacy.md)).
- Reactions reach central with the allergy. Those recorded before LE-706 are sent once per facility
  ([sync-entity-coverage.md](../architecture/sync-entity-coverage.md) §4.2).
- *Known allergies* on the Inpatient Admission Form is free text. It is saved as an observation and is read and
  written with that form's module, not with Get Allergies. It does not add to the allergy list.

## 4. Questions for the MOH

1. Are the 12 medicines and classes enough? Antimalarials, for example, are not among them, so such an
   allergy is typed as *Other*.
2. Are the food and reaction lists right for Liberia, or should a national set replace them?
