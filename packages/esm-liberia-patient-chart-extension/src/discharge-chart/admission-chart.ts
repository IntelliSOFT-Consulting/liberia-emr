/**
 * The Discharge Summary's lists of results and medicines (LE-668): what belongs to this admission,
 * and the line of text for each. No React and no requests here.
 *
 * Nothing is judged: a result is flagged only when the server flags it, and a medicine is never
 * sorted into "for the ward" or "for home".
 */

export type ChartSource = 'results' | 'medicines' | 'homeMedicines';

/**
 * Whether an empty list means that there is none. Every list starts from the orders of the patient, and the server
 * answers a user who may not read them with an empty list and no error.
 */
export function readsChart(source: ChartSource, has: (privilege: string) => boolean): boolean {
  if (!has('Get Orders') && !has('Read Module Orders')) return false;
  return source === 'results' ? has('Manage Laboratory') && has('Get Observations') : has('Manage Pharmacy');
}

export interface Ref {
  uuid?: string;
  display?: string;
}

export interface ChartEncounter {
  uuid: string;
  encounterDatetime: string;
  encounterType?: Ref;
  form?: Ref | null;
}

export interface ChartObs {
  uuid: string;
  obsDatetime: string;
  voided?: boolean;
  status?: string | null;
  interpretation?: string | null;
  concept?: Ref & { units?: string | null };
  value?: string | number | boolean | Ref | null;
  order?: Ref | null;
  groupMembers?: ChartObs[] | null;
}

export interface ChartOrder {
  uuid: string;
  action?: string;
  previousOrder?: Ref | null;
  dateActivated: string;
  scheduledDate?: string | null;
  dateStopped?: string | null;
  autoExpireDate?: string | null;
  fulfillerStatus?: string | null;
  concept?: Ref | null;
  drug?: Ref | null;
  dosingType?: string;
  dose?: number | null;
  doseUnits?: Ref | null;
  route?: Ref | null;
  frequency?: Ref | null;
  asNeeded?: boolean;
  asNeededCondition?: string | null;
  duration?: number | null;
  durationUnits?: Ref | null;
  dosingInstructions?: string | null;
  quantity?: number | null;
  quantityUnits?: Ref | null;
}

export interface StayIdentity {
  admissionEncounterTypeUuid: string;
  dischargeEncounterTypeUuid: string;
  admissionFormUuid: string;
}

/** The time this admission covers. Items before `start` or after `leftWard` are marked, not hidden. */
export interface Stay {
  visitStart: Date;
  start: Date;
  /** Where `start` comes from. `visit` means that the admission date is not known. */
  startSource: 'ward' | 'form' | 'visit';
  /** Confirmed on the Wards page, when the user may see it. */
  leftWard: Date | null;
  /** Nothing later than this is listed: now, the end of the visit, or the date of the summary being edited. */
  end: Date;
}

export type Tag =
  | 'flagged'
  | 'preliminary'
  | 'noResult'
  | 'beforeAdmission'
  | 'afterDischarge'
  | 'stopped'
  | 'ended'
  | 'notStarted';

export interface ChartRow {
  id: string;
  /** Exactly what is added to the summary. */
  text: string;
  tags: Tag[];
}

export interface ChartRows {
  rows: ChartRow[];
  /** Dated after `stay.end`. Counted so that they are not left out in silence. */
  later: number;
  /** Medicines that have stopped or ended, left out of the list for home. */
  past: number;
}

/** "30-Dec-2026" */
export type DateText = (date: Date) => string;

const time = (value: string | null | undefined) => (value ? new Date(value).getTime() : NaN);

export function findStay(input: {
  visitStart: string;
  visitStop?: string | null;
  encounters: ChartEncounter[];
  identity: StayIdentity;
  /** Date of the summary being edited, or null for a new one. */
  summaryDate: string | null;
  now: Date;
}): Stay {
  const { encounters, identity, summaryDate, now } = input;
  const visitStart = new Date(input.visitStart);
  if (Number.isNaN(visitStart.getTime())) throw new Error('The visit has no start date');
  const stop = time(input.visitStop);
  let end = summaryDate ? time(summaryDate) : now.getTime();
  if (Number.isNaN(end)) throw new Error('The summary has no date');
  if (!summaryDate && stop < end) end = stop;

  const upToEnd = (match: (encounter: ChartEncounter) => boolean) =>
    encounters
      .filter((encounter) => match(encounter) && time(encounter.encounterDatetime) <= end)
      .map((encounter) => time(encounter.encounterDatetime))
      .sort((a, b) => a - b);

  // The latest one: a client can be discharged and admitted again in one visit.
  const ward = upToEnd((encounter) => encounter.encounterType?.uuid === identity.admissionEncounterTypeUuid).pop();
  const form = upToEnd((encounter) => encounter.form?.uuid === identity.admissionFormUuid).pop();
  const start = ward ?? form;
  const leftWard = upToEnd((encounter) => encounter.encounterType?.uuid === identity.dischargeEncounterTypeUuid)
    .filter((left) => start !== undefined && left >= start)
    .shift();
  return {
    visitStart,
    start: new Date(start ?? visitStart),
    startSource: ward !== undefined ? 'ward' : form !== undefined ? 'form' : 'visit',
    leftWard: leftWard === undefined ? null : new Date(leftWard),
    end: new Date(end),
  };
}

