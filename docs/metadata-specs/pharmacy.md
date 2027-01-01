# Pharmacy metadata specification

How an electronic prescription is dispensed, which content that needs, and what the pinned versions
do not do. Implemented by
[`content-packages/content-liberia-pharmacy/`](../../content-packages/content-liberia-pharmacy/)
and `distribution/frontend/patch-dispensing-pharmacy.cjs`. DAK process: EMR.I.

Read from source: `esm-dispensing-app` 1.11.1, `esm-patient-medications-app` and
`esm-patient-orders-app` 12.3.4, `fhir2` 4.2.0, `openmrs-core` 2.8.8, `initializer` 2.12.0 and
`stockmanagement` 3.0.0. **None of it has yet been run against a server.** Use the
[UAT script](#uat-script).

## What dispensing needs

| Need | Where it comes from |
| --- | --- |
| Encounter type and role of a prescription | *Order* and *Clinician*, `content-common` |
| Drug order type, outpatient care setting | OpenMRS core |
| Dose units (CIEL 162384), dispensing units (162402), routes (162394), duration units (1732) | `CDU` export; named in `drugorder-properties-common.xml`. Core also accepts every dose unit as a dispensing unit, so *Tablet* can be dispensed |
| Order frequencies | `CLF` export and `orderfrequencies.csv`. *Every six hours* and *Every hour* existed only in `content-demo`; LE-31 adds them |
| Dispense status *completed*, *on-hold*, *declined* | `DrugDispense` export, mapped to `HL7-MedicationDispenseStatus`; `content-common` declares that source to FHIR |
| Reasons for pause and close (CIEL 168099) | `DrugDispense` export; includes *Medications unavailable* (1754) |
| Substitution types (167859) and reasons (167862) | `DrugDispense` export; reasons include *Supplies not available* (165183) |
| Medicines | `drugs-pharmacy.csv`, 393 rows |
| Menu | *Dispensing* in the app menu, for `Get Medication Dispense` (`config-national.json`) |

The CIEL sets are used as published. No local reason or type is added.

## Configuration

`config-pharmacy.json` is loaded after `config-lab.json`.

| Setting | Value | Why |
| --- | --- | --- |
| `restrictTotalQuantityDispensed` | `true` | Shows what is left, refuses more than that, and completes the prescription when nothing is left |
| `allowModifyingPrescription` | `false` | It opens product, dose, route and frequency together, for everyone who dispenses. Who may do that is the MOH's decision (see [Questions](#questions)). The app refuses it together with the count, so allowing it later also removes the limit |
| `completeOrderWithThisDispense` | `false` | Its box is ticked by default, so a part dispense would end the prescription |
| `enableStockDispense` | `false` | See [Stock](#stock-deduction) |
| `valueSets` | the CIEL sets above | Stated so the check can prove they load |

Left at the app's default: duplicate-dispense warning within 7 days, prescriptions listed for 90
days, no location filter.

### The frontend patch

- **Quantity opens for `Manage Pharmacy`.** The app locks it, and formulation, behind `Task: dispensing.create.dispense.allowSubstitutions`, which no national role
  holds. A pharmacist could dispense only the full quantity. No role is changed; the server already
  requires `Manage Pharmacy` for the dispense.
- **The patient search works again.** A term with a digit searches the identifier (whole number); any
  other term searches the names.
- **The list is newest first.** `fhir2` returns the oldest prescriptions first and has no sort for
  them, so new ones were on the last page.

## The exception paths

| Case | What the pharmacist does | Result |
| --- | --- | --- |
| Full dispense | *Dispense* | Prescription *Completed* |
| Partial | Enters the smaller quantity | Stays *Active* and shows what is left; *Completed* when the rest is given |
| Another product or dose | *Close*, with a reason | The clinician writes a new prescription |
| Out of stock, will come | *Pause*, reason *Medications unavailable* | *Paused*; can be dispensed later |
| Out of stock, will not come | *Close*, same reason | *Closed*; the clinician prescribes something else |

- **Substitution is locked for now.** When it is allowed, only formulations of the same drug concept
  are offered. A different medicine always needs a new prescription, as the DAK asks (step 18).
- The clinician sees *On hold*, *Declined* or *Completed* on the order in the chart's Orders page.

## What the pinned versions do not do

| DAK or national requirement | What there is | Gap |
| --- | --- | --- |
| Allergy check | The patient's allergies are listed when prescribing and on the prescription in Dispensing. Clinician, Physician Assistant, Nurse and Midwife record them; the Pharmacist reads them (LE-690) | Nothing compares them with the medicine, warns or stops (DT.LAB.4) |
| Interaction, pregnancy, kidney and liver checks | Nothing in either app or in core | Whole requirement (DT.LAB.5). Needs a rule source; see Q6 |
| Duplicate medicine | Core refuses a second active order for the same product (another strength is accepted); Dispensing warns when the same medicine, dose and quantity is dispensed again within 7 days | Same-class duplicates |
| Medicine label | *Print prescriptions* prints an instruction sheet: medicine, dose, route, frequency, quantity, prescriber, facility | No label per dispensed item, no batch or expiry, and it prints what was **ordered**, not what was dispensed. `esm-patient-label-printing-app` prints patient identifier stickers only |
| *Partially dispensed* | The quantity dispensed and what is left | No such status; it shows *Active* |
| Expired prescriptions not listed | They leave the list 90 days after the visit | A finished course can still be dispensed until then, whatever its duration |
| A prescription stopped by the clinician | It cannot be opened for dispensing | If it is stopped while the form is open, the dispense still saves |
| Active list without completed prescriptions | A status column | Completed, closed and cancelled ones are still listed. `fhir2` cannot filter them out of a prescription search |
| Tell the clinician about out of stock | Order status in the chart | No message, and the reason is not shown there |
| Correct a mistake | Edit and delete exist in the app | No national role holds those privileges |

### Stock deduction

The app can pick a batch, soonest expiry first, and post the quantity to `stockmanagement`. It stays
off here. Before LE-33 turns it on:

1. When on, *Dispense* is disabled until a batch is chosen. A medicine with no stock item at the
   session location cannot be dispensed at all.
2. The user needs `Task: stockmanagement.stockItems.dispense` and a stock scope for the pharmacy. The
   Pharmacist role has neither.
3. After a substitution the app still lists batches of the medicine **ordered**, so the wrong stock
   would go down.
4. With `validateBatch` on, a prescription without a duration offers no batch.
5. The quantity is sent in the batch's packaging unit without conversion, and must be a whole number.
6. Stock is posted after the dispense is saved. If it fails, the dispense stays and stock does not
   change.

## Formulary

All 393 rows name a declared concept, and Initializer loads drugs after concepts. No medicine or
strength was added or renamed.

- **90 rows depend on the MOH collection** (`LIB/mch`): 78 for the medicine, 12 for the dosage form
  only. The 78 include both artemisinin combinations. Initializer rejects a drug whose medicine
  concept is missing, so a build without `OCL_API_TOKEN` lacks them. That the pinned collection
  holds all of them has not been confirmed; the image build now checks it.
- **232 rows have no strength or dosage form** ("Benzyl penicillin", "Insulin regular"). They can be
  prescribed without saying which product. 22 sit beside exact products of the same medicine.
- **The order basket searches the medicine's name only**, not CIEL synonyms. *Paracetamol*, the
  DAK's own word, does not find "Acetaminophen 500mg tablet".
- Medicines the DAK scenarios use: ferrous sulphate with folic acid is present only as "Ferrous
  Folate" and "Fer elementaire & Acide folique"; DMPA only as "Medroxyprojesterone acetate". None has
  a strength. Oxytocin is named in the DAK and is not in the formulary.
- Some medicines appear under two concepts (co-amoxiclav has three). Substitution does not see across
  them.
- "Eye glasses" is listed as a medicine.

## Checks

- `scripts/validate/pharmacy-dispensing.sh [--ocl <exports>]`: settings, answer lists, statuses,
  units, frequencies and drug concepts. The image build repeats it against the fetched exports.
- `node --test distribution/frontend/patch-dispensing-pharmacy.test.cjs`. Set `DISPENSING_DIST` to the
  npm package's `dist` to patch the real bundle.

## UAT script

As a Physician Assistant, prescribe two medicines. As a Pharmacist at the Pharmacy location:

1. Dispensing lists the prescription first. Search finds it by name and by identifier.
2. Allergies are shown on it.
3. Dispense part of the first medicine: it stays *Active* and shows what is left. Enter more than is
   left: it cannot be saved. Dispense the rest: it is *Completed*. If both parts are equal, the
   duplicate warning appears first.
4. Product, dose, route and frequency cannot be changed.
5. Pause the second medicine with *Medications unavailable*, then dispense it.
6. Close a prescription. The prescriber sees *Declined* on the order.
7. Record what happens with a course that ended last month, and with a prescription the clinician stops
   while the dispensing form is open.

## Questions

- Which product, strength and form does each of the 232 bare rows mean, and should they be offered?
- Should medicines show the name used in Liberia, such as paracetamol?
- Who may substitute a medicine, or change the dose, route or frequency, while dispensing? The app
  opens all of them together. Until this is answered they stay locked.
- Who may correct or delete a dispense record?
- After how many days does an undispensed prescription lapse? The app uses 90.
- What must a medicine label show, and on what printer?
- Are other frequencies needed, such as every eight hours, at bedtime or weekly? CIEL has them.
