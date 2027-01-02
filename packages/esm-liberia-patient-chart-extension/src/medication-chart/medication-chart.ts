/**
 * The medication chart (LE-710), without the screen. The server decides what may be recorded and who may do it
 * (MedicationChart.java). Nothing here works out a dose, or says that one is due or late.
 */

import type { PrescriptionsChecked } from '../allergy-check/allergy-check.ts';

export interface Named {
  uuid: string;
  display: string;
}

export type MedicineState = 'ACTIVE' | 'NOT_STARTED' | 'STOPPED' | 'ENDED' | 'FINISHED';
export type MedicineKind = 'REGULAR' | 'AS_NEEDED' | 'ONCE' | 'IN_WORDS';

/** One prescription, as ordered. A hidden one (ADR 0016) has only its uuid and state. */
export interface Medicine {
  uuid: string;
  state: MedicineState;
  canRecord: boolean;
  beforeAdmission?: boolean;
  hidden?: boolean;
  medicine?: string;
  /** The same for every prescription of this medicine, in any strength. */
  same?: string;
  kind?: MedicineKind;
  dose?: number | null;
  doseUnit?: Named | null;
  route?: Named | null;
  frequency?: string | null;
  asNeededFor?: string | null;
  instructions?: string | null;
  start?: string;
  end?: string | null;
  careSetting?: 'OUTPATIENT' | 'INPATIENT' | null;
}

/** An amount and a route, prescribed or given. */
export interface AmountAndRoute {
  amount?: number | string | null;
  unit?: Named | null;
  route?: Named | null;
}

export interface Dose {
  uuid: string;
  time: string;
  hidden?: boolean;
  order?: string;
  same?: string;
  medicine?: string;
  given?: boolean;
  amount?: number | null;
  amountText?: string | null;
  unit?: Named | null;
  route?: Named | null;
  /** Only when another amount or route was given than prescribed. */
  prescribed?: AmountAndRoute | null;
  reason?: Named | null;
  reasonText?: string | null;
  by?: string | null;
  recorded?: string;
  /** The record that this one corrected. */
  replaces?: string | null;
  corrected?: boolean;
  correctedBy?: string | null;
  correctedAt?: string | null;
  why?: string | null;
}

/** See ../allergy-check/allergy-check.ts. Null when the comparison could not be made. */
export type ChartAllergyCheck = PrescriptionsChecked | null;

export interface AllergyList {
  status: 'LISTED' | 'NONE' | 'NOT_RECORDED' | 'NOT_READ';
  names?: string[];
}

export interface Chart {
  now: string;
  /** Minutes from UTC on the server. */
  utcOffset?: number;
  admitted: boolean;
  admittedSince: string | null;
  leftAt: string | null;
  mayRecord: boolean;
  medicines: Medicine[];
  doses: Dose[];
  reasons: Named[];
  otherReason: string;
  routes: Named[];
  allergies?: AllergyList;
  allergyCheck?: ChartAllergyCheck;
}

export type Section = MedicineKind | 'HIDDEN' | 'OVER';

const SECTIONS: Section[] = ['REGULAR', 'AS_NEEDED', 'ONCE', 'IN_WORDS', 'HIDDEN', 'OVER'];

const isOver = ({ state }: Medicine) => state !== 'ACTIVE' && state !== 'NOT_STARTED';

/** Regular, as-needed and once-only medicines apart, then those that offer no further dose. Empty sections are left out. */
export function sections(medicines: Medicine[]): Array<{ section: Section; medicines: Medicine[] }> {
  const of = (medicine: Medicine): Section =>
    isOver(medicine) ? 'OVER' : medicine.hidden || !medicine.kind ? 'HIDDEN' : medicine.kind;
  return SECTIONS.map((section) => ({ section, medicines: medicines.filter((medicine) => of(medicine) === section) })).filter(
    (group) => group.medicines.length > 0,
  );
}

