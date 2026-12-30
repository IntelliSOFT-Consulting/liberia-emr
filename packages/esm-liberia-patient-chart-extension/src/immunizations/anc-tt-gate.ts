import { fhirBaseUrl, getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { decideTtGate, recordedTetanusText, TT_HISTORY_UNAVAILABLE, ttCalendarDate, type TtGateCode } from './anc-tt.ts';
import { historyBelongsToPatient } from './pediatric-pfizer.ts';
import { loadHistory, sequenceHistoryUrls } from './load-history.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';

/**
 * Form-engine expression helper for the ANC forms' Date-of-TT1..TT5 questions.
 * Always returns a Promise so a calculateExpression can chain `.then(code => code)`.
 * An empty date resolves to `allowed` without reading the chart: there is nothing
 * to reconcile yet. `canonicalDoseId` is a literal `'TD1'`..`'TD5'` supplied by the
 * form expression for the specific question it is attached to, not a vaccine
 * concept lookup — each Date-of-TT field always represents exactly one dose.
 */
export function ttAdministrationGate(
  patientUuid: string,
  canonicalDoseId: string,
  ttDate: string | Date | null | undefined,
  editingEncounterUuid: string,
): Promise<TtGateCode> {
  const date = ttCalendarDate(ttDate);
  if (!date) {
    return Promise.resolve('allowed');
  }
  if (!patientUuid?.trim()) {
    return Promise.resolve('unresolved');
  }
  return loadTtGate(patientUuid, canonicalDoseId, date, editingEncounterUuid);
}

async function loadTtGate(
  patientUuid: string,
  canonicalDoseId: string,
  ttDate: string,
  editingEncounterUuid: string,
): Promise<TtGateCode> {
  try {
    const { config, loaded } = await loadTetanusHistory(patientUuid);
    return decideTtGate({
      patientUuid,
      canonicalDoseId,
      ttDate,
      editingEncounterUuid,
      fhir: loaded.fhir,
      encounters: loaded.encounters,
      config,
    });
  } catch (error) {
    console.error('Failed to evaluate ANC Date-of-TT eligibility', error);
    return 'unresolved';
  }
}

/** Form-engine expression helper: the tetanus doses already on file, as text for a read-only field. */
export async function recordedTetanusDoses(patientUuid: string, editingEncounterUuid: string): Promise<string> {
  try {
    const { config, loaded } = await loadTetanusHistory(patientUuid);
    return recordedTetanusText({
      patientUuid,
      editingEncounterUuid,
      fhir: loaded.fhir,
      encounters: loaded.encounters,
      config,
    });
  } catch (error) {
    console.error('Failed to load recorded tetanus doses', error);
    return TT_HISTORY_UNAVAILABLE;
  }
}

async function loadTetanusHistory(patientUuid: string) {
  const urls = sequenceHistoryUrls(patientUuid, fhirBaseUrl, restBaseUrl);
  const [config, loaded] = await Promise.all([
    getConfig<{ routineImmunizations: SequenceIdentityConfig }>(MODULE_NAME),
    loadHistory(urls.fhirUrl, urls.encounterUrl, async (url) => (await openmrsFetch(url)).data),
  ]);
  if (!historyBelongsToPatient(patientUuid, loaded.fhir, loaded.encounters)) {
    throw new Error('History belongs to another patient');
  }
  return { config: config.routineImmunizations, loaded };
}
