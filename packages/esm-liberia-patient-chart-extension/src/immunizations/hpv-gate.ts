import { fhirBaseUrl, getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { evaluateHpvAdministration, type HpvGateCode } from './hpv.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';

/**
 * Form-engine expression helper. Always returns a Promise so a calculateExpression
 * can chain `.then(code => code)`. Vaccines other than HPV resolve to `allowed`
 * without reading the chart. A patient whose gender is not `female` or `f`
 * after lower-casing resolves to `not-female`. Age, sequence, duplicate, and history results come from
 * evaluateSequence. History that cannot be loaded fails closed, except an HPV1
 * decision that is already too young or too old from the birth date alone.
 *
 * `gender` is patient.gender as Form Engine received it. It is not inferred
 * from any other patient field.
 *
 * `showsEstimatedAge` is true from a form that tells the user when the age is estimated (LE-681). The
 * decision then uses the estimated birth date that registration stored, because `birthDate` holds only
 * its year or month. Set `hpvOnEstimatedAge` to false to refuse instead. If the stored date cannot be
 * read, the result is `unresolved`, as for a history that cannot be read.
 */
export function hpvAdministrationGate(
  patientUuid: string,
  gender: unknown,
  birthDate: string | Date,
  evaluationDate: string | Date,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
  hpv1ConceptUuid: string,
  hpv2ConceptUuid: string,
  showsEstimatedAge?: boolean,
): Promise<HpvGateCode> {
  return loadHpvGate(
    patientUuid,
    gender,
    birthDate,
    evaluationDate,
    vaccineConceptUuid,
    editingEncounterUuid,
    hpv1ConceptUuid,
    hpv2ConceptUuid,
    showsEstimatedAge === true,
  );
}

async function loadHpvGate(
  patientUuid: string,
  gender: unknown,
  birthDate: string | Date,
  evaluationDate: string | Date,
  vaccineConceptUuid: string,
  editingEncounterUuid: string,
  hpv1ConceptUuid: string,
  hpv2ConceptUuid: string,
  showsEstimatedAge: boolean,
): Promise<HpvGateCode> {
  try {
    const config = await getConfig<{ routineImmunizations: SequenceIdentityConfig }>(MODULE_NAME);
    return await evaluateHpvAdministration({
      patientUuid,
      gender,
      birthDate,
      evaluationDate,
      vaccineConceptUuid,
      editingEncounterUuid,
      hpv1ConceptUuid,
      hpv2ConceptUuid,
      config: config.routineImmunizations,
      readStoredBirthDate: showsEstimatedAge ? () => storedBirthDate(patientUuid) : undefined,
      fhirBaseUrl,
      restBaseUrl,
      fetchPage: async (url) => (await openmrsFetch(url)).data,
    });
  } catch (error) {
    console.error('Failed to evaluate HPV eligibility', error);
    return 'unresolved';
  }
}

async function storedBirthDate(patientUuid: string): Promise<string> {
  const url = `${restBaseUrl}/patient/${encodeURIComponent(patientUuid)}?v=custom:(uuid,person:(birthdate))`;
  const { data } = await openmrsFetch<{ person?: { birthdate?: string | null } }>(url);
  return data?.person?.birthdate?.slice(0, 10) ?? '';
}
