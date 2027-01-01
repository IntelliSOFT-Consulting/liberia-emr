import { allPages, type Page } from '../immunizations/load-history.ts';
import type { SensitiveStatus } from '../sensitive-values/sensitive-values.ts';
import type { FormSchema, LetterEncounter, LetterPatient } from './letter.ts';
import type { LetterKind, PrintLettersConfig } from './print-config.ts';

export const letterKinds: LetterKind[] = ['referral', 'dischargeSummary'];

/** Reads one address and returns the body of the answer. */
export type Get = <T>(url: string) => Promise<T>;

export interface SavedRecord {
  uuid: string;
  encounterDatetime: string;
  kind: LetterKind;
}

/** Why nothing was printed. */
export class NotPrintable extends Error {
  readonly reason: 'valuesShown' | 'gone';
  constructor(reason: 'valuesShown' | 'gone') {
    super(reason);
    this.reason = reason;
  }
}

const encode = encodeURIComponent;

/**
 * The saved records that can be printed, newest first. The server leaves out what this user may not view, so
 * the list is also the rule for who gets a button.
 */
export async function loadSavedRecords(patientUuid: string, config: PrintLettersConfig, rest: string, get: Get): Promise<SavedRecord[]> {
  const offered = letterKinds.filter((kind) => config[kind].encounterTypeUuid && config[kind].formUuids.length);
  const lists = await Promise.all(offered.map(async (kind) => {
    const saved = await allPages<{ uuid: string; encounterDatetime: string; voided?: boolean; form?: { uuid?: string } | null }>(
      `${rest}/encounter?patient=${encode(patientUuid)}&encounterType=${encode(config[kind].encounterTypeUuid)}` +
        '&v=custom:(uuid,voided,encounterDatetime,form:(uuid))&limit=100',
      false, (url) => get<Page>(url),
    );
    // Other forms save on the same type: a ward round note is an Inpatient Note as well.
    return saved
      .filter((one) => !one.voided && config[kind].formUuids.includes(one.form?.uuid ?? ''))
      .map(({ uuid, encounterDatetime }) => ({ uuid, encounterDatetime, kind }));
  }));
  return lists.flat().sort((a, b) => Date.parse(b.encounterDatetime) - Date.parse(a.encounterDatetime));
}

/** What is asked about the encounter and the client. The birth and death notifications ask for more. */
export interface Representations { encounter: string; patient: string }

const LOCATION = 'uuid,display,tags:(uuid)';
const OBS = 'uuid,voided,concept:(uuid,display),value:(uuid,display)';
const LETTER: Representations = {
  encounter:
    'custom:(uuid,voided,encounterDatetime,patient:(uuid),form:(uuid,name,version),' +
    `location:(${LOCATION},parentLocation:(${LOCATION},parentLocation:(${LOCATION}))),` +
    'encounterProviders:(uuid,voided,auditInfo,provider:(uuid,display,person:(uuid,display))),' +
    `obs:(${OBS},groupMembers:(${OBS},groupMembers:(${OBS}))),` +
    'diagnoses:(uuid,voided,rank,display,diagnosis:(coded:(uuid,display),nonCoded)))',
  patient:
    'custom:(uuid,identifiers:(uuid,identifier,preferred,voided,identifierType:(uuid,display)),' +
    'person:(uuid,display,gender,birthdate,birthdateEstimated))',
};

/** What the server returns to this user now. Never what is on the screen or typed in an open form. */
export async function loadLetter(
  encounterUuid: string, patientUuid: string, rest: string, get: Get, ask: Representations = LETTER,
) {
  const [status, encounter, patient] = await Promise.all([
    get<SensitiveStatus>(`${rest}/liberiaemr/sensitivevalues?patient=${encode(patientUuid)}`),
    get<LetterEncounter>(`${rest}/encounter/${encode(encounterUuid)}?v=${ask.encounter}`),
    get<LetterPatient>(`${rest}/patient/${encode(patientUuid)}?v=${ask.patient}`),
  ]);
  // Paper stays after the few minutes for which the values are shown (ADR 0016).
  if (status.enabled && (status.secondsLeft ?? 0) > 0) throw new NotPrintable('valuesShown');
  if (encounter.voided) throw new NotPrintable('gone');
  if (encounter.patient?.uuid !== patientUuid || patient.uuid !== patientUuid) throw new Error('The record belongs to another patient');
  let schema: FormSchema | null = null;
  try {
    const form = await get<FormSchema>(`${rest}/o3/forms/${encode(encounter.form?.uuid ?? '')}`);
    if (form?.pages?.length) schema = form;
  } catch (error) {
    // The letter says so, and lists the answers under the names of their concepts.
    console.error('The form of the record could not be loaded', error);
  }
  return { encounter, patient, schema };
}
