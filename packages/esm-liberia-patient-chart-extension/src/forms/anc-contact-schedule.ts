/**
 * The text of the read-only "ANC contact schedule" panel on the MCH ANC forms (LE-664).
 *
 * The weeks come from the DAK document. It leaves the time window of a contact "to be agreed", so
 * nothing here calls a visit late by a number of days or a contact missed: the text says which
 * contacts have no visit recorded. It sets no return date and gives no clinical advice.
 */
import { displayDate } from '../immunizations/anc-tt.ts';
import { clinicalDate } from '../immunizations/clinical-date.ts';
import type { TdHistoryEncounter } from '../immunizations/td-pregnancy.ts';
import {
  isAncInitialEncounter,
  isAncSourceEncounter,
  isDeliveryEncounter,
  parseNumericObsValue,
  previousDeliveryTimeBefore,
  type EpisodeObs,
  type LabourEpisodeConfig,
} from './labour-episode.ts';

export const ANC_CONTACT_WEEKS = [12, 20, 26, 30, 34, 36, 38, 40] as const;

/** The highest gestational age the ANC forms accept. An LMP that gives more is not of this pregnancy. */
export const MAX_GESTATIONAL_WEEKS = 45;

/** Gestational age is entered in whole weeks, so the pregnancy can have started up to 6 days earlier. */
const WHOLE_WEEK_DAYS = 6;

export const VISIT_DATE_UNKNOWN = 'The visit date is not known, so the schedule cannot be shown.';
export const ANC_HISTORY_UNAVAILABLE =
  'Earlier ANC visits could not be loaded, so they are not shown or counted here. Check them in the chart. You can still save this form.';

export interface AncScheduleConcepts {
  /** Every concept that has held gestational age in weeks, and every one that has held the LMP. */
  gestationalAge: readonly string[];
  lmp: readonly string[];
}

export interface AncContact {
  date: string;
  form: string;
  /** Completed weeks, as recorded at that contact. */
  weeks: number | null;
  lmp: string | null;
}

export interface AncContactHistory {
  /** Oldest first, up to and including the visit date. */
  before: AncContact[];
  /** After the visit date and before the next delivery: seen when an old visit is entered or edited. */
  after: AncContact[];
}

export function ancContactHistory(input: {
  encounters: readonly TdHistoryEncounter[];
  config: LabourEpisodeConfig;
  followUpEncounterTypeUuid: string;
  concepts: AncScheduleConcepts;
  visitDate: string;
  editingEncounterUuid?: string;
}): AncContactHistory {
  const { config, visitDate } = input;
  const encounters = input.encounters.filter((encounter) => !encounter.voided);
  // A delivery later on the visit date does not end the pregnancy before this visit.
  const visitDay = Date.parse(`${visitDate}T00:00:00.000Z`);
  const start = previousDeliveryTimeBefore([...encounters], config, visitDay);
  const end = nextDeliveryTime(encounters, config, visitDay);
  const contacts = encounters
    .filter((encounter) => !input.editingEncounterUuid || encounter.uuid !== input.editingEncounterUuid)
    .filter((encounter) =>
      isAncSourceEncounter(encounter, config) ||
      (!!input.followUpEncounterTypeUuid && encounter.encounterType?.uuid === input.followUpEncounterTypeUuid))
    .filter((encounter) => {
      const time = new Date(encounter.encounterDatetime).getTime();
      return time > start && time < end;
    })
    .map((encounter): AncContact => {
      const weeks = parseNumericObsValue(findObs(encounter.obs, input.concepts.gestationalAge));
      return {
        date: clinicalDate(encounter.encounterDatetime),
        form: encounter.form?.name || encounter.form?.display ||
          (isAncInitialEncounter(encounter, config) ? 'ANC Initial Visit' : 'an ANC form'),
        weeks: validWeeks(weeks) ? Math.floor(weeks) : null,
        lmp: dateOrNull(findObs(encounter.obs, input.concepts.lmp)?.value),
      };
    })
    .sort((a, b) => a.date.localeCompare(b.date));
  return {
    before: contacts.filter((contact) => contact.date <= visitDate),
    after: contacts.filter((contact) => contact.date > visitDate),
  };
}