const sentence = (parts: Array<string | null | undefined | false>) => parts.filter(Boolean).join(', ');
const words = (value: string) => value.toLowerCase().replaceAll('_', ' ');

/** Marks that depend on the date. They are part of the saved text, because the reader sees no tags. */
function placeInStay(when: number, stay: Stay): { tag: Tag | null; note: string } {
  // Without an admission date, "before admission" cannot be known.
  if (stay.startSource !== 'visit' && when < stay.start.getTime()) {
    return { tag: 'beforeAdmission', note: ' Before this admission.' };
  }
  if (stay.leftWard && when > stay.leftWard.getTime()) {
    return { tag: 'afterDischarge', note: ' Recorded after leaving the ward.' };
  }
  return { tag: null, note: '' };
}

function valueText(obs: ChartObs): string | null {
  const { value } = obs;
  if (value === null || value === undefined || value === '') return null;
  if (typeof value === 'object') return value.display || null;
  if (typeof value === 'boolean') return value ? 'Yes' : 'No';
  if (typeof value === 'number') return obs.concept?.units ? `${value} ${obs.concept.units}` : String(value);
  return String(value).trim() || null;
}

/** A panel and its tests can each arrive as a result of their own, so each is kept once. */
function flatten(observations: ChartObs[]): ChartObs[] {
  const found = new Map<string, ChartObs>();
  const add = (obs: ChartObs) => {
    if (obs.voided) return;
    if (obs.groupMembers?.length) obs.groupMembers.forEach(add);
    else found.set(obs.uuid, obs);
  };
  observations.forEach(add);
  return [...found.values()];
}

const testName = (item: { concept?: Ref | null }) => item.concept?.display || 'Test with no name';

/** Results dated in the visit, then the tests of the visit that have none. */
export function resultRows(tests: ChartOrder[], observations: ChartObs[], stay: Stay, date: DateText): ChartRows {
  const end = stay.end.getTime();
  let later = 0;
  const results: Array<{ when: number; row: ChartRow }> = [];
  for (const obs of flatten(observations)) {
    const when = time(obs.obsDatetime);
    const value = valueText(obs);
    if (value === null || when < stay.visitStart.getTime()) continue;
    if (when > end) {
      later += 1;
      continue;
    }
    const place = placeInStay(when, stay);
    const flag = obs.interpretation && obs.interpretation !== 'NORMAL' ? words(obs.interpretation) : null;
    const preliminary = obs.status === 'PRELIMINARY';
    const notes = [flag, preliminary && 'preliminary'].filter(Boolean).join(', ');
    results.push({
      when,
      row: {
        id: obs.uuid,
        text: `${testName(obs)}: ${value}${notes ? ` (${notes})` : ''}, ${date(new Date(when))}.${place.note}`,
        tags: [flag && 'flagged', preliminary && 'preliminary', place.tag].filter(Boolean) as Tag[],
      },
    });
  }

  const resulted = new Set<string | undefined>();
  const collect = (obs: ChartObs) => {
    if (obs.voided) return;
    resulted.add(obs.order?.uuid);
    obs.groupMembers?.forEach(collect);
  };
  observations.forEach(collect);
  const waiting: Array<{ when: number; row: ChartRow }> = [];
  for (const order of tests) {
    const when = time(order.dateActivated);
    if (order.action === 'DISCONTINUE' || resulted.has(order.uuid)) continue;
    if (when < stay.visitStart.getTime() || when > end) continue;
    const state =
      order.fulfillerStatus === 'COMPLETED'
        ? 'marked as done, but no result found'
        : order.fulfillerStatus === 'DECLINED'
          ? 'declined by the laboratory, no result'
          : order.dateStopped
            ? 'order stopped, no result'
            : 'no result yet';
    waiting.push({
      when,
      row: {
        id: order.uuid,
        text: `${testName(order)}: ${state}, ordered ${date(new Date(when))}.`,
        tags: ['noResult'],
      },
    });
  }
  const newestFirst = (a: { when: number }, b: { when: number }) => b.when - a.when;
  return {
    rows: [...waiting.sort(newestFirst), ...results.sort(newestFirst)].map(({ row }) => row),
    later,
    past: 0,
  };
}

