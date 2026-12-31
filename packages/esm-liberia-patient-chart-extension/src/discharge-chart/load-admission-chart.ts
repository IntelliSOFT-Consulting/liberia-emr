import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { allPages, type Page } from '../immunizations/load-history.ts';
import { isPermissionDenied } from '../restricted-summary/permission.ts';
import {
  findStay,
  medicineRows,
  resultRows,
  type ChartEncounter,
  type ChartObs,
  type ChartOrder,
  type ChartRows,
  type ChartSource,
  type DateText,
  type Stay,
  type StayIdentity,
} from './admission-chart.ts';

/** Order types that OpenMRS core creates in every installation. */
const TEST_ORDER_TYPE = '52a447d3-a64a-11e3-9aeb-50e549534c5e';
const DRUG_ORDER_TYPE = '131168f4-15f5-102d-96e4-000c29c2a5d7';

/** Keeps the address of the request short. */
const CONCEPTS_PER_REQUEST = 40;

const ENCOUNTER_REP = 'custom:(uuid,encounterDatetime,encounterType:(uuid),form:(uuid))';
const TEST_REP =
  'custom:(uuid,action,dateActivated,dateStopped,fulfillerStatus,concept:(uuid,display))';
const OBS_FIELDS =
  'uuid,obsDatetime,voided,status,interpretation,concept:(uuid,display,units),value:(uuid,display),order:(uuid)';
// As the medications app asks for them.
const DRUG_REP =
  'custom:(uuid,action,previousOrder:ref,dateActivated,scheduledDate,dateStopped,autoExpireDate,fulfillerStatus,' +
  'concept:(uuid,display),drug:(uuid,display),dosingType,dose,doseUnits:ref,route:ref,frequency:ref,asNeeded,' +
  'asNeededCondition,duration,durationUnits:ref,dosingInstructions,quantity,quantityUnits:ref)';

export interface ChartRequest extends StayIdentity {
  source: ChartSource;
  patientUuid: string;
  /** The visit the form is open in. Not used when a saved summary is edited. */
  visitUuid: string;
  isEdit: boolean;
  /** The saved summary, or '' when it could not be found. */
  encounterUuid: string;
  /** The Discharge Summary form, to be sure that `encounterUuid` is a summary. */
  formUuid: string;
}

export type ChartResult =
  | { state: 'ready'; stay: Stay; readAt: Date; list: ChartRows }
  /** The server refused, or left out something that it counted. */
  | { state: 'refused' }
  /** No visit, or no saved summary, to take the dates from. */
  | { state: 'noStay' }
  | { state: 'failed' };

const getPage = async (url: string): Promise<Page> => (await openmrsFetch<Page>(url)).data;
const list = <T>(path: string) => allPages<T>(`${restBaseUrl}${path}&limit=100`, false, getPage);

const encode = encodeURIComponent;

type VisitRow = { uuid: string; startDatetime: string; stopDatetime?: string | null; patient?: { uuid: string } };
type SummaryRow = {
  encounterDatetime: string;
  patient?: { uuid: string };
  form?: { uuid: string } | null;
  visit?: { uuid: string } | null;
};

async function loadStay(request: ChartRequest, now: Date): Promise<Stay | null> {
  const { patientUuid } = request;
  let { visitUuid } = request;
  let summaryDate: string | null = null;
  if (request.isEdit) {
    if (!request.encounterUuid) return null;
    const { data: summary } = await openmrsFetch<SummaryRow>(
      `${restBaseUrl}/encounter/${encode(request.encounterUuid)}` +
        '?v=custom:(uuid,encounterDatetime,patient:(uuid),form:(uuid),visit:(uuid))',
    );
    // Another form can be open in the workspace. Never take its dates.
    if (summary?.patient?.uuid !== patientUuid || summary.form?.uuid !== request.formUuid) return null;
    visitUuid = summary.visit?.uuid ?? '';
    summaryDate = summary.encounterDatetime;
  }
  if (!visitUuid) return null;
  const [{ data: visit }, encounters] = await Promise.all([
    openmrsFetch<VisitRow>(
      `${restBaseUrl}/visit/${encode(visitUuid)}?v=custom:(uuid,startDatetime,stopDatetime,patient:(uuid))`,
    ),
    list<ChartEncounter>(`/encounter?patient=${encode(patientUuid)}&visit=${encode(visitUuid)}&v=${ENCOUNTER_REP}`),
  ]);
  if (visit?.patient?.uuid !== patientUuid) throw new Error('The visit belongs to another patient');
  return findStay({
    visitStart: visit.startDatetime,
    visitStop: visit.stopDatetime,
    encounters,
    identity: request,
    summaryDate,
    now,
  });
}

/** The server leaves out what the user may not read, without an error. */
class LeftOut extends Error {}

/** Every order, or an error when the server counts more than it lists. */
async function orders(patientUuid: string, orderType: string, representation: string) {
  let total = 0;
  const found = await allPages<ChartOrder>(
    `${restBaseUrl}/order?patient=${encode(patientUuid)}&orderTypes=${orderType}&excludeDiscontinueOrders=true` +
      `&v=${representation}&totalCount=true&limit=100`,
    false,
    async (url) => {
      const page: Page & { totalCount?: number } = await getPage(url);
      total = page.totalCount ?? 0;
      return page;
    },
  );
  if (found.length < total) throw new LeftOut('The server counts more orders than it lists');
  return found;
}

/** `order` is null when a result has none. It is missing when the server left it out. */
const orderLeftOut = (obs: ChartObs): boolean => !('order' in obs) || Boolean(obs.groupMembers?.some(orderLeftOut));

/** Results of the tests that were ever ordered for the patient, so one ordered before the visit is found too. */
async function loadResults(patientUuid: string) {
  const tests = await orders(patientUuid, TEST_ORDER_TYPE, TEST_REP);
  const concepts = [...new Set(tests.map((test) => test.concept?.uuid).filter(Boolean))] as string[];
  const batches: string[][] = [];
  for (let i = 0; i < concepts.length; i += CONCEPTS_PER_REQUEST) {
    batches.push(concepts.slice(i, i + CONCEPTS_PER_REQUEST));
  }
  const found = await Promise.all(
    batches.map((batch) =>
      list<ChartObs>(
        `/obs?patient=${encode(patientUuid)}&concepts=${batch.join(',')}` +
          `&v=custom:(${OBS_FIELDS},groupMembers:(${OBS_FIELDS}))`,
      ),
    ),
  );
  const observations = found.flat();
  // Its test would otherwise be listed as one that has no result.
  if (observations.some(orderLeftOut)) throw new LeftOut('The server left out the order of a result');
  return { tests, observations };
}

/** All of the list or none of it: a page that cannot be read makes the whole list `failed`. */
export async function loadAdmissionChart(request: ChartRequest, date: DateText): Promise<ChartResult> {
  const now = new Date();
  try {
    const stay = await loadStay(request, now);
    if (!stay) return { state: 'noStay' };
    if (request.source === 'results') {
      const { tests, observations } = await loadResults(request.patientUuid);
      return { state: 'ready', stay, readAt: now, list: resultRows(tests, observations, stay, date) };
    }
    const medicines = await orders(request.patientUuid, DRUG_ORDER_TYPE, DRUG_REP);
    const forHome = request.source === 'homeMedicines';
    return { state: 'ready', stay, readAt: now, list: medicineRows(medicines, stay, now, date, forHome) };
  } catch (error) {
    if (error instanceof LeftOut || isPermissionDenied(error)) return { state: 'refused' };
    console.error('Failed to load the chart for the discharge summary', error);
    return { state: 'failed' };
  }
}
