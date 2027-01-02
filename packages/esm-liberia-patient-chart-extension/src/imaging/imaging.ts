/**
 * Imaging requests and reports (LE-716), without the screen. The server decides what is complete and who may do it
 * (Imaging.java), and its words are shown. Nothing here reads meaning into a report or an answer.
 */
import { localMinute, type Named } from '../medication-chart/medication-chart.ts';

export interface Examination extends Named {
  xray: boolean;
  sided: boolean;
}

export type Status = 'REQUESTED' | 'DONE' | 'REPORTED' | 'NOT_DONE' | 'CANCELLED';

export interface Result {
  uuid: string;
  outcome: 'DONE' | 'NOT_DONE' | 'CANCELLED';
  time: string;
  recordedBy?: string | null;
  recordedAt?: string;
  reason?: string | null;
  findings?: string | null;
  conclusion?: string | null;
  limits?: string | null;
  reporter?: string | null;
  reportedAt?: string | null;
  filmPlace?: string | null;
  /** Of an earlier version: why another took its place, who changed it and when. */
  why?: string;
  changedBy?: string | null;
  changedAt?: string;
}

/** A hidden one (ADR 0016) has no examination, question or result. */
export interface ImagingRequest {
  uuid: string;
  requestedAt: string;
  requestedBy?: string | null;
  status: Status;
  urgency: 'EMERGENCY' | 'ROUTINE';
  hidden?: boolean;
  examination?: Named;
  xray?: boolean;
  side?: Named | null;
  pregnancy?: Named | null;
  question?: string | null;
  result?: Result | null;
  earlier?: Result[];
}

export interface ImagingPage {
  now: string;
  mayRequest: boolean;
  mayReport: boolean;
  hasVisit: boolean;
  asksPregnancy: boolean;
  examinations: Examination[];
  side: Named[];
  urgency: Named[];
  pregnancy: Named[];
  requests: ImagingRequest[];
}

/** Who sees the page: General Consultation, and the two privileges for it. The server decides again. */
export const opensImaging = (has: (privilege: string) => boolean): boolean =>
  ['Manage General Consultation', 'Request Imaging', 'Report Imaging'].some(has);

/** What the chosen examination asks besides the question and the urgency. */
export function asks(page: ImagingPage, examination: string): { side: boolean; pregnancy: boolean } {
  const chosen = page.examinations.find(({ uuid }) => uuid === examination);
  return { side: Boolean(chosen?.sided), pregnancy: Boolean(chosen?.xray) && page.asksPregnancy };
}

export interface ResultEntry {
  outcome: '' | Result['outcome'];
  time: string;
  reason: string;
  findings: string;
  conclusion: string;
  limits: string;
  reporter: string;
  reportedAt: string;
  filmPlace: string;
  why: string;
}

/** Starts as recorded before. Done or not done is never filled in for a new one. */
export function startResult(now: Date, old?: Result | null): ResultEntry {
  return {
    outcome: old?.outcome ?? '',
    time: localMinute(old?.outcome === 'DONE' ? new Date(old.time) : now),
    reason: old?.reason ?? '',
    findings: old?.findings ?? '',
    conclusion: old?.conclusion ?? '',
    limits: old?.limits ?? '',
    reporter: old?.reporter ?? '',
    reportedAt: localMinute(old?.reportedAt ? new Date(old.reportedAt) : now),
    filmPlace: old?.filmPlace ?? '',
    why: '',
  };
}

const sent = (local: string) => (Number.isNaN(Date.parse(local)) ? '' : new Date(local).toISOString());

const reports = ({ findings, conclusion, limits, reporter }: ResultEntry) =>
  [findings, conclusion, limits, reporter].some((text) => text.trim() !== '');

/** A change needs a reason, but not the first report of an examination that was recorded as done, at the same time. */
export const needsWhy = (entry: ResultEntry, old?: Result | null): boolean =>
  Boolean(old) &&
  !(old?.outcome === 'DONE' && !old.findings && entry.outcome === 'DONE' && reports(entry) && entry.time === localMinute(new Date(old.time)));

/** `old` is the result that the form opened with, so that the server can tell when somebody else changed it. */
export function resultBody(entry: ResultEntry, old?: Result | null) {
  const { outcome, reason, findings, conclusion, limits, reporter, filmPlace, why } = entry;
  const common = { outcome, seen: old?.uuid ?? null, ...(needsWhy(entry, old) ? { why } : {}) };
  if (outcome !== 'DONE') return { ...common, reason };
  return {
    ...common,
    time: sent(entry.time),
    filmPlace,
    ...(reports(entry) ? { findings, conclusion, limits, reporter, reportedAt: sent(entry.reportedAt) } : {}),
  };
}
