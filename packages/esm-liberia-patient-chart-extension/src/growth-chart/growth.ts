/**
 * What the growth chart shows, worked out from recorded measurements. No React and no requests.
 *
 * WHO Child Growth Standards (2006), by sex. The rules for the table to use, the flag limits and
 * the ages covered are those of WHO's `anthro` package. Nothing here classifies a child.
 */
import {
  LENGTH_CUTOFF_DAYS, WHO_MEASURE_RANGE, weightForLengthHeightLms, weightForLengthHeightZ, type WhoMeasure,
} from '../forms/who-whz.ts';
import { valueAtZ, zScore, type Lms } from '../forms/who-zscore.ts';
import { clinicalDate } from '../immunizations/clinical-date.ts';
import type { GrowthConfig } from './growth-config.ts';
import type { GrowthTables, WhoAgeRow } from './who-tables.ts';

export const DAYS_PER_MONTH = 30.4375;
/** WHO's table ends at 60 months. */
export const LAST_DAY = 1826;
/** Without an age, WHO reads a child under 87 cm from the length table. */
export const UNKNOWN_AGE_LENGTH_LIMIT_CM = 87;
export const Z_LINES = [3, 2, 0, -2, -3] as const;

export type Indicator = 'weightForAge' | 'lengthHeightForAge' | 'weightForLengthHeight' | 'headCircumferenceForAge';
export const INDICATORS: Indicator[] = [
  'weightForAge', 'lengthHeightForAge', 'weightForLengthHeight', 'headCircumferenceForAge',
];

/** WHO flag limits: outside them the measurement or the age is more likely wrong than real. */
export const FLAG_LIMITS: Record<Indicator, [number, number]> = {
  weightForAge: [-6, 5],
  lengthHeightForAge: [-6, 6],
  weightForLengthHeight: [-5, 5],
  headCircumferenceForAge: [-5, 5],
};

export interface Child {
  sex: 'M' | 'F' | null;
  /** YYYY-MM-DD, or null when the date of birth is an estimate. */
  birthDate: string | null;
}

export interface Measurement {
  id: string;
  kind: 'weight' | 'height' | 'birthWeight' | 'headCircumference';
  value: number;
  /** ISO timestamp the observation was made at. */
  recorded: string;
  encounter: string | null;
  /** Bilateral pitting oedema was recorded at the same encounter. */
  oedema: boolean;
}

export type RowStatus =
  | 'plotted'
  /** Outside the WHO flag limits, zero or less, or dated before birth. Listed, not drawn. */
  | 'check'
  | 'noSex' | 'noAge' | 'oedema' | 'outsideTable' | 'after24Months';

export interface GrowthRow {
  id: string;
  recorded: string;
  atBirth: boolean;
  ageDays: number | null;
  /** Weight in kg, or length/height or head circumference in cm. */
  value: number;
  /** Weight-for-length/height only. */
  height: number | null;
  measure: WhoMeasure | null;
  z: number | null;
  status: RowStatus;
}

interface FhirObservation {
  id?: string;
  status?: string;
  code?: { coding?: Array<{ code?: string }> };
  effectiveDateTime?: string;
  valueQuantity?: { value?: number };
  valueCodeableConcept?: { coding?: Array<{ code?: string }> };
  encounter?: { reference?: string };
}

export function readMeasurements(observations: FhirObservation[], config: GrowthConfig): Measurement[] {
  const kinds: Array<[string, Measurement['kind']]> = [
    [config.weightConceptUuid, 'weight'],
    [config.heightConceptUuid, 'height'],
    [config.birthWeightConceptUuid, 'birthWeight'],
    [config.headCircumferenceConceptUuid, 'headCircumference'],
  ];
  const has = (codes: Array<{ code?: string }> | undefined, uuid: string) =>
    Boolean(uuid) && Boolean(codes?.some((coding) => coding.code === uuid));
  const live = observations.filter((obs) => obs.status !== 'entered-in-error' && obs.status !== 'cancelled');
  const withOedema = new Set(
    live
      .filter((obs) => has(obs.code?.coding, config.oedemaConceptUuid) && obs.valueCodeableConcept?.coding?.length &&
        !has(obs.valueCodeableConcept.coding, config.noOedemaConceptUuid))
      .map((obs) => obs.encounter?.reference)
      .filter(Boolean),
  );
  return live.flatMap((obs) => {
    const kind = kinds.find(([uuid]) => has(obs.code?.coding, uuid))?.[1];
    const value = obs.valueQuantity?.value;
    if (!kind || typeof value !== 'number' || !obs.effectiveDateTime) {
      return [];
    }
    const encounter = obs.encounter?.reference ?? null;
    return [{
      id: obs.id ?? `${kind}:${obs.effectiveDateTime}`,
      kind, value, encounter,
      recorded: obs.effectiveDateTime,
      oedema: encounter !== null && withOedema.has(encounter),
    }];
  });
}

const dayNumber = (date: string) => Math.floor(Date.parse(`${date}T00:00:00Z`) / 86_400_000);

