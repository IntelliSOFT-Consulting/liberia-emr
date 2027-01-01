import { clinicalDate } from './clinical-date.ts';
import schedule from './routine-schedule.json' with { type: 'json' };

/**
 * Estimated birth dates, for every vaccine check (LE-681 for HPV, LE-685 for the others).
 *
 * FHIR2 shortens an estimated birth date to its year, or its year and month. The checks need a full date,
 * so they use the estimated date that registration stored, and the form asks the user to confirm the age.
 * docs/metadata-specs/estimated-birth-date-vaccines.md has the rule, which waits for clinical confirmation.
 */

/** The setting does not allow an age from an estimated birth date. */
export const ESTIMATE_NOT_ALLOWED = 'not-allowed';
/** The estimated birth date in registration could not be read. */
export const ESTIMATE_NOT_READ = 'not-read';

export const ESTIMATED_AGE_NOTE = "The age is estimated. Confirm it with the child's caregiver before you give this vaccine.";
export const ESTIMATED_AGE_HPV_NOTE = 'The age is estimated. Confirm it with the girl or her caregiver before you give HPV.';

/** The whole window of OPV0 is days, so no estimate can show that it is open. */
export const EXACT_BIRTH_DATE_DOSE_ID = 'OPV0';

/** True when the chart gives the birth date as a year or a year and month. An exact one is given in full. */
export function isBirthDateEstimated(birthDate: unknown): boolean {
  return typeof birthDate === 'string' && /^\d{4}(-\d{2})?$/.test(birthDate.trim());
}

/** Whether the result of `resolveEstimatedBirthDate` is a date to work with. */
export function isEstimateUsed(estimate: unknown): estimate is string {
  return typeof estimate === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(estimate);
}

/**
 * '' for an exact birth date, which the caller then uses as it is. For an estimated one, the full date
 * that registration stored, or the reason why there is none.
 */
export async function resolveEstimatedBirthDate(input: {
  birthDate: unknown;
  isAllowed: boolean;
  readStoredBirthDate: () => Promise<string>;
}): Promise<string> {
  if (!isBirthDateEstimated(input.birthDate)) return '';
  if (!input.isAllowed) return ESTIMATE_NOT_ALLOWED;
  try {
    return clinicalDate(await input.readStoredBirthDate());
  } catch {
    return ESTIMATE_NOT_READ;
  }
}

/** The note beside a vaccine whose check uses the estimated age. '' for every other vaccine. */
export function estimatedAgeNoteFor(doseId: string, birthDate: unknown, estimate: unknown): string {
  if (!isBirthDateEstimated(birthDate)) return '';
  if (doseId === 'HPV1' || doseId === 'HPV2') return ESTIMATED_AGE_HPV_NOTE;
  if (!isEstimateUsed(estimate) || doseId === EXACT_BIRTH_DATE_DOSE_ID) return '';
  const hasAgeRule = doseId === 'PediatricPfizer1' || doseId === 'PediatricPfizer2'
    || schedule.some((dose) => dose.id === doseId);
  return hasAgeRule ? ESTIMATED_AGE_NOTE : '';
}