/** The records of this medicine that still count, newest first, from any prescription of it. */
export function dosesOf(medicine: Medicine, doses: Dose[]): Dose[] {
  return doses.filter((dose) => !dose.corrected && dose.same !== undefined && dose.same === medicine.same).reverse();
}

/**
 * The prescription of an open form, looked up again in the chart that was read last. `changed` when it has another state
 * than when the form opened, is hidden now, or is no longer there.
 */
export function readAnew(opened: Medicine, chart: Chart): { medicine: Medicine; changed: boolean } {
  const current = chart.medicines.find(({ uuid }) => uuid === opened.uuid);
  return { medicine: current ?? opened, changed: !current || current.state !== opened.state || Boolean(current.hidden) };
}

const DAY = 86_400_000;

/** Every dose of this stay from the last 24 hours that still counts, newest first, hidden ones too. */
export function lastDay(chart: Chart, now: Date): Dose[] {
  return chart.doses.filter((dose) => !dose.corrected && now.getTime() - Date.parse(dose.time) <= DAY).reverse();
}

/** "250 mg · Oral" */
export function amountAndRoute({ amount, unit, route }: AmountAndRoute): string {
  return [[amount, unit?.display].filter((part) => part != null && part !== '').join(' '), route?.display].filter(Boolean).join(' · ');
}

/** The server's zone, such as "UTC+05:30", when this computer shows times in another one. Null when they agree. */
export function otherZone({ utcOffset }: Chart, now: Date): string | null {
  if (utcOffset === undefined || utcOffset === -now.getTimezoneOffset()) return null;
  const minutes = Math.abs(utcOffset);
  return `UTC${utcOffset < 0 ? '-' : '+'}${pad(Math.floor(minutes / 60))}:${pad(minutes % 60)}`;
}

/** A corrected record has another in its place. A removed one has not. */
export function wasRemoved(dose: Dose, doses: Dose[]): boolean {
  return Boolean(dose.corrected) && !doses.some(({ replaces }) => replaces === dose.uuid);
}

/** Who sees the page: whoever reads the medicines of the chart. The server decides again. */
export function opensChart(has: (privilege: string) => boolean): boolean {
  return (has('Get Orders') || has('Read Module Orders')) && (has('Manage Pharmacy') || has('Add Orders'));
}

// --- the form ------------------------------------------------------------------------------------

export interface Entry {
  outcome: '' | 'given' | 'notGiven' | 'remove';
  /** As the browser's date and time field holds it, in local time. */
  time: string;
  amount: string;
  amountText: string;
  route: string;
  reason: string;
  reasonText: string;
  why: string;
}

const pad = (value: number) => String(value).padStart(2, '0');

/** "2027-01-01T08:30", local time, without rounding up. */
export function localMinute(date: Date): string {
  return (
    `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}` +
    `T${pad(date.getHours())}:${pad(date.getMinutes())}`
  );
}

/** The server's clock now. A computer on the ward can be minutes wrong. */
export function serverTime(chart: Chart, receivedAt: number, now: number): Date {
  return new Date(Date.parse(chart.now) + (now - receivedAt));
}

/** Amount and route start as prescribed, or as recorded when a record is corrected. Given or not is never filled in. */
export function startEntry(medicine: Medicine, time: Date, old?: Dose): Entry {
  return {
    outcome: '',
    time: localMinute(old ? new Date(old.time) : time),
    amount: String((old?.given ? old.amount : medicine.dose) ?? ''),
    amountText: (old?.given && old.amountText) || '',
    route: (old?.given ? old.route?.uuid : medicine.route?.uuid) ?? '',
    reason: old?.reason?.uuid ?? '',
    reasonText: old?.reasonText ?? '',
    why: '',
  };
}

export type Problem = 'outcome' | 'time' | 'future' | 'amount' | 'route' | 'reason' | 'reasonText' | 'why';

