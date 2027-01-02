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

- What a medicine is compared with, and what not, is in section 4.
- Reactions reach central with the allergy. Those recorded before LE-706 are sent once per facility
  ([sync-entity-coverage.md](../architecture/sync-entity-coverage.md) §4.2).
- *Known allergies* on the Inpatient Admission Form is free text. It is saved as an observation and is read and
  written with that form's module, not with Get Allergies. It does not add to the allergy list.

## 4. Comparing a medicine with the allergies (LE-721)

> Status: **first cut.** The lists below are for the clinical lead to check: section 6.

When a medicine is prescribed, renewed or modified, the server compares it with the recorded medicine allergies of the client. If one
matches, the prescription is saved only with a **reason**. It is never stopped for good, and stopping a prescription never asks.

### What is compared

1. **The same ingredient.** Each formulary item names its ingredients (`drugs-pharmacy.csv`, *Ingredient 1* to *4*, which
   OpenMRS keeps in `drug_ingredient`). The names come from the item's own name, and from the synonyms that CIEL gives: Paracetamol is
   Acetaminophen, Lignocaine is Lidocaine. So a combination is found by each of its ingredients that is listed.
2. **The same group**, only as listed here. The setting is `liberiaemr.allergyCheck.groups` (`gp-allergy-check.xml`). An allergy to
   one medicine of a group also matches the others of that group.

| Group on the allergy list | Ingredients in the formulary | Source: WHO ATC | Items |
| --- | --- | --- | --- |
| Penicillins (CIEL 162297) | Amoxicillin, ampicillin, cloxacillin, benzathine penicillin, benzyl penicillin, procaine benzyl penicillin | J01C *Beta-lactam antibacterials, penicillins* | 17 |
| NSAIDs (162306) | Ibuprofen, diclofenac | M01A *… non-steroids* | 8 |
| Sulfonamides (162170) | Sulfadiazine, sulfamethoxazole with trimethoprim, silver sulfadiazine | J01E *Sulfonamides and trimethoprim*; D06BA *Sulfonamides* | 7 |
| Statins (162307) | Atorvastatin, simvastatin | C10AA *HMG CoA reductase inhibitors* | 4 |
| ACE inhibitors (162298) | Enalapril, lisinopril | C09A *ACE inhibitors, plain* | 3 |
| Cephalosporins (162301) | Cefixime | J01DD *Third-generation cephalosporins* | 2 |
| Erythromycins (162302) | Erythromycin | J01FA01 *erythromycin* | 2 |
| ARBs (162299) | Losartan | C09C *Angiotensin II receptor blockers (ARBs), plain* | 1 |
| Heparins (162305) | Heparin | B01AB *Heparin group*; both concepts have the same SNOMED CT code in CIEL | 1 |

Where the codes were read: for amoxicillin, co-amoxiclav, ibuprofen, lisinopril, erythromycin and co-trimoxazole, CIEL's own mapping in the
shared exports. For the others, the WHO ATC index of 2021, by name. ⚠ CIEL gives its allergy groups no members in those exports, so
the step from its group to the ATC group is ours, by name. The full CIEL was not searched.

The allergy list has three single medicines besides: **morphine** (2 items), **codeine** (1, inside a combination) and **aspirin** (none in
the formulary).

### How much of the formulary can be compared

| Of 393 items | Ingredients |
| --- | --- |
| 281 | All are listed: 255 with one ingredient, 26 combinations |
| 65 | In part. 44 combinations have an ingredient without a concept in the dictionary, such as clavulanic acid, amodiaquine or epinephrine: they are found by the others. 21 are found only as the whole product, such as artemether with lumefantrine and sulfadoxine with pyrimethamine |
| 47 | None. Brands and mixtures without named contents (Dolex, Pilex, Apetamine, Fungobacter), vaccines and sera, multivitamins, food, devices. The page says that they cannot be compared |

**45 items** match at least one of the nine groups, and 3 one of the single medicines. For all other items the allergy list has no entry to match:
an allergy to, say, chloroquine or lidocaine can only be typed.

### What is not compared, and what the page says

