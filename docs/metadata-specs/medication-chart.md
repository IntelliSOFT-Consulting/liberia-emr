# Metadata specification: Medication chart

The medicines of an admitted client and each dose given or not given on the ward (LE-710). DAK process: EMR.G, step 4.
Traceability: [traceability-medication-chart.csv](../dak/traceability-medication-chart.csv). The other inpatient
records are in [ipd.md](ipd.md), dispensing is in [pharmacy.md](pharmacy.md).

> Status: **first cut.** The questions in section 8 are for the clinical lead and the MOH.

## 1. What it does

*Medication chart* is a page of the patient chart.

- It shows the prescriptions **as ordered**: medicine, dose, route, frequency, instructions, start and end. Regular, as-needed
  and once-only medicines are apart, and so are prescriptions written in words. Nothing is worked out or changed.
- A nurse records a dose as **given** (time, amount, route) or **not given** (time, reason). The nurse is the user who is
  signed in.
- Each prescription shows its care setting, and a tag when it is from before the admission.
- The page reads the chart again every minute and after each save, and shows when it was read. If that fails, or takes
  longer than 10 seconds after a save, it says that the record was saved and that newer records can be missing. A form that is
  open keeps what was entered, and says when its prescription has changed.
- Under the form are all doses of the stay from the last 24 hours.
- It does not say that a dose is due, late or missed. No colour, count or alert does.
- Recording changes no prescription, no dispense and no stock.

## 2. Rules

The server checks each rule (`MedicationChart` in the `liberiaemr` module). The page says the same earlier, where it can.

| Rule | Detail |
| --- | --- |
| The client is admitted | On the Wards page, in a visit that has not ended: the last of Admission, Transfer and Discharge is not Discharge. See [ipd.md](ipd.md) section 3 |
| The prescription is active | Now, and at the time of the dose. One that is stopped, ended, or not started offers no dose. A once-only medicine (frequency *One time*, CIEL 162135) is finished when a dose is recorded as given, also when the prescription is revised later, to a regular one and back too. A regular prescription that is revised to a once-only one still offers that dose |
| The time | Can be earlier, never later than now on the server's clock. Not before the admission or the start of the prescription. The page warns when the computer is in another time zone than the server |
| The amount | More than 0, in the unit of the prescription. In words when the prescription has no unit. The page starts with the prescribed amount |
| The route | One that a prescription can have (CIEL 162394). The page starts with the prescribed one |
| Another amount or route | A warning names what was prescribed and what was entered. It can be saved, and the record is marked *Not as prescribed*. There is no limit (question 7) |
| Not given | One of the five reasons. *Other* needs text |
| The same medicine again | The earlier record is shown, and the nurse confirms or stops. See below |
| A correction | Needs a reason. It voids the record and saves a new one. *Remove* voids it only, for a dose recorded for the wrong client. Both stay on the page, with who, when and why. The time stays between the admission and the discharge of that stay |

**The same medicine** is the same medicine concept, in any prescription, strength or product. *No dose is recorded under this name* therefore means that name only. The server asks in two cases:

1. A record of it is within `liberiaemr.medicationChart.askAgainMinutes` before or after this dose, in an earlier stay too. The setting is not
   shipped, and 60 is used without it. **That number is not clinical advice** (question 3).
2. A record of it in this stay was not on the nurse's screen, whenever it was made. This covers two nurses at two computers.

Each record is confirmed by itself, so one that is saved meanwhile is asked about too. Requests for one client are decided
one after the other: the second waits for the first and then sees its dose.

**No answer from the server** is not "not saved". The page says so, and asks the nurse to look before recording again.

