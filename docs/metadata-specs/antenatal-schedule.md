# Metadata specification: antenatal contact schedule and danger signs

Part of DAK process EMR.C, antenatal care (LE-664). Two additions to *ANC Initial Visit* (since v1.5) and *ANC
Follow-up Visit* (since v1.4) in `content-packages/content-liberia-mch/`. The rest of both forms is in
[mch.md](mch.md).

> Status: **first cut, not clinically approved.** Items marked ⚠ need the clinical team, the MOH or the
> terminology owner.

DAK source: the DAK document, traced in
[`../dak/traceability-antenatal-schedule.csv`](../dak/traceability-antenatal-schedule.csv).

## 1. ANC contact schedule

A read-only text after *Maternal Assessment*. It is worked out when the form opens and again when the
gestational age or the LMP changes. **Nothing from it is saved.** It shows when a form is filled or
edited, not when it is only viewed.

| Line | What it says |
| --- | --- |
| Gestational age at this visit | The weeks **entered on this form**. If none are entered, weeks and days from the LMP |
| The LMP | Its date and where it is from: this form, or the earlier visit that recorded it. Says if it gives other weeks than the entered ones |
| ANC visits already recorded | Each date in this pregnancy, with the weeks recorded then. Also visits after this one, when an older visit is edited |
| First contact | Only if it was after 12 completed weeks |
| No visit recorded here for | Contact weeks since the first visit that have none, with their dates |
| More than one visit for a contact | The contact and the dates |
| Next contact due | The next of 12, 20, 26, 30, 34, 36, 38 and 40 weeks, with its date |

**Rules**

- **The entered weeks win** over the LMP, because the provider may know better, for example from a
  scan. Both are shown when they differ.
- **Dates.** If the LMP agrees with the entered weeks, the date is exact. If not, it is "about": whole
  weeks leave up to 6 days open, and the text says so.
- **Unknown stays unknown.** Without weeks or an LMP there is no next contact. An LMP after the visit,
  or one that gives more than 45 weeks, is shown as not used. 45 is the highest value the form accepts.
- **Which contact a visit belongs to.** The last contact week it has reached, by the weeks recorded at
  that visit. A visit before 20 weeks belongs to the 12-week contact. ⚠ The DAK leaves the window of a
  contact "to be agreed", so the text never says "missed" or "late by".
- **After 40 weeks** it says that the schedule has no more contacts. It gives no advice.
- **This pregnancy** starts after the last delivery on file, as for the Gravida and Parity prefill. A
  visit from before the start by gestational age is listed as not counted, for a delivery that was
  never recorded here.
- **Visits counted:** both MCH forms in every version, and the withdrawn *1. ANC Form*. Two forms on one
  day are one visit. Visits at another facility are not known here.
- **If the visits cannot be loaded** the text says so, and still gives the next contact from the weeks
  entered. The form can be saved.

The **return date is not filled in**. It books the appointment, and the provider chooses it. The form has
no due date, risk score or list of tests due.

## 2. Danger signs

The first section on both forms: *Danger signs at this visit (select all that apply)*. **Not required**,
because the DAK does not say so.

| Answer | Saved as | In the DAK |
| --- | --- | --- |
| Vaginal bleeding | CIEL 147232 | Danger sign |
| Convulsions | CIEL 113054, as at Triage | Danger sign |
| Severe pain | `mch.anc-severe-pain`, local | Danger sign |
| Fluid leaking (waters) | CIEL 148968 *Amniotic fluid leaking* | Danger sign |
| No fetal movement | CIEL 1452 *No fetal movements* | Danger sign |
| Severe headache | CIEL 139081 | "Headache", with blood pressure of 140/90 or more |
| Blurred vision | CIEL 147104 | With blood pressure of 140/90 or more |
| Epigastric pain | CIEL 141128 | With blood pressure of 140/90 or more |
| None | CIEL 1107 | Added, so that blank means not recorded |

- **Blank:** a reminder. The form still saves.
- **Any sign:** a note that it needs urgent care and referral, and to use the Emergency Assessment and
  Referral forms. Midwives cannot open those two forms today ([emergency.md](emergency.md),
  [referral.md](referral.md)), so the note also says to ask a colleague who can.
- *None* together with a sign is refused.
- ⚠ The DAK marks these rules as *Proposed*. The last three signs show the note without looking at the
  blood pressure, which is more cautious than the DAK. *Severe* headache is WHO wording.

**No warning is shown twice.** The forms already warn about blood pressure, fetal heart rate and
presentation, and four patient flags repeat those on the chart. The danger sign note names none of them.
No patient flag was added for a danger sign: a flag stays until the next visit, and a sign such as a
convulsion is dealt with on the day. ⚠ See question 7.

## 3. Concepts

`concepts-anc-danger-signs-mch.csv` holds the question and *Severe pain in pregnancy*.

⚠ **Terminology owner.**

- The new CIEL codes (147232, 148968, 1452, 139081) were read from the *DiagnosesStarterKit* export that
  `content-common` ships. The full CIEL was not searched.
- That export has no plain *Severe pain*. The Triage concept of that name is in
  `content-liberia-opd-ipd`, which this package does not depend on.
- Is *Amniotic fluid leaking* right for a fluid that has not been examined yet?

## 4. Versions and readers

The versions before (1.4 and 1.3) are frozen as `var.form.anc-initial-visit.v1-4.uuid` and
`var.form.anc-follow-up-visit.v1-3.uuid`. They stay in the access model and in `ancFormUuids`, because they
hold tetanus dates. The programme rule and the list of forms for women only name the current version, as
before. The ANC visit table and the history shown to another facility read the encounter type, so
they need no change. No report reads the danger signs yet.

**Chart extension.** The schedule is the helper `ancContactSchedule` in
`esm-liberia-patient-chart-extension`. Publish that package and raise its pin in `distro.properties` after
the merge. Until then the form hides the schedule. Danger signs, the reminder, the note and saving
work without it.

## 5. ⚠ Questions for the clinical team

1. A first visit **before 12 weeks**: is the next contact at 12 weeks, as shown now, or at 20?
2. How many days before and after its week does a visit still count for a contact, and when is a
   contact missed?
3. When the entered weeks and the LMP differ, which one sets the schedule? When does a scan replace
   the LMP?
4. What should happen after 40 weeks without a delivery?
5. Are these the right danger signs? Should fever, reduced fetal movement, difficult breathing or
   severe swelling be added? Where must the pain be?
6. Should headache, blurred vision and epigastric pain need a high blood pressure before the note shows?
7. Should a danger sign also show as a flag on the chart, and until when?
8. Should the danger signs be required at every contact?
9. May midwives open the Emergency Assessment and Referral forms?