| | The page says |
| --- | --- |
| A typed allergy (*Other*), a food, another substance, a group without a list | Which ones cannot be compared, by name, and to check them yourself |
| A medicine without ingredients | That its ingredients are not known here |
| No allergy is recorded, and *no known allergies* neither | To ask the client |
| *No known allergies* | Nothing |
| All were compared and none matches | That none matches by ingredient or by listed group. Only in this case |

**No cross-reaction between groups is assumed**: none between penicillins and cephalosporins, between NSAIDs and aspirin, or between
sulfonamide antibacterials and other sulfonamides such as furosemide, hydrochlorothiazide and glibenclamide. **Sulfadoxine with
pyrimethamine** is not in the group of sulfonamides, because neither source lists it: question 3. Azithromycin and other
macrolides are not in the formulary. Severity changes nothing.

### The reason

- It is typed in the prescription form, in up to 255 letters. The form of the pinned app cannot send it, so it goes to the server when the user
  leaves the field, and waits there for the prescription: one hour, for this user, client and medicine, and for one
  prescription. After that, or when the server was restarted, the user is asked again.
- It is kept as an **order attribute**, *Allergy warning*, with the allergies that matched at that moment, who and when. An order attribute
  syncs (`ORDER_ATTRIBUTE`) and is in the audit log. The comment and the instructions of an order were not used: a modified
  prescription takes both over, and the instructions are printed for the client.
- Each new, renewed or modified prescription needs its own reason.

### Where it shows

| Page | What |
| --- | --- |
| Prescription form | The match with the field for the reason, and what was not compared |
| Order basket | Whether the reason is given. A renewed prescription and a template come here without the form, so the user is sent to it |
| Dispensing | The match with the allergies **as they are now**, the reason and who gave it. If the prescriber has not answered this allergy, because it was recorded later or before this check, it says so. Dispensing is not stopped |
| Medication chart | The same, on each prescription that can have a dose, and in the form for a dose |

The instruction sheet that Dispensing prints for the client does not have it.

Who: whoever prescribes reads the allergies and can give the reason (Clinician, Physician Assistant, Nurse, Midwife, Pharmacist,
Facility in-charge). Removing an allergy ends its warning; the reason stays with the prescription. After two records were
merged, the allergies of both count.

### On or off

`liberiaemr.allergyCheck.enabled` is shipped as `true`. It asks one question more, and only on a match.

Against it: the lists are not approved yet; a warning that is often wrong teaches people to type anything; and some items cannot be
compared, which a user may forget. That is why each page says what was not compared. With `false` nothing is compared, and the pages say that.

## 5. Checks

- `scripts/validate/pharmacy-dispensing.sh`: each ingredient and group is declared, and with the exports, exists.
- `AllergyCheckTest` (module): what matches, each way to save a prescription, the reason, roles, merged records.
- `src/allergy-check/allergy-check.test.ts` (chart package): what the pages say.
- `qa/e2e/cypress/e2e/AllergyCheck.cy.ts`: a refusal, a modified prescription on the page with its reason, and who reads the reason.

## 6. Questions

For the clinical lead:

1. Are the groups in section 4 right and complete for the formulary?
2. Are the ingredients right? `drugs-pharmacy.csv` has them for each item. What is in Dolex, Pilex, Apetamine, Fungobacter, Cremaffin, Bebe
   Sirop, *Cortisone & antibiotic & antimycotic* and the other 47 items without one?
3. Should sulfadoxine with pyrimethamine, which is also given in pregnancy, warn for an allergy to sulfonamides? It does not now.
4. Should an allergy to penicillins warn for cephalosporins, one to NSAIDs for aspirin and the other way round, or one to sulfonamides for
   furosemide, hydrochlorothiazide and glibenclamide? None does now.
5. Should the allergy list have the single medicines of the formulary? An allergy to an antimalarial, a local anaesthetic or a TB
   medicine can only be typed now, and typed ones are never compared.
6. Is a typed reason enough, or should it be chosen from a list?
7. Should a severe allergy be handled differently, such as a second person, or no way on?
8. Should the pharmacist confirm the warning before dispensing, and the nurse before a dose? It is only shown now.

For the MOH:


9. Are the 12 medicines and classes enough? Antimalarials, for example, are not among them, so such an
   allergy is typed as *Other*.
10. Are the food and reaction lists right for Liberia, or should a national set replace them?