**Allergies** stay above the form. *No known allergies* appears only when that was recorded. *Nothing is recorded* and
*could not be read* have their own words. A prescription that matches a recorded allergy shows the warning and the reason of the
prescriber, in the list and in the form for a dose ([allergies.md](allergies.md#4-comparing-a-medicine-with-the-allergies-le-721)).

**Hidden sensitive values** ([ADR 0016](../adr/0016-sensitive-values.md)): a medicine whose concept is a listed answer is
shown without its name, dose or kind, and takes no dose until a permitted user shows the values.

## 3. Where a dose is kept

One dose is one **Medication Dose Record (given or not given)** encounter, at the time of the dose, in the visit, at the ward
where the client was then. The timeline of a visit shows only that name, so it says both. Each answer is an
observation that names the prescription (`obs.order`). There is no new table.

| Question | Variable | Answers |
| --- | --- | --- |
| Given | `concept.ipd.dose-given` | Yes, No (CIEL 1065, 1066) |
| Amount, unit | `concept.ipd.dose-amount`, `concept.ipd.dose-unit` | Number; the unit of the prescription |
| Amount in words | `concept.ipd.dose-amount-text` | Text |
| Route | `concept.ipd.dose-route` | Routes of administration (CIEL 162394) |
| Reason not given | `concept.ipd.dose-not-given-reason` | Refused (CIEL 167156), Medications unavailable (1754), Patient currently unavailable (1899), On hold (167154), Other (5622) |
| Other reason | `concept.ipd.dose-not-given-text` | Text |

The CIEL codes were read in OCL exports of the reference application: 167156, 1754, 1899 and 167154 in DrugDispense, 1065 and
1066 in Billing, 5622 in several, 162394 in CDU, and 162135 (the once-only frequency) in CLF. The questions are
local: those exports have no term for them. ⚠ The full CIEL and the MOH's collections were not searched.

A corrected record is a voided encounter with its reason. The new *Given* observation names the old one as its previous
version. The Visits page leaves voided encounters out, so a removed dose is not shown there. Encounters, observations and orders are what sync already sends, and what the audit log already records.

**Nothing else writes a dose.** The encounter type is refused on every other way to save, change or delete an encounter or an
observation, for every user (`DoseWrites`). Deleting a whole visit is the one exception, for a super user. Merging two records of a client moves the doses along, and waits for a dose that is being saved.

## 4. Who

| Role | Reads the chart | Records and corrects |
| --- | --- | --- |
| Nurse, Midwife | Yes | Yes, with *Record Medication Doses* |
| Clinician, Physician Assistant, Pharmacist, Facility in-charge | Yes | No |
| Lab Technician, Registrar, Records Officer, Finance, Systems Administrator | No | No |

Whoever reads the medicines page of the chart reads this one. The approved matrix has no row for giving medicines, so the
new privilege is held only by the two roles that the DAK document and the ward work name. At central the chart is read only.

## 5. Options compared

Read from source on 1 January 2027.

| | Use a community module | A form with a row for each dose | **Own page, doses as encounters (chosen)** | Own table |
| --- | --- | --- | --- | --- |
| Safety | No candidate compares a dose with earlier ones | Cannot check the prescription, the earlier doses or a second nurse | All rules on the server, in one transaction | The same |
| Offline at the facility | Yes | Yes | Yes: needs the facility server, not the internet | Yes |
| Sync | Bahmni: own tables, not sent | Sent | Sent | Not sent without changes to sync |
| Audit and history | Varies | A later edit changes the row | Voided record with who and why | To be built |
| Access | Own privileges, outside the module rules | General Consultation roles | The rules for encounters and orders apply | To be built |
| Upgrades | Follows other projects | Follows the form engine | Small; uses core services only | Database changes of our own |
| Size | Bahmni about 8,500 lines; eMAR about 8,100 | Small | About 1,900 lines | More than that |

- **Bahmni `ipd` and `medication-administration`** need `bahmnicore` and add eight tables. Their screens are for Bahmni, not O3.
- **SciBack `emar`** is the closest: O3, encounters with observations, no tables. It needs `fhir2` 4.3.0 (4.2.0 is pinned), does not
  ask about a repeated dose or show allergies, and has had one author since October 2026. Look at it again when `fhir2` is upgraded.
- **`fhir2` 4.2.0** has no MedicationAdministration. **`esm-ward-app` 11.1.0** has no screen for doses.

## 6. Limits

- The DAK document asks for a due time for each dose and a highlight when it is late. Neither is built: questions 1 and 2.
- Prescriptions without a duration never end by themselves, so an old one still appears. It is tagged *Prescribed before this
  admission*. The order form writes every prescription with the outpatient care setting, so the care setting does not tell a
  take-home medicine from one for the ward (question 9). A dose given before the admission, such as in the emergency room, is not on the chart.
- Some medicines are in the formulary under two concepts ([pharmacy.md](pharmacy.md#formulary)). The question about the same
  medicine does not see across them, nor across a combination and its parts.
- A dose given before the prescription was stopped cannot be recorded after the stop (question 6).
- The page shows the doses since the last admission. Earlier ones are on the Visits page, where each dose is an encounter.
- Only a super user can delete a visit that holds doses, or a client with such a visit. The doses are voided with it, and come back
  when the visit is restored; a corrected or removed record stays so. REST deletes the visits of a client before the client, so
  after that both have to be restored. Anyone else is told to ask a system administrator.
- No printed chart, no list for a whole ward, and no fluids or infusion rates.

## 7. Checks

- `MedicationChartTest` (module): each rule, every shipped role, other ways to write, merging, hidden values. They run in
  one transaction on H2, so two nurses at once are checked by the e2e spec, on MariaDB.
- `src/medication-chart/medication-chart.test.ts` (chart package): the page.
- `qa/e2e/cypress/e2e/MedicationChart.cy.ts`: the roles, two records at the same moment, and a correction on the page.

## 8. Questions ⚠

For the clinical lead:

1. What are the standard times of a ward round for each frequency? Without them no due time can be shown.
2. When is a dose late, and what should the page do then?
3. Within how many minutes should the same medicine be confirmed again? Should it depend on the frequency?
4. Which medicines need a check by a second person, and how is that recorded?
5. May a client or a relative give a medicine (self-administration), and how is that recorded?
6. May a dose be recorded after the prescription was stopped, if it was given before? And one given on a spoken order, before
   the prescription was written?
7. Should another amount or route than prescribed need a reason, or be refused, and from what difference?
8. Is *On hold* a nurse's decision, or does the prescriber hold a medicine?
9. How are medicines to take home told apart from those to give on the ward?

For the MOH:

10. Should a Clinician, a Physician Assistant, a Facility in-charge or a Pharmacist record doses? They only read now.
11. May a nurse correct or remove a record that another nurse made, and for how long? Now every Nurse and Midwife may, at any time.
12. May a nurse record a dose that somebody else gave? Now the user who is signed in counts as the one who gave it.
