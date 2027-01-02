# Laboratory metadata specification

What a clinician can order, how the result is recorded, and where it is shown. Implemented by
[`content-packages/content-liberia-lab/`](../../content-packages/content-liberia-lab/). The tests
come from the DAK's *Laboratory Request Form* tab
([traceability-lab.csv](../dak/traceability-lab.csv)), the ANC *Initial Lab Findings*, and the
indicators that read laboratory results. Pap smear and HPV test come from
[cancer screening](cancer-screening.md) (LE-352).

## How the pieces connect

| Step | App | What it reads |
| --- | --- | --- |
| Order | `esm-patient-tests-app` | The direct members of the set in `orders.labOrderableConcepts`. Nothing else limits or groups the list; it is shown A to Z and can be searched by synonym |
| Queue | `esm-laboratory-app` | Orders of the core *Test Order* type. No concept configuration |
| Result | `esm-patient-orders-app` | The ordered concept: its datatype, coded answers, units and limits, and for a panel its members |
| Chart | `esm-patient-tests-app` | Results of every test under the sets in `resultsViewerConcepts`. A test outside them can be resulted but is not shown there |

The lab package adds seven local concept sets
([lab_convsets-lab.csv](../../content-packages/content-liberia-lab/configuration/backend_configuration/concepts/lab_convsets-lab.csv))
and points the app at them in `config-lab.json`: one catalogue to order from, and six groups for
the results viewer.

## Catalogue