export function ancContactScheduleText(input: {
  visitDate: string;
  /** Gestational age as entered on the open form. */
  enteredWeeks: number | null;
  /** LMP as entered on the open form. Only ANC Initial asks for it. */
  enteredLmp: string | null;
  /** null when the earlier visits could not be loaded. */
  history: AncContactHistory | null;
}): string {
  const { visitDate, history } = input;
  if (!dateOrNull(visitDate)) return VISIT_DATE_UNKNOWN;
  const lines: string[] = [];

  // 1. Gestational age and where it comes from.
  const entered = validWeeks(input.enteredWeeks) ? input.enteredWeeks : null;
  const lmp = findLmp(input.enteredLmp, history);
  const lmpDays = lmp ? daysBetween(lmp.date, visitDate) : null;
  const lmpUsable = lmpDays !== null && lmpDays >= 0 && lmpDays < (MAX_GESTATIONAL_WEEKS + 1) * 7;
  let start: string | null = null;
  let wholeWeeks = false;
  if (entered !== null) {
    const agrees = lmpUsable && Math.floor(lmpDays / 7) === Math.floor(entered);
    start = agrees ? lmp.date : addDays(visitDate, -Math.floor(entered * 7));
    wholeWeeks = !agrees;
    lines.push(`Gestational age at this visit: ${plural(Math.floor(entered), 'week')}, as entered on this form.`);
    if (agrees) {
      lines.push(`The LMP gives the same: ${lmp.source}.`);
    } else if (lmpUsable) {
      lines.push(`The LMP gives a different one, ${weeksAndDays(lmpDays)}: ${lmp.source}. The schedule below uses the entered one.`);
    }
  } else if (lmpUsable) {
    start = lmp.date;
    lines.push(`Gestational age at this visit: ${weeksAndDays(lmpDays)}, worked out from the LMP: ${lmp.source}. No gestational age is entered on this form.`);
  } else {
    lines.push('Gestational age at this visit: not known. None is entered on this form, and there is no LMP to work it out from.');
  }
  if (lmp && !lmpUsable) {
    lines.push(lmpDays < 0
      ? `The LMP is after this visit, so it is not used: ${lmp.source}.`
      : `The LMP gives more than ${MAX_GESTATIONAL_WEEKS} weeks, so it is not used: ${lmp.source}.`);
  }

  // 2. The contacts already recorded.
  const weeksNow = start === null ? null : Math.floor(daysBetween(start, visitDate) / 7);
  let before: AncContact[] = [];
  if (!history) {
    lines.push('', ANC_HISTORY_UNAVAILABLE);
  } else {
    const earliest = start === null ? '' : addDays(start, wholeWeeks ? -WHOLE_WEEK_DAYS : 0);
    before = history.before.filter((contact) => contact.date >= earliest);
    const older = history.before.filter((contact) => contact.date < earliest);
    const dates = byDate(before);
    lines.push('', dates.length ? 'ANC visits already recorded in this pregnancy:' : 'ANC visits already recorded in this pregnancy: none.');
    for (const contact of dates) {
      const today = contact.date === visitDate ? ', the same date as this visit' : '';
      lines.push(`- ${displayDate(contact.date)}${contact.weeks === null ? ', gestational age not recorded' : `, ${plural(contact.weeks, 'week')}`}${today}`);
    }
    if (older.length) {
      lines.push(`Not counted, because by this gestational age they are from before this pregnancy: ${listDates(older)}. Check the gestational age if this is wrong.`);
    }
    if (history.after.length) lines.push(`Recorded after this visit: ${listDates(history.after)}.`);
  }

  // 3. The schedule.
  lines.push('');
  if (start === null || weeksNow === null) {
    lines.push('Next contact due: not known without a gestational age.');
    return lines.join('\n');
  }
  if (history) lines.push(...scheduleNotes(before, visitDate, weeksNow, start, wholeWeeks));
  const next = ANC_CONTACT_WEEKS.find((week) => week > weeksNow);
  if (next !== undefined) {
    const date = displayDate(addDays(start, next * 7));
    lines.push(wholeWeeks
      ? `Next contact due: ${next} weeks, about ${date}. It can be up to ${WHOLE_WEEK_DAYS} days earlier, because gestational age is entered in whole weeks.`
      : `Next contact due: ${next} weeks, on ${date}.`);
  } else if (weeksNow > 40) {
    lines.push('Next contact due: none. This pregnancy is past 40 weeks, the last contact in the schedule.');
  } else {
    lines.push('Next contact due: none. 40 weeks is the last contact in the schedule.');
  }
  return lines.join('\n');
}

