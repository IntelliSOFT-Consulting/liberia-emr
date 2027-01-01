import { getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { vitaminAAgeNoteFor } from '../forms/vitamin-a-supplementation.ts';
import { canonicalDoseForVaccineConcept } from './already-captured.ts';
import { ESTIMATE_NOT_READ, estimatedAgeNoteFor, isBirthDateEstimated, resolveEstimatedBirthDate } from './estimated-age.ts';
import type { RoutineConfig } from './routine-config.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';

/** The birth date as registration stored it, in full also when it is estimated. */
export async function storedBirthDate(patientUuid: string): Promise<string> {
  const url = `${restBaseUrl}/patient/${encodeURIComponent(patientUuid)}?v=custom:(uuid,person:(birthdate))`;
  const { data } = await openmrsFetch<{ person?: { birthdate?: string | null } }>(url);
  return data?.person?.birthdate?.slice(0, 10) ?? '';
}

/**
 * Form-engine expression helper, and the routine schedule's reader. '' for an exact birth date. For an
 * estimated one the date in registration, or `not-allowed` (setting `vaccinesOnEstimatedAge`) or `not-read`.
 */
export async function estimatedBirthDate(patientUuid: string, birthDate: unknown): Promise<string> {
  if (!isBirthDateEstimated(birthDate)) return '';
  try {
    const config = await getConfig<{ routineImmunizations: RoutineConfig }>(MODULE_NAME);
    return await resolveEstimatedBirthDate({
      birthDate,
      isAllowed: config.routineImmunizations.vaccinesOnEstimatedAge === true,
      readStoredBirthDate: () => storedBirthDate(patientUuid),
    });
  } catch (error) {
    console.error('Failed to read the estimated birth date', error);
    return ESTIMATE_NOT_READ;
  }
}

/**
 * Form-engine expression helper: asks to confirm the age, beside a vaccine whose check uses it. It reads
 * the estimate itself, because the engine works out all fields of an opening form at the same time.
 */
export async function estimatedAgeNote(
  patientUuid: string, birthDate: unknown, vaccineConceptUuid: string,
): Promise<string> {
  if (!isBirthDateEstimated(birthDate) || !vaccineConceptUuid) return '';
  try {
    const config = await getConfig<{ routineImmunizations: RoutineConfig }>(MODULE_NAME);
    const match = canonicalDoseForVaccineConcept(vaccineConceptUuid, config.routineImmunizations);
    if (match.status !== 'dose') return '';
    return estimatedAgeNoteFor(match.doseId, birthDate, await estimatedBirthDate(patientUuid, birthDate));
  } catch (error) {
    console.error('Failed to look up the vaccine for the estimated age', error);
    return '';
  }
}

/** Form-engine expression helper: the same for Vitamin A, and the reason when no strength is offered. */
export async function vitaminAAgeNote(patientUuid: string, birthDate: unknown, asOf: unknown): Promise<string> {
  return vitaminAAgeNoteFor(await estimatedBirthDate(patientUuid, birthDate), asOf);
}
