# Vaccines on an estimated birth date (LE-685)

**An interim rule, awaiting clinical confirmation.** The product owner decided it. No guideline or other
clinical source is behind it. It is **off** in every release, and on only on the facility dev server.

HPV has the same rule with its own setting, `hpvOnEstimatedAge`, which is on:
[LE-681](../architecture/immunization-sequence-validation.md#estimated-birth-date-le-681).

## Why

The chart gives an estimated birth date only as a year, or as a year and month for a young child. The checks of
the Immunization form need a full date. They refused these children with a wrong reason ("too old", "history
could not be checked"), or skipped a check without saying so.

## The rule, from Immunization form 1.19

Registration stores a full estimated date, worked out from the age that was entered. The checks use that date
and the visit date. The form never completes a year or a month with a day of its own. No age limit, dose or
strength is changed.

| Check | Setting on | Setting off |
| --- | --- | --- |
| BCG | Given when the visit is before 11 months of age | Refused: the birth date is estimated |
| OPV0 | Refused: birth to day 7 needs an exact birth date | The same |
| Pediatric Pfizer 1 | Given from the 5th birthday to the day before the 12th | Refused: the birth date is estimated |
| Pediatric Pfizer 2 | Given 28 days after dose 1. It has no age limit of its own | Refused: the birth date is estimated |
| Vitamin A | The one strength for the age is offered: Blue 6–11 months, Red 12–59 months | No strength is offered, and a note gives the reason |
| Too-early warning and required return date, all routine doses | Work from the estimated date | Do not work, as before |
| Routine schedule | Worked out from the estimated date and marked as estimated. OPV0 shows *Birth date is estimated* | Doses that are not recorded show *Birth date is estimated* |
| Td, and vaccines without an age rule | No change | No change |

- **Confirming the age.** *Estimated age* beside the vaccine, and above the Vitamin A strength, asks the user to
  confirm the age with the caregiver. This is what HPV does: a note that does not stop the save and **is not
  stored**. A saved record does not show that the age was estimated or confirmed.
- **Outside the limit**, also by one day: refused. The message says that the age comes from an estimated birth
  date, and that a correction in registration changes the result.
- **The estimated date cannot be read:** refused. Nothing is assumed.
- BCG and OPV0 are in the list for every child up to 18 years with an estimated birth date, as HPV1 is, so that
  the reason can be read.
- All other checks (duplicates, dose order, intervals) are as before. So is every check for an exact birth date.

### Changes after the visit

- **The birth date is corrected.** A form or schedule that is opened afterwards uses the new date. Saved doses
  are not changed. When a visit is edited, a BCG, OPV0 or Vitamin A dose that no longer fits the age is
  refused, and an unchanged Pediatric Pfizer row may stay, as it already was for exact dates.
- **An old visit is edited.** The age is the age on the visit date, not today's.
- **The setting is switched off** after doses were saved on an estimate. The doses stay and still count. A visit
  that holds such a dose cannot be saved again until an exact birth date is in registration.
- **A dose dated before the estimated birth date.** The schedule asks for reconciliation: the estimate or the
  dose date is wrong.

## The setting

`vaccinesOnEstimatedAge` in `routineImmunizations` is `false` in `config-national.json`. The dev server runs the
same images as a facility, so a configuration file cannot tell them apart. The environment does:

- `VACCINES_ON_ESTIMATED_AGE=true` on the frontend container makes its nginx answer
  `config-environment.json`, the last configuration file, with the setting on. This follows `LEGACY_ADMIN_UI`
  on the gateway: one variable, `false` in the image and the compose files, passed as `true` on the command line
  by the dev deploy. A value other than `true` or `false` stops the container from starting.
- The central server, its dev server included, keeps it off.

To switch it by hand, recreate the frontend with the other value, then reload the page in the browser.
[`qa/frontend/verify-environment-config.sh`](../../qa/frontend/verify-environment-config.sh) checks the defaults.
Once the rule is confirmed for care, set `vaccinesOnEstimatedAge` to `true` in `config-national.json`.

The form needs the chart extension of the same release. With an older extension, or form 1.18 with this one, the
checks refuse as before.

## Questions for the clinician

1. **BCG:** may it be given when the age is an estimate under 11 months?
2. **OPV0:** is it right to refuse it always on an estimated birth date? What should be done for a newborn whose
   day of birth is not known?
3. **Pediatric Pfizer dose 1:** may it be given when the estimated age is 5 to 11 years? And dose 2, when dose 1
   was given on an estimate?
4. **Vitamin A:** may the strength (Blue 100,000 IU or Red 200,000 IU) be chosen on an estimated age?
5. **Near a limit:** what should be done when the estimate is close to one, for example 10 or 12 months for BCG
   and Vitamin A? Today the limit is applied to the day, although an estimate can be wrong by months.
6. **OPV, Penta and the other routine doses:** may "too early" and the return date be worked out from an estimate?
7. **Confirmation:** is the note enough, or must the form require an answer and store that the age was estimated,
   who confirmed it and how? This applies to HPV too.