/** The prescription as it was written. */
export function doseText(order: ChartOrder): string {
  const instructions = order.dosingInstructions?.trim();
  if (order.dosingType?.endsWith('FreeTextDosingInstructions') || order.dosingType === 'FREE_TEXT') {
    return instructions || 'no dose written';
  }
  const amount = (value: number | null | undefined, unit: Ref | null | undefined) =>
    value === null || value === undefined ? null : `${value}${unit?.display ? ` ${unit.display}` : ''}`;
  const length = amount(order.duration, order.durationUnits);
  return (
    sentence([
      amount(order.dose, order.doseUnits),
      order.route?.display,
      order.frequency?.display,
      order.asNeeded && `as needed${order.asNeededCondition ? ` (${order.asNeededCondition})` : ''}`,
      length && `for ${length}`,
      instructions,
    ]) || 'no dose written'
  );
}

const pharmacy: Record<string, string> = {
  COMPLETED: 'Dispensed.',
  ON_HOLD: 'On hold at the pharmacy.',
  DECLINED: 'Not dispensed: closed by the pharmacy.',
};

/**
 * Medicines whose prescription overlaps the visit. The state is the one at `now`, also when an old
 * summary is edited: a medicine stopped since then must not read as current.
 */
export function medicineRows(
  orders: ChartOrder[],
  stay: Stay,
  now: Date,
  date: DateText,
  forHome: boolean,
): ChartRows {
  const replaced = new Set(orders.filter((order) => order.action === 'REVISE').map((order) => order.previousOrder?.uuid));
  let later = 0;
  let past = 0;
  const found: Array<{ when: number; current: boolean; row: ChartRow }> = [];
  for (const order of orders) {
    if (order.action === 'DISCONTINUE') continue;
    const activated = time(order.dateActivated);
    const start = time(order.scheduledDate) || activated;
    const stopped = time(order.dateStopped);
    const expires = time(order.autoExpireDate);
    // Any stop date counts, even one ahead of this computer's clock.
    const isStopped = !Number.isNaN(stopped);
    const isEnded = !isStopped && expires <= now.getTime();
    const over = isStopped ? stopped : isEnded ? expires : NaN;
    if (over < stay.visitStart.getTime()) continue;
    if (activated > stay.end.getTime()) {
      later += 1;
      continue;
    }
    const current = !isStopped && !isEnded;
    if (forHome && !current) {
      past += 1;
      continue;
    }
    const notStarted = current && start > now.getTime();
    const day = (value: number) => date(new Date(value));
    const state = isStopped
      ? `STOPPED ${day(stopped)}${replaced.has(order.uuid) ? ', replaced by a changed prescription' : ''}.`
      : isEnded
        ? `ENDED ${day(expires)}.`
        : notStarted
          ? `Not started: starts ${day(start)}.`
          : `Active on ${date(now)}${Number.isNaN(expires) ? '' : `, until ${day(expires)}`}.`;
    // With no admission date, stay.start is the start of the visit.
    const before = start < stay.start.getTime();
    const period = stay.startSource === 'visit' ? 'visit' : 'admission';
    const outside = before && over < stay.start.getTime();
    const after = Boolean(stay.leftWard && start > stay.leftWard.getTime());
    const name = order.drug?.display || order.concept?.display || 'Medicine with no name';
    const quantity =
      forHome && order.quantity
        ? `Quantity ${order.quantity}${order.quantityUnits?.display ? ` ${order.quantityUnits.display}` : ''}.`
        : null;
    found.push({
      when: start,
      current,
      row: {
        id: order.uuid,
        text: [
          `${name}: ${doseText(order)}.`,
          quantity,
          !notStarted && `Started ${day(start)}.`,
          state,
          pharmacy[order.fulfillerStatus ?? ''],
          outside ? `Before this ${period}.` : before ? `Started before this ${period}.` : null,
          after && 'Prescribed after leaving the ward.',
        ]
          .filter(Boolean)
          .join(' '),
        tags: [
          isStopped && 'stopped',
          isEnded && 'ended',
          notStarted && 'notStarted',
          before && 'beforeAdmission',
          after && 'afterDischarge',
        ].filter(Boolean) as Tag[],
      },
    });
  }
  found.sort((a, b) => Number(b.current) - Number(a.current) || b.when - a.when);
  return { rows: found.map(({ row }) => row), later, past };
}

/** Adds lines below what is already written, which is never changed. A line already there is not added twice. */
export function addLines(current: string | null | undefined, lines: string[]): { text: string; added: number } {
  const text = current ?? '';
  const present = new Set(text.split('\n').map((line) => line.trim()));
  const fresh = [...new Set(lines)].filter((line) => !present.has(line.trim()));
  if (!fresh.length) return { text, added: 0 };
  const separator = text.trim() ? (text.endsWith('\n') ? '' : '\n') : '';
  return { text: `${text.trim() ? text : ''}${separator}${fresh.join('\n')}`, added: fresh.length };
}
