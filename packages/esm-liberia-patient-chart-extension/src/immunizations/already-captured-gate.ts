import { fhirBaseUrl, getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import {
  canonicalDoseForVaccineConcept,
  doseRecordedTwiceText,
  evaluateAlreadyCapturedDoseFromChart,
  otherDoseRecords,
  type AlreadyCapturedCode,
} from './already-captured.ts';
import { loadHistory, sequenceHistoryUrls } from './load-history.ts';
import { historyBelongsToPatient } from './pediatric-pfizer.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';

/**
 * Form-engine expression helper. Always returns a Promise so a calculateExpression
 * can chain `.then(code => code)`.
 *
 * `already-given` means this canonical dose is already in immunization history.
 * `unresolved` means that fact could not be checked and the save must stop.
 * Td, Pediatric Pfizer, and HPV resolve to `allowed` here. Their gates remain
 * the duplicate authority, and Pediatric Pfizer dose 1 keeps its history-outage
 * warning.
 */
export function alreadyCapturedVaccineGate(
  patientUuid: string,
  birthDate: string,
  evaluationDate: unknown,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
): Promise<AlreadyCapturedCode> {
  return loadAlreadyCapturedVaccineGate(
    patientUuid,
    birthDate,
    evaluationDate,
    vaccineConceptUuid,
    editingEncounterUuid,
  );
}

async function loadAlreadyCapturedVaccineGate(
  patientUuid: string,
  birthDate: string,
  evaluationDate: unknown,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
): Promise<AlreadyCapturedCode> {
  try {
    const config = await getConfig<{ routineImmunizations: SequenceIdentityConfig }>(MODULE_NAME);
    return await evaluateAlreadyCapturedDoseFromChart({
      patientUuid,
      birthDate,
      evaluationDate,
      vaccineConceptUuid,
      editingEncounterUuid,
      config: config.routineImmunizations,
      fhirBaseUrl,
      restBaseUrl,
      fetchPage: async (url) => (await openmrsFetch(url)).data,
    });
  } catch (error) {
    console.error('Failed to check whether this vaccine was already recorded', error);
    const vaccine = vaccineConceptUuid?.trim() ?? '';
    if (!vaccine) return 'allowed';
    return 'unresolved';
  }
}

/**
 * Form-engine expression helper: names the other dates on which the dose of this row is recorded, for
 * every vaccine. It decides nothing. When the history cannot be read it is empty, and the checks refuse.
 */
export async function doseRecordedTwice(
  patientUuid: string, vaccineConceptUuid: string, editingEncounterUuid: string,
): Promise<string> {
  try {
    if (!vaccineConceptUuid?.trim()) return '';
    const config = (await getConfig<{ routineImmunizations: SequenceIdentityConfig }>(MODULE_NAME)).routineImmunizations;
    const match = canonicalDoseForVaccineConcept(vaccineConceptUuid, config);
    if (match.status !== 'dose') return '';
    const urls = sequenceHistoryUrls(patientUuid, fhirBaseUrl, restBaseUrl);
    const { fhir, encounters } = await loadHistory(urls.fhirUrl, urls.encounterUrl, async (url) => (await openmrsFetch(url)).data);
    if (!historyBelongsToPatient(patientUuid, fhir, encounters)) return '';
    return doseRecordedTwiceText(otherDoseRecords({
      patientUuid: patientUuid.trim(), doseId: match.doseId, editingEncounterUuid, fhir, encounters, config,
    }));
  } catch (error) {
    console.error('Failed to look for other records of this dose', error);
    return '';
  }
}