/** Whole days from birth to the calendar day in Liberia on which the measurement was made. */
export function ageInDays(birthDate: string, recorded: string): number {
  return dayNumber(clinicalDate(recorded)) - dayNumber(birthDate);
}

/** Completed years, by the calendar. `today` and `birthDate` are YYYY-MM-DD. */
export function isUnderFive(birthDate: string, today: string): boolean {
  return today < `${Number(birthDate.slice(0, 4)) + 5}${birthDate.slice(4, 10)}`;
}

export type AgeLms = Map<string, Lms>;

export function indexTable(rows: WhoAgeRow[]): AgeLms {
  return new Map(rows.map(([sex, day, l, m, s]) => [`${sex}|${day}`, { l, m, s }]));
}

export type IndexedTables = Record<Exclude<Indicator, 'weightForLengthHeight'>, AgeLms>;

export function indexTables(tables: GrowthTables): IndexedTables {
  return {
    weightForAge: indexTable(tables.weightForAge),
    lengthHeightForAge: indexTable(tables.lengthHeightForAge),
    headCircumferenceForAge: indexTable(tables.headCircumferenceForAge),
  };
}

function scored(indicator: Indicator, z: number | null): { z: number | null; status: RowStatus } {
  const [low, high] = FLAG_LIMITS[indicator];
  return { z, status: z === null || z < low || z > high ? 'check' : 'plotted' };
}

function ageRow(
  indicator: Exclude<Indicator, 'weightForLengthHeight'>, item: Measurement, child: Child, tables: IndexedTables,
): GrowthRow {
  const atBirth = item.kind === 'birthWeight';
  const ageDays = child.birthDate === null ? null : atBirth ? 0 : ageInDays(child.birthDate, item.recorded);
  const row = { id: item.id, recorded: item.recorded, atBirth, ageDays, value: item.value, height: null, measure: null };
  const weight = indicator === 'weightForAge';
  if (item.value <= 0 || (ageDays !== null && ageDays < 0)) return { ...row, z: null, status: 'check' };
  if (!child.sex) return { ...row, z: null, status: 'noSex' };
  if (ageDays === null) return { ...row, z: null, status: 'noAge' };
  if (weight && item.oedema) return { ...row, z: null, status: 'oedema' };
  if (indicator === 'headCircumferenceForAge' && ageDays >= LENGTH_CUTOFF_DAYS) {
    return { ...row, z: null, status: 'after24Months' };
  }
  const lms = tables[indicator].get(`${child.sex}|${ageDays}`);
  if (!lms) return { ...row, z: null, status: 'outsideTable' };
  return { ...row, ...scored(indicator, zScore(item.value, lms, weight)) };
}

/** A weight and a length/height count together only when one encounter holds both. The latest of each wins. */
function weightHeightPairs(items: Measurement[]): Array<[Measurement, Measurement]> {
  const latest = (kind: Measurement['kind']) => {
    const found = new Map<string, Measurement>();
    for (const item of items) {
      if (item.kind !== kind || !item.encounter) continue;
      const other = found.get(item.encounter);
      if (!other || Date.parse(item.recorded) >= Date.parse(other.recorded)) found.set(item.encounter, item);
    }
    return found;
  };
  const heights = latest('height');
  return [...latest('weight')].flatMap(([encounter, weight]) => {
    const height = heights.get(encounter);
    return height ? [[weight, height] as [Measurement, Measurement]] : [];
  });
}

function pairRow([weight, height]: [Measurement, Measurement], child: Child): GrowthRow {
  const ageDays = child.birthDate === null ? null : ageInDays(child.birthDate, weight.recorded);
  const measure: WhoMeasure = (ageDays === null ? height.value < UNKNOWN_AGE_LENGTH_LIMIT_CM : ageDays < LENGTH_CUTOFF_DAYS)
    ? 'L' : 'H';
  const row = {
    id: weight.id, recorded: weight.recorded, atBirth: false, ageDays, value: weight.value, height: height.value, measure,
  };
  if (weight.value <= 0 || height.value <= 0 || (ageDays !== null && ageDays < 0)) return { ...row, z: null, status: 'check' };
  if (!child.sex) return { ...row, z: null, status: 'noSex' };
  if (weight.oedema) return { ...row, z: null, status: 'oedema' };
  if ((ageDays !== null && ageDays > LAST_DAY) || !weightForLengthHeightLms(measure, child.sex, height.value)) {
    return { ...row, z: null, status: 'outsideTable' };
  }
  return { ...row, ...scored('weightForLengthHeight', weightForLengthHeightZ(measure, child.sex, weight.value, height.value)) };
}

