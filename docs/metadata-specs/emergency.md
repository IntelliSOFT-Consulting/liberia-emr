# Metadata specification: emergency assessment

First part of DAK process EMR.EMG (LE-647): one form, *Emergency Assessment* v1.0.
Implemented in `content-packages/content-liberia-opd-ipd/`.

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or
> the terminology owner.

DAK source: data elements EMR.EMG.NDE1 to NDE7, traced in
[`../dak/traceability-emergency.csv`](../dak/traceability-emergency.csv).

## 1. Form

The form has its own encounter type, *Emergency Assessment*. It can be saved during treatment and
edited later. Variables are under `concept.emergency.*` unless written as CIEL.

| Question | Saved as | Shown | Required |
| --- | --- | --- | --- |
| Date and time of assessment | encounter date and time | Always | Yes, filled in |
| Emergency signs found at assessment | `signs` | Always | No |
| Treatment given | `treatment-log`, text | Always | No |
| Caused by: injury, bite or sting, poisoning | `cause`; CIEL 124193, `bite`, CIEL 114088 | Always | No |
| How the injury happened | `injury-mechanism`; CIEL 119964, 118350, 116543, 158883, 117746, 5622, 1067 | Injury | No |
| Where the injury happened | `injury-place`; `place-*`, CIEL 5622, 1067 | Injury | No |
| Details of the injury | `injury-details`, text | Injury | No |
| Bitten or stung by | `bite-type`; `bite-snake`, CIEL 121605, `bite-insect`, CIEL 1067 | Bite | No |
| Type of poison | `poison-type`; `poison-*`, CIEL 5622, 1067 | Poisoning | No |
| Animal or substance | `agent-details`, text | Bite or poisoning | No |
| Date and time of bite or poisoning | `exposure-date`, `exposure-time` | Bite or poisoning | No |
| Time the emergency ended | `ended-time` | Always | No |
| Outcome: home, admitted, referred, died | `outcome` | Always | If there is an end time |

- **Treatment is never held up.** Only the date and time are required. A form saved with nothing else
  is valid: it records when the assessment began.
- **No dose, threshold, score or advice.** Nothing is calculated from the answers.
- The outcome changes nothing else. The form says that it does not admit, refer or mark the patient as
  deceased, and where to do that. Reports count deaths from *Mark patient deceased* only.
- The outcome is not the *Inpatient patient disposition* (CIEL 169402) that OPD saves, which emrapi can
  read as a ward request. See [opd.md](opd.md).

### Signs and Triage

Triage keeps *Red Emergency Signs*, the priority signs and the colour. They are not changed.

- This form asks only for signs that are new or that Triage did not record. It uses the same sign
  concepts under a question of its own, so the two times stay apart.
- **The Triage form asks for signs and colour only under age 16.** For an adult, this form is the only
  place to record an emergency sign.
- The list covers the five groups of NDE2. *Airway obstructed* and *Severe dehydration* are new: Triage
  has no airway sign, and joins dehydration with shock.

### Date and time

The engine shows the time the form was opened, but sends it only if the user changes it. Otherwise the
server records the time of **saving**, which can be much later in an emergency. The
`calculateExpression` on this question makes the engine send the time shown. ⚠ If the clock of the
computer is ahead of the server, the server can refuse the save until that time has passed. The user can
then enter an earlier time.

### Treatment log: why it is one text box

The DAK asks for time, action, dose and person for each entry (NDE4). A repeating group is **not safe** in
the pinned form engine (`esm-form-engine-lib`, as in form engine app 12.3.4). If an answer in the first
row is blank, the engine looks for its concept in the whole encounter. When the form is opened again, row 1
then shows the dose or time of row 2. Entries in an emergency will often have a blank.

The log is therefore one text box, one line for each treatment, starting with the time. The saved form
shows the lines run together, so each should end with a full stop. `emergency-assessment.test.ts` shows
the engine fault. If that test fails after an upgrade, consider a repeating entry in a new form version.

- The log does not order, dispense or charge for a medicine.
- Two people must not edit the same form at the same time: they would be changing the same text.

## 2. Concepts

⚠ **Terminology owner.** Every new CIEL code was read from the *DiagnosesStarterKit* export that
`content-common` ships. The others are already used in this repository. Those exports have no fitting term
for the concepts in `emergency-opd-ipd.csv`, so they are local and unmapped. The full CIEL was not
searched. In particular: snake bite, airway obstruction, severe dehydration, mechanism and place of injury,
and emergency outcome.

Keep that file name after `concepts.csv` in the alphabet. Concept files load in that order, and the
emergency signs reuse three signs from `concepts.csv`.

*Referred* is local. CIEL 167731, which OPD uses for it, is *Internal facility transfer/referral*.

## 3. Access

⚠ The approved module matrix has no emergency row. The form and its encounter type belong to **General
Consultation**. Nurse, Physician Assistant, Facility in-charge and Systems Administrator can use it.
**Midwives cannot**, although obstetric emergencies are theirs. No role or privilege changed.

## 4. ⚠ Open items

For the clinical team:

1. Is the sign list right? Anaphylaxis, severe trauma, severe burns and contagious disease are Triage signs
   outside NDE2, so they are not listed here.
2. Should adults have signs and a colour at Triage?
3. Is one text box enough for the treatment log until rows can be separate?
4. Are the lists for mechanism, place, animal and poison right? The DAK gives none.
5. Should the form ask whether an injury was an accident, violence or self-harm? It does not. Violence
   needs the privacy rules of EMR.GBV.
6. Is an outcome needed for a patient who leaves before the emergency ends?

For the MOH:

7. Who may use this form, and may midwives?

## 5. Not covered

Trauma score (NDE3, waits for Q5), body diagram (NDE5, FXNREQ.N4), templates for common emergencies
(FXNREQ.N3), registration with minimal details (FXNREQ.N1), and DT.TRI.1 to 7, which belong to Triage.
