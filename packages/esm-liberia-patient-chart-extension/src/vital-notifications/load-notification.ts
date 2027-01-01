import { allPages, type Page } from '../immunizations/load-history.ts';
import { loadLetter, type Get, type Representations } from '../print-letters/load-letter.ts';
import type { SensitiveStatus } from '../sensitive-values/sensitive-values.ts';
import type { VitalNotificationsConfig } from './notification-config.ts';
import type { NotificationEncounter, NotificationPatient, NotifiedRecord } from './notification.ts';

export interface NotificationList {
  /** False at central, which prints no notifications. */
  available: boolean;
  results?: NotifiedRecord[];
  /** A record was left out because its values are hidden. */
  hidden?: boolean;
  /** A death is recorded, and there is no Death Notification to print from. */
  deathWithoutForm?: boolean;
  /** There are two Death Notifications, and a client dies once. */
  severalDeaths?: boolean;
  /** Two records hold births of what can be one delivery. */
  birthsCloseTogether?: boolean;
}

const encode = encodeURIComponent;
export const endpoint = 'liberiaemr/vitalnotifications';

const LOCATION = 'uuid,display,stateProvince,countyDistrict,cityVillage,tags:(uuid)';
const OBS = 'uuid,voided,concept:(uuid,display),value:(uuid,display)';
const ASK: Representations = {
  encounter:
    'custom:(uuid,voided,encounterDatetime,patient:(uuid),encounterType:(uuid),visit:(uuid),form:(uuid,name,version),' +
    `location:(${LOCATION},parentLocation:(${LOCATION},parentLocation:(${LOCATION}))),` +
    'encounterProviders:(uuid,voided,auditInfo,provider:(uuid,display,person:(uuid,display))),' +
    `obs:(${OBS},groupMembers:(${OBS})))`,
  patient:
    'custom:(uuid,identifiers:(uuid,identifier,preferred,voided,identifierType:(uuid,display)),' +
    'person:(uuid,display,gender,birthdate,birthdateEstimated,dead,deathDate,causeOfDeath:(uuid,display),causeOfDeathNonCoded,' +
    'preferredAddress:(address1,address2,cityVillage,countyDistrict,stateProvince),' +
    'attributes:(voided,value,attributeType:(uuid))))',
};

interface LaborEncounter {
  voided?: boolean;
  encounterDatetime: string;
  visit?: { uuid?: string } | null;
  obs?: Array<{ voided?: boolean; concept?: { uuid?: string }; value?: { display?: string } | string | number | null }> | null;
}

/** The delivery method of the same visit. Empty when there is none or more than one, and null when it could not be read. */
async function deliveryMethod(
  encounter: NotificationEncounter, patientUuid: string, config: VitalNotificationsConfig, rest: string, get: Get,
): Promise<string | null> {
  if (!encounter.visit?.uuid) return '';
  try {
    const saved = await allPages<LaborEncounter>(
      `${rest}/encounter?patient=${encode(patientUuid)}&encounterType=${encode(config.laborEncounterTypeUuid)}` +
        '&v=custom:(uuid,voided,encounterDatetime,visit:(uuid),obs:(uuid,voided,concept:(uuid),value:(uuid,display)))&limit=100',
      false, (url) => get<Page>(url),
    );
    const answers = saved
      .filter((one) => !one.voided && one.visit?.uuid === encounter.visit?.uuid)
      .flatMap((one) => one.obs ?? [])
      .filter((one) => !one.voided && one.concept?.uuid === config.deliveryMethodConceptUuid);
    // Nothing says which of two answers is the one for this baby.
    if (answers.length !== 1) return '';
    const { value } = answers[0];
    return (value && typeof value === 'object' && value.display) || '';
  } catch (error) {
    console.error('The delivery method could not be read', error);
    return null;
  }
}

/** Everything that the sheet needs, read from the server now, under the rules of the letters. */
export async function loadNotification(
  record: NotifiedRecord, patientUuid: string, config: VitalNotificationsConfig, rest: string, get: Get,
) {
  const [{ encounter, patient, schema }, status] = await Promise.all([
    loadLetter(record.encounter, patientUuid, rest, get, ASK),
    get<SensitiveStatus>(`${rest}/liberiaemr/sensitivevalues?patient=${encode(patientUuid)}`),
  ]);
  // The layout names the questions of the form, so nothing can be printed without it.
  if (!schema) throw new Error('The form of the record could not be loaded');
  return {
    encounter: encounter as NotificationEncounter,
    patient: patient as NotificationPatient,
    schema,
    delivery: record.kind === 'BIRTH' ? await deliveryMethod(encounter, patientUuid, config, rest, get) : '',
    hidesCause: status.enabled,
  };
}