/** Late first contact, contacts with no visit, and more than one visit for a contact. */
function scheduleNotes(
  before: readonly AncContact[], visitDate: string, weeksNow: number, start: string, wholeWeeks: boolean,
): string[] {
  const notes: string[] = [];
  const visits = byDate(before)
    .filter((contact) => contact.date !== visitDate)
    .map((contact) => ({
      label: displayDate(contact.date),
      // As recorded at that visit, so that the line can be checked against the list above.
      weeks: contact.weeks ?? Math.max(0, Math.floor(daysBetween(start, contact.date) / 7)),
    }));
  visits.push({ label: 'this visit', weeks: weeksNow });

  const first = visits[0];
  if (first.weeks > ANC_CONTACT_WEEKS[0]) {
    notes.push(`First contact recorded at ${plural(first.weeks, 'week')} (${first.label}), after the 12-week contact. Continue with the remaining weeks.`);
  }
  const perContact = ANC_CONTACT_WEEKS.map((_week, index) => visits.filter((visit) => contactIndex(visit.weeks) === index));
  const none = ANC_CONTACT_WEEKS.filter((_week, index) =>
    index > contactIndex(first.weeks) && index < contactIndex(weeksNow) && !perContact[index].length);
  if (none.length) {
    notes.push(`No visit recorded here for: ${none.map((week) => `${week} weeks (${wholeWeeks ? 'about ' : ''}${displayDate(addDays(start, week * 7))})`).join(', ')}.`);
  }
  perContact.forEach((found, index) => {
    if (found.length > 1) {
      notes.push(`More than one visit for the ${ANC_CONTACT_WEEKS[index]}-week contact (${contactRange(index)}): ${found.map((visit) => visit.label).join(', ')}.`);
    }
  });
  return notes;
}

/** A visit belongs to the last contact week reached. A visit before 12 weeks belongs to the first contact. */
function contactIndex(weeks: number): number {
  return Math.max(0, ANC_CONTACT_WEEKS.filter((week) => week <= weeks).length - 1);
}

function contactRange(index: number): string {
  if (index === ANC_CONTACT_WEEKS.length - 1) return '40 weeks or later';
  const last = ANC_CONTACT_WEEKS[index + 1] - 1;
  return index === 0 ? `up to ${last} weeks` : `${ANC_CONTACT_WEEKS[index]} to ${last} weeks`;
}

function findLmp(entered: string | null, history: AncContactHistory | null): { date: string; source: string } | null {
  const own = dateOrNull(entered);
  if (own) return { date: own, source: `${displayDate(own)}, entered on this form` };
  const contact = [...(history?.before ?? [])].reverse().find((item) => item.lmp);
  if (!contact?.lmp) return null;
  return {
    date: contact.lmp,
    source: `${displayDate(contact.lmp)}, recorded on ${contact.form} on ${displayDate(contact.date)}`,
  };
}

/** Two forms on one day are one visit. */
function byDate(contacts: readonly AncContact[]): AncContact[] {
  const dates = new Map<string, AncContact>();
  for (const contact of contacts) {
    const known = dates.get(contact.date);
    if (!known) dates.set(contact.date, contact);
    else if (contact.weeks !== null) dates.set(contact.date, { ...known, weeks: contact.weeks });
  }
  return [...dates.values()];
}

function listDates(contacts: readonly AncContact[]): string {
  return byDate(contacts).map((contact) => displayDate(contact.date)).join(', ');
}

function findObs(obs: readonly EpisodeObs[] | undefined, concepts: readonly string[]): EpisodeObs | undefined {
  return obs?.find((item) => !(item as { voided?: boolean }).voided && !!item.concept?.uuid && concepts.includes(item.concept.uuid));
}

function nextDeliveryTime(encounters: readonly TdHistoryEncounter[], config: LabourEpisodeConfig, from: number): number {
  const times = encounters
    .filter((encounter) => isDeliveryEncounter(encounter, config))
    .map((encounter) => new Date(encounter.encounterDatetime).getTime())
    .filter((time) => time >= from);
  return Math.min(Infinity, ...times);
}

function validWeeks(value: number | null): value is number {
  return typeof value === 'number' && value >= 0 && value <= MAX_GESTATIONAL_WEEKS;
}

function dateOrNull(value: unknown): string | null {
  if (typeof value !== 'string' || !value) return null;
  try {
    return clinicalDate(value);
  } catch {
    return null;
  }
}

function daysBetween(from: string, to: string): number {
  return Math.round((Date.parse(`${to}T00:00:00.000Z`) - Date.parse(`${from}T00:00:00.000Z`)) / 86400000);
}

function addDays(date: string, days: number): string {
  return new Date(Date.parse(`${date}T00:00:00.000Z`) + days * 86400000).toISOString().slice(0, 10);
}

function plural(count: number, unit: string): string {
  return `${count} ${unit}${count === 1 ? '' : 's'}`;
}

function weeksAndDays(days: number): string {
  const rest = days % 7;
  return `${plural(Math.floor(days / 7), 'week')}${rest ? ` and ${plural(rest, 'day')}` : ''}`;
}