/** What is missing, for the user. The server checks the same and more. */
export function problems(entry: Entry, medicine: Medicine, chart: Chart, now: Date, correcting: boolean): Problem[] {
  const found: Problem[] = [];
  if (correcting && !entry.why.trim()) found.push('why');
  if (!entry.outcome) found.push('outcome');
  if (!entry.outcome || entry.outcome === 'remove') return found;
  const time = Date.parse(entry.time);
  if (Number.isNaN(time)) found.push('time');
  else if (time > now.getTime()) found.push('future');
  if (entry.outcome === 'given') {
    const amount = medicine.doseUnit
      ? /^\d+(\.\d+)?$/.test(entry.amount.trim()) && Number(entry.amount) > 0
      : Boolean(entry.amountText.trim());
    if (!amount) found.push('amount');
    if (!entry.route) found.push('route');
  } else {
    if (!entry.reason) found.push('reason');
    if (entry.reason === chart.otherReason && !entry.reasonText.trim()) found.push('reasonText');
  }
  return found;
}

/** What is sent. `seen` holds what this page showed, so that the server can ask about a dose that it did not. */
export function request(entry: Entry, medicine: Medicine, seen: string[], confirmed: string[], chart: Chart, old?: Dose) {
  const correction = old ? { why: entry.why.trim() } : {};
  if (entry.outcome === 'remove') return { ...correction, remove: true };
  const common = {
    ...correction,
    order: medicine.uuid,
    time: new Date(entry.time).toISOString(),
    given: entry.outcome === 'given',
    seen,
    confirmed,
  };
  if (entry.outcome !== 'given') {
    return {
      ...common,
      reason: entry.reason,
      ...(entry.reason === chart.otherReason ? { reasonText: entry.reasonText.trim() } : {}),
    };
  }
  return {
    ...common,
    route: entry.route,
    ...(medicine.doseUnit ? { amount: Number(entry.amount) } : { amountText: entry.amountText.trim() }),
  };
}

/** What was prescribed and what was entered, when they are not the same. Said, not stopped: there is no limit here. */
export function difference(entry: Entry, medicine: Medicine, routes: Named[]): { prescribed: string; entered: string } | null {
  if (entry.outcome !== 'given') return null;
  const amount = medicine.doseUnit && medicine.dose != null && entry.amount.trim() !== '' && Number(entry.amount) !== medicine.dose;
  if (!amount && !(medicine.route && entry.route && entry.route !== medicine.route.uuid)) return null;
  return {
    prescribed: amountAndRoute({ amount: medicine.dose, unit: medicine.doseUnit, route: medicine.route }),
    entered: amountAndRoute({
      amount: medicine.doseUnit ? entry.amount.trim() : entry.amountText.trim(),
      unit: medicine.doseUnit,
      route: [medicine.route, ...routes].find((route) => route?.uuid === entry.route),
    }),
  };
}

export type Saved =
  | { result: 'saved' }
  /** The same medicine was recorded already: the nurse looks at these and confirms. */
  | { result: 'earlier'; earlier: Dose[] }
  | { result: 'refused'; message: string }
  /** No answer came, so it is not known whether the record was saved. */
  | { result: 'unknown' };

/** Reads the error of a save. Without an answer from the server the dose may have been saved. */
export function failure(error: unknown): Saved {
  const { response, responseBody } = (error ?? {}) as {
    response?: { status?: number };
    responseBody?: { code?: string; error?: unknown; earlier?: Dose[] } | string | null;
  };
  const body = typeof responseBody === 'object' ? responseBody : null;
  if (body?.code === 'EARLIER' && body.earlier?.length) return { result: 'earlier', earlier: body.earlier };
  if (body?.code && typeof body.error === 'string') return { result: 'refused', message: body.error };
  if (response?.status && response.status < 500) return { result: 'refused', message: '' };
  return { result: 'unknown' };
}