All but the last two are CIEL concepts in the `BasicLabTests` v25 export. Units and normal ranges are whatever CIEL
holds in the export; none are added here. Haemoglobin also has the national age and sex ranges, and
its CIEL values are currently lost at load ([Open items](#open-items)).

| Test | CIEL | Result | Units | Normal (CIEL) | Source |
| --- | --- | --- | --- | --- | --- |
| Complete blood count (panel, 12 tests) | 1019 | panel | | | ANC |
| Haemoglobin | 21 | number | g/dL | 10.4–17.8 | DAK, ANC |
| Hematocrit | 1015 | number | % | 32.3–51.9 | DAK |
| White blood cells | 678 | number | 10^3/uL | 4–11 | DAK |
| Red blood cells | 679 | number | 10^6/uL | 4–6.1 | DAK |
| Sickle cell screening test | 160225 | coded | | | DAK |
| Erythrocyte sedimentation rate | 855 | number | mm/hr | 0–30 | DAK |
| Blood typing (ABO and Rh) | 300 | coded | | | DAK, ANC |
| Rapid test for malaria | 1643 | coded | | | DAK, malaria indicators |
| Malarial smear | 32 | coded | | | DAK, ANC, malaria indicators |
| VDRL | 299 | coded | | | DAK |
| Rapid syphilis test | 165303 | coded | | | DAK, ANC |
| HIV rapid test 1, qualitative | 1040 | coded | | | DAK (Syphilis Duo) |
| Hepatitis B Surface Antigen Test | 159430 | coded | | | DAK, ANC |
| Hepatitis C test - qualitative | 1325 | coded | | | DAK, ANC |
| Salmonella typhi rapid diagnostic test | 165562 | coded | | | DAK |
| CD4 count | 5497 | number | cells/uL | 445–1497 | DAK |
| Helicobacter pylori Antigen Test in Stool | 163348 | coded | | | DAK |
| Serum glucose | 887 | number | mg/dl | none | DAK (RBS), NCD |
| Fasting blood glucose measurement (mg/dL) | 160912 | number | mg/dL | none | DAK, NCD |
| Total cholesterol (mmol/L) | 1006 | number | mmol/L | up to 5.17 | NCD |
| Serum creatinine (umol/L) | 790 | number | umol/L | none | NCD |
| Blood urea nitrogen | 857 | number | mmol/L | none | NCD |
| Glomerular filtration rate | 161132 | number | ml/min/1.73m2 | none | NCD |
| Urine macroscopy panel (dipstick, 12 tests) | 169214 | panel | | | DAK, ANC |
| Urine microscopy panel (10 tests) | 163697 | panel | | | DAK |
| Urine pregnancy test | 45 | coded | | | DAK |
| Stool exam | 304 | coded | | | DAK |
| Pap smear (cervical cytology) | local | coded | | | Cancer screening |
| HPV test (cervical screening) | local | coded | | | Cancer screening |

CIEL carries no structured specimen type for these concepts, so none is recorded. Some names state
it (urine, stool, serum).

### Decisions

- **The catalogue replaces the *Tests Orderability* set** (`1748a953-…`), which the app uses by
  default. That set offers single urine sediment findings but not malaria, syphilis, HIV,
  cholesterol or fasting glucose tests. The set stays loaded; it is just not used for ordering.
- **CIEL's own panels are used**, not local copies. The result form records one level of panel
  members and drops anything nested deeper, so a panel whose members are panels must not be added.
- **One unit per test.** Creatinine is ordered in umol/L (790) and glucose in mg/dL (887). The mg/dL
  creatinine (164364) and mmol/L glucose (1458) concepts are shown in the viewer, not offered twice.
- **Plasmodium species (168988) is not a separate order.** The malaria smear records positive or
  negative; reporting reads species if one is recorded.
- **Nothing already recorded disappears.** The *Other laboratory results* group holds the tests that
  the replaced set or the app's default viewer groups covered and the catalogue does not.
- **Pap smear and HPV test are the concepts of the screening form**, not new ones. They are local, of
  class *Test*, with coded answers, so the result form records them as a list. How an ordered result and
  the form fit together: [cancer-screening.md](cancer-screening.md), section 3. VIA and the breast
  examination are done at the bedside and are not orderable.
- The order basket cannot limit a test by sex or age, so both can be found on any patient's chart.

### No longer orderable

Compared with *Tests Orderability*: the liver function panel and its ALT, AST, alkaline phosphatase,
total bilirubin and total protein; the renal function panel and calculated urea; the stool panel,
occult blood, stool fat, reducing substance, stool concentration and Kinyoun's stain; *Urine routine
and microscopy* (free text); serum urobilinogen. None is on the request form or read by an
indicator. Blood count indices and urine sediment findings are now ordered through their panel.

## Critical results

A number outside its critical limits can raise an alert for the person who ordered the test. It is switched off as shipped. The limits for approval, test by test with their sources:
[critical-results.md](critical-results.md).

## Load order

Initializer 2.12.0 loads by domain, over all packages together: `ocl`, then `concepts`, then
`conceptsets`. Within `concepts/`, files run by their `_order` header; this one is `3000`, after
every national and programme file.

- The CIEL tests therefore exist before the sets that list them.
- The two local tests come from `cancer_screening-national.csv` (`1900`), also before the sets.
- **The sets are new local concepts, and no CIEL concept has a row here.** A row would rewrite that
  concept's names, and an `Answers` or `Members` column clears and replaces what OCL loaded.
- Members are listed by UUID variable, not by name: a renamed CIEL concept keeps its UUID.
- One member that does not resolve makes Initializer reject the whole row, and the order basket is
  then empty. `scripts/validate/lab-catalogue.sh` checks every member; the image build repeats it
  against the fetched exports.
- `Members` is the whole list. Removing one from the CSV removes it from the set.

## Adding a test

1. Find it in a `*-common.zip` export. Class `Test` or `LabSet`, not retired, with answers if coded.
2. Declare its UUID once (the export's `external_id`; do not pad the id).
3. Add it to the catalogue **and** to one results group, and add its row to `traceability-lab.csv`.
4. Run `scripts/validate/lab-catalogue.sh --ocl <exports>`.

A test with no CIEL concept is a local row of class `Test` in an earlier layer's `concepts/` CSV, with
answers if coded. The same check reads those rows, with or without the exports.

A site with a smaller laboratory adds its own set and overrides `labOrderableConcepts` in
`config-site.json`. O3 replaces the array, it does not merge it.

## Open items

- **Haemoglobin (CIEL 21) is defined in `tests-national.csv`**, with the CIEL units, limits and *allow
  decimals*. Keep it in that one file: a row without those columns clears them, and Initializer
  reruns only a file that changed. The age and sex ranges come
  from `hbreferenceranges-national.csv`.
- The laboratory lead confirms the methods and units marked `review` in the traceability table.
- CIEL gives platelets as `10^3/mL`; the usual unit is per microlitre. Confirm before go-live.

- Pap smear and HPV test are local concepts. Their CIEL codes could not be checked against a source, so
  none is recorded: see [cancer-screening.md](cancer-screening.md), section 2.
- The laboratory lead confirms whether the pilot laboratories do these two tests or send them out.

## Not covered

- DAK tests with no verified concept: `pending` in [traceability-lab.csv](../dak/traceability-lab.csv).
- Specimen labels, quality control, analyser integration and a separate LIS.
