import { fhirBaseUrl, getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { storedBirthDate } from './estimated-age-gate.ts';
import {
  evaluatePediatricPfizerAdministration,
  type PediatricPfizerGateCode,
} from './pediatric-pfizer.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';

/**
 * Form-engine expression helper. Always returns a Promise so a calculateExpression
 * can chain `.then(code => code)`. Vaccines other than Pediatric Pfizer resolve
 * to `allowed` without reading the chart. Age, configuration, date, and dose 2
 * history failures resolve to `unresolved` and must not be saved. An age-eligible
 * dose 1 whose history cannot be loaded resolves to `history-unavailable-dose1`.
 * That code is a warning: it does not by itself block the save, and it does not
 * mean the chart was checked and found empty.
 *
 * The patient argument is the form's active patient. History is loaded for that
 * patient only, and a page or record for anyone else stays unresolved.
 *
 * `showsEstimatedAge` is true from a form that tells the user when the age is estimated (LE-685), as for
 * HPV. The setting is `vaccinesOnEstimatedAge`. When it is false the result is `age-estimated`.
 */
export function pediatricPfizerAdministrationGate(
  patientUuid: string,
  birthDate: string,
  evaluationDate: string,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
  dose1ConceptUuid: string,
  dose2ConceptUuid: string,
  showsEstimatedAge?: boolean,
): Promise<PediatricPfizerGateCode> {
  return loadPediatricPfizerGate(
    patientUuid,
    birthDate,
    evaluationDate,
    vaccineConceptUuid,
    editingEncounterUuid,
    dose1ConceptUuid,
    dose2ConceptUuid,
    showsEstimatedAge === true,
  );
}

async function loadPediatricPfizerGate(
  patientUuid: string,
  birthDate: string,
  evaluationDate: string,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
  dose1ConceptUuid: string,
  dose2ConceptUuid: string,
  showsEstimatedAge: boolean,
): Promise<PediatricPfizerGateCode> {
  try {
    const config = await getConfig<{ routineImmunizations: SequenceIdentityConfig }>(MODULE_NAME);
    return await evaluatePediatricPfizerAdministration({
      patientUuid,
      birthDate,
      evaluationDate,
      vaccineConceptUuid,
      editingEncounterUuid,
      dose1ConceptUuid,
      dose2ConceptUuid,
      config: config.routineImmunizations,
      readStoredBirthDate: showsEstimatedAge ? () => storedBirthDate(patientUuid) : undefined,
      fhirBaseUrl,
      restBaseUrl,
      fetchPage: async (url) => (await openmrsFetch(url)).data,
    });
  } catch (error) {
    console.error('Failed to evaluate Pediatric Pfizer eligibility', error);
    return 'unresolved';
  }
}
