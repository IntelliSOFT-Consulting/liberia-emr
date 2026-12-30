/**
 * WHO Child Growth Standards (2006) weight-for-length/height Z-score.
 *
 * Direct port of the reporting calculation in
 * sp_mamba_fact_nutrition_anthropometry.sql. The stock form-engine
 * calcWeightForHeightZscore helper is not equivalent: it returns the sentinel
 * '-4' and only covers length 45–110 cm.
 *
 * Length (L, 45–110 cm) is used when age is under 731 days, otherwise standing
 * height (H, 65–120 cm). The form does not record whether the child lay or
 * stood, so there is no 0.7 cm adjustment. Out of range returns null.
 */
import table from '../../who-growth-standards/weight-for-length-height.json' with { type: 'json' };
import { roundHalfAwayFromZero, zScore, type Lms } from './who-zscore.ts';

type WhoLmsRow = [string, string, number, number, number, number];

/** 'L' is the recumbent length table, 'H' the standing height table. */
export type WhoMeasure = 'L' | 'H';

const MAX_AGE_DAYS = 1856;
export const LENGTH_CUTOFF_DAYS = 731;
/** The heights each table covers, in cm. */
export const WHO_MEASURE_RANGE: Record<WhoMeasure, [number, number]> = { L: [45, 110], H: [65, 120] };

const lms = new Map<string, [number, number, number]>();
for (const [measure, sex, cm, l, m, s] of table as WhoLmsRow[]) {
  lms.set(`${measure}|${sex}|${Number(cm).toFixed(1)}`, [l, m, s]);
}

interface CalendarDate {
  year: number;
  month: number;
  day: number;
}

function calendarDate(value: unknown): CalendarDate | null {
  if (value == null || value === '') {
    return null;
  }
  if (typeof value === 'string') {
    const match = /^(\d{4})-(\d{2})-(\d{2})/.exec(value);
    if (!match) {
      return null;
    }
    return { year: Number(match[1]), month: Number(match[2]), day: Number(match[3]) };
  }
  if (value instanceof Date && !Number.isNaN(value.getTime())) {
    return { year: value.getFullYear(), month: value.getMonth() + 1, day: value.getDate() };
  }
  return null;
}

function utcDayNumber(date: CalendarDate): number {
  return Math.floor(Date.UTC(date.year, date.month - 1, date.day) / 86_400_000);
}

function ageInDays(birthDate: unknown, encounterDate: unknown): number | null {
  const birth = calendarDate(birthDate);
  const encounter = calendarDate(encounterDate);
  if (!birth || !encounter) {
    return null;
  }
  return utcDayNumber(encounter) - utcDayNumber(birth);
}

/**
 * Completed calendar months, matching TIMESTAMPDIFF(MONTH, birth, encounter)
 * for date-valued inputs. 31 January to 28 February is 0 completed months.
 */
function completedAgeInMonths(birthDate: unknown, encounterDate: unknown): number | null {
  const birth = calendarDate(birthDate);
  const encounter = calendarDate(encounterDate);
  if (!birth || !encounter) {
    return null;
  }
  let months = (encounter.year - birth.year) * 12 + (encounter.month - birth.month);
  if (encounter.day < birth.day) {
    months -= 1;
  }
  return months;
}

export function isMuacRequired(birthDate: unknown, encounterDate: unknown): boolean {
  const months = completedAgeInMonths(birthDate, encounterDate);
  if (months == null) {
    return false;
  }
  return months >= 6 && months <= 59;
}

function asPositiveNumber(raw: unknown): number | null {
  if (raw == null || raw === '') {
    return null;
  }
  const value = typeof raw === 'number' ? raw : Number(raw);
  if (!Number.isFinite(value)) {
    return null;
  }
  return value;
}

function lookup(measure: string, sex: string, cm: number): [number, number, number] | undefined {
  return lms.get(`${measure}|${sex}|${cm.toFixed(1)}`);
}

/** L, M and S of a length or height, interpolated between the 0.1 cm rows. Null outside the table. */
export function weightForLengthHeightLms(measure: WhoMeasure, sex: string, heightCm: number): Lms | null {
  const height = roundHalfAwayFromZero(heightCm, 1);
  const [min, max] = WHO_MEASURE_RANGE[measure];
  if (!(height >= min && height <= max)) {
    return null;
  }
  const lenheiLow = Math.floor(roundHalfAwayFromZero(height * 10, 6)) / 10;
  const lenheiDiff = (height - lenheiLow) / 0.1;
  const low = lookup(measure, sex, lenheiLow);
  if (!low) {
    return null;
  }
  const high = lookup(measure, sex, lenheiLow + 0.1) ?? low;
  return {
    l: low[0] + lenheiDiff * (high[0] - low[0]),
    m: low[1] + lenheiDiff * (high[1] - low[1]),
    s: low[2] + lenheiDiff * (high[2] - low[2]),
  };
}

export function weightForLengthHeightZ(
  measure: WhoMeasure,
  sex: string,
  weightKg: number,
  heightCm: number,
): number | null {
  const lms = weightForLengthHeightLms(measure, sex, heightCm);
  return lms && zScore(roundHalfAwayFromZero(weightKg, 2), lms, true);
}

/** Form-engine helper for the transient Triage W/Z display. */
export function calcLiberiaWhz(
  weightInput: unknown,
  heightInput: unknown,
  encounterDate: unknown,
  birthDate: unknown,
  sexInput: unknown,
): number | null {
  const sex = typeof sexInput === 'string' ? sexInput.toUpperCase() : '';
  const ageDays = ageInDays(birthDate, encounterDate);
  const ageMonths = completedAgeInMonths(birthDate, encounterDate);
  const weightRaw = asPositiveNumber(weightInput);
  const heightRaw = asPositiveNumber(heightInput);
  if (
    (sex !== 'M' && sex !== 'F') ||
    weightRaw == null ||
    heightRaw == null ||
    ageDays == null ||
    ageMonths == null ||
    ageDays < 0 ||
    ageDays > MAX_AGE_DAYS ||
    ageMonths >= 60
  ) {
    return null;
  }

  return weightForLengthHeightZ(ageDays < LENGTH_CUTOFF_DAYS ? 'L' : 'H', sex, weightRaw, heightRaw);
}
