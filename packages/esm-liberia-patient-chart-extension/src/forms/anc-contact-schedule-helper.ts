import { getConfig, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { formDateText } from '../immunizations/clinical-date.ts';
import { loadEncounters, sequenceHistoryUrls } from '../immunizations/load-history.ts';
import { historyBelongsToPatient } from '../immunizations/pediatric-pfizer.ts';
import type { TdHistoryEncounter } from '../immunizations/td-pregnancy.ts';
import { ancContactHistory, ancContactScheduleText, type AncContactHistory } from './anc-contact-schedule.ts';
import type { LabourEpisodeConfig } from './labour-episode.ts';

const MODULE_NAME = '@liberiaemr/esm-liberia-patient-chart-extension';
const REUSE_MS = 10_000;

type Loaded = { config: LabourEpisodeConfig; encounters: TdHistoryEncounter[] };
let last: { key: string; at: number; pending: boolean; result: Promise<Loaded> } | undefined;

/**
 * Form-engine expression helper: the ANC contact schedule as text for a read-only field. It never
 * rejects, so a history that cannot be read does not stop the form. Concept and encounter type UUIDs
 * come from the form expression (`${var.*}`).
 */
export async function ancContactSchedule(
  patientUuid: string,
  visitDate: unknown,
  enteredWeeks: unknown,
  enteredLmp: unknown,
  editingEncounterUuid: string,
  followUpEncounterTypeUuid: string,
  gestationalAgeConceptUuid: string,
  earlierGestationalAgeConceptUuid: string,
  lmpConceptUuid: string,
  earlierLmpConceptUuid: string,
): Promise<string> {
  const visit = formDateText(visitDate).slice(0, 10);
  const hasWeeks = enteredWeeks !== null && enteredWeeks !== undefined && enteredWeeks !== '';
  let history: AncContactHistory | null = null;
  try {
    const { config, encounters } = await load(patientUuid, editingEncounterUuid, !hasWeeks);
    if (visit) {
      history = ancContactHistory({
        encounters,
        config,
        followUpEncounterTypeUuid,
        concepts: {
          gestationalAge: [gestationalAgeConceptUuid, earlierGestationalAgeConceptUuid],
          lmp: [lmpConceptUuid, earlierLmpConceptUuid],
        },
        visitDate: visit,
        editingEncounterUuid,
      });
    }
  } catch (error) {
    console.error('Failed to load the ANC visits of this pregnancy', error);
  }
  return ancContactScheduleText({
    visitDate: visit,
    enteredWeeks: hasWeeks ? Number(enteredWeeks) : null,
    enteredLmp: formDateText(enteredLmp) || null,
    history,
  });
}

/**
 * The form asks again on every key typed in the gestational age. Those calls share one load, which also
 * keeps the answers in the order they were asked for. Opening another form loads again.
 */
function load(patientUuid: string, editingEncounterUuid: string, opening: boolean): Promise<Loaded> {
  const patient = patientUuid?.trim() ?? '';
  const key = `${patient} ${editingEncounterUuid ?? ''}`;
  if (last?.key === key && (last.pending || (!opening && Date.now() - last.at < REUSE_MS))) {
    return last.result;
  }
  const entry = { key, at: Date.now(), pending: true, result: fetchVisits(patient) };
  last = entry;
  entry.result.then(
    () => { entry.pending = false; },
    () => { if (last === entry) last = undefined; },
  );
  return entry.result;
}

async function fetchVisits(patientUuid: string): Promise<Loaded> {
  const { encounterUrl } = sequenceHistoryUrls(patientUuid, '', restBaseUrl);
  const [config, encounters] = await Promise.all([
    getConfig<LabourEpisodeConfig>(MODULE_NAME),
    loadEncounters(encounterUrl, async (url) => (await openmrsFetch(url)).data),
  ]);
  if (!historyBelongsToPatient(patientUuid, [], encounters)) {
    throw new Error('History belongs to another patient');
  }
  return { config, encounters: encounters as unknown as TdHistoryEncounter[] };
}