/** Oldest first. A birth weight comes before anything else recorded on the day of birth. */
export function growthRows(
  indicator: Indicator, measurements: Measurement[], child: Child, tables: IndexedTables,
): GrowthRow[] {
  let rows: GrowthRow[];
  if (indicator === 'weightForLengthHeight') {
    rows = weightHeightPairs(measurements).map((pair) => pairRow(pair, child));
  } else {
    const birthWeights = new Set<number>();
    rows = measurements
      .filter((item) => (indicator === 'weightForAge' && (item.kind === 'weight' || item.kind === 'birthWeight')) ||
        (indicator === 'lengthHeightForAge' && item.kind === 'height') ||
        (indicator === 'headCircumferenceForAge' && item.kind === 'headCircumference'))
      // The same birth weight is copied onto several forms. One value is one row; two values are two.
      .filter((item) => item.kind !== 'birthWeight' || (!birthWeights.has(item.value) && birthWeights.add(item.value)))
      .map((item) => ageRow(indicator, item, child, tables));
  }
  return rows.sort((a, b) =>
    Number(b.atBirth) - Number(a.atBirth) || Date.parse(a.recorded) - Date.parse(b.recorded));
}

export interface Plot {
  xDomain: [number, number];
  yDomain: [number, number];
  /** One entry per z-score line. A line has two parts where the length table hands over to height. */
  lines: Array<{ z: number; parts: Array<Array<[number, number]>> }>;
  points: Array<{ x: number; y: number; row: GrowthRow }>;
}

/** The shortest of these spans, in months, that holds the last point. */
const AGE_SPANS = [2, 6, 12, 24, 36, 60];

/** Null when there is nothing to draw. `measure` picks the weight-for-length or weight-for-height chart. */
export function buildPlot(
  indicator: Indicator, rows: GrowthRow[], child: Child, tables: IndexedTables, measure: WhoMeasure = 'L',
): Plot | null {
  const sex = child.sex;
  const byHeight = indicator === 'weightForLengthHeight';
  const drawn = rows.filter((row) => row.status === 'plotted' && (!byHeight || row.measure === measure));
  if (!sex || !drawn.length) {
    return null;
  }
  const grid: Array<Array<[number, Lms]>> = [];
  let xDomain: [number, number];
  let points: Plot['points'];
  if (byHeight) {
    points = drawn.map((row) => ({ x: row.height as number, y: row.value, row }));
    const [min, max] = WHO_MEASURE_RANGE[measure];
    const heights = points.map((point) => point.x);
    let from = Math.max(min, Math.floor((Math.min(...heights) - 5) / 5) * 5);
    const to = Math.min(max, Math.max(from + 30, Math.ceil((Math.max(...heights) + 5) / 5) * 5));
    from = Math.max(min, Math.min(from, to - 30));
    xDomain = [from, to];
    const part: Array<[number, Lms]> = [];
    for (let tenths = from * 10; tenths <= to * 10; tenths += 5) {
      const lms = weightForLengthHeightLms(measure, sex, tenths / 10);
      if (lms) part.push([tenths / 10, lms]);
    }
    grid.push(part);
  } else {
    points = drawn.map((row) => ({ x: (row.ageDays as number) / DAYS_PER_MONTH, y: row.value, row }));
    const lastMonth = Math.max(...points.map((point) => point.x));
    const span = AGE_SPANS.find((months) => lastMonth <= months) ?? 60;
    xDomain = [0, span];
    const lastDay = Math.min(LAST_DAY, Math.floor(span * DAYS_PER_MONTH));
    const step = span === 6 ? 1 : 7;
    const breaks = indicator === 'lengthHeightForAge' && lastDay >= LENGTH_CUTOFF_DAYS
      ? [[0, LENGTH_CUTOFF_DAYS - 1], [LENGTH_CUTOFF_DAYS, lastDay]] : [[0, lastDay]];
    for (const [first, last] of breaks) {
      const part: Array<[number, Lms]> = [];
      for (let day = first; ; day = Math.min(day + step, last)) {
        const lms = tables[indicator].get(`${sex}|${day}`);
        if (lms) part.push([day / DAYS_PER_MONTH, lms]);
        if (day === last) break;
      }
      grid.push(part);
    }
  }
  const lines = Z_LINES.map((z) => ({
    z, parts: grid.map((part) => part.map(([x, lms]) => [x, valueAtZ(lms, z)] as [number, number])),
  }));
  const ys = [...lines.flatMap((line) => line.parts.flat().map(([, y]) => y)), ...points.map((point) => point.y)];
  const pad = (Math.max(...ys) - Math.min(...ys)) * 0.04;
  return { xDomain, yDomain: [Math.max(0, Math.min(...ys) - pad), Math.max(...ys) + pad], lines, points };
}

/** Round axis values inside the domain, about `count` of them. */
export function ticks([from, to]: [number, number], count: number): number[] {
  const raw = (to - from) / count;
  const magnitude = 10 ** Math.floor(Math.log10(raw));
  const step = [1, 2, 5, 10].map((factor) => factor * magnitude).find((candidate) => candidate >= raw) as number;
  const found: number[] = [];
  for (let index = Math.ceil(from / step); index * step <= to + 1e-9; index++) found.push(Number((index * step).toFixed(6)));
  return found;
}
