/**
 * ANC Date-of-TT save gate: the other half of the canonical tetanus sequence.
 * TT1–TT5 recorded on the ANC form and TD–TD5 recorded on the Immunization form
 * are the same five doses (Mercy's LE-563 clarification). Entering a TT date
 * here must not silently create a second, conflicting record of a dose already
 * known from either source — read through the same `consolidateHistory` as the
 * Immunization-form Td gate, so both sides of the sequence agree.
 *
 * This is a fact-entry gate, not an administration gate: it does not
 * re-validate the Td minimum-interval/prerequisite policy (that governs giving
 * a dose now, not recording when a past one happened), and it does not require
 * pregnancy status (the ANC encounter already establishes that context). It
 * blocks only a provable conflict with existing history, or a history that
 * cannot be read at all, never clinical timing. A date that this visit already
 * holds unchanged does not block the correction of its other answers (LE-672).
 */
import { clinicalDate, formDateText } from './clinical-date.ts';
import { CONFLICTING_DATES_ISSUE, consolidateHistory, type FhirImmunization, type NationalEncounter } from './history.ts';
import { onlyConflictingDates } from './saved-row.ts';
import type { SequenceIdentityConfig } from './routine-config.ts';
import { ruleById, sequenceRules } from './sequence-rules.ts';

export type TtGateCode = 'allowed' | 'history-conflict' | 'unresolved';

/**
 * A date question holds a Date at local midnight, and the form saves its local calendar day.
 * Read the same day here. An unreadable Date stays unreadable, so the gate does not allow it.
 */
export function ttCalendarDate(value: unknown): string {
  if (value instanceof Date) return formDateText(value) || 'invalid';
  return formDateText(value).trim();
}

export const TT_HISTORY_UNAVAILABLE =
  'Earlier tetanus doses could not be checked. Try again before you enter a date.';

export const TT_HISTORY_DISAGREES =
  'Some tetanus records have different dates or cannot be read. Check them before you enter a date.';

/**
 * What the ANC forms show above the TT dates: one line for each dose already on file, from either
 * the ANC or the Immunization records, so that a dose is not entered again unnoticed. Empty when
 * there is none. The encounter being edited is left out: its dates are in the form.
 */
export function recordedTetanusText(input: {
  patientUuid: string;
  editingEncounterUuid?: string;
  fhir: readonly FhirImmunization[];
  encounters: readonly NationalEncounter[];
  config: SequenceIdentityConfig;
}): string {
  const editing = input.editingEncounterUuid?.trim() ?? '';
  const history = consolidateHistory({
    patientUuid: input.patientUuid,
    fhir: input.fhir,
    encounters: editing ? input.encounters.filter((encounter) => encounter?.uuid !== editing) : input.encounters,
    config: input.config,
  });
  const lines: string[] = [];
  for (const rule of sequenceRules.filter((item) => item.series === 'tetanus')) {
    const concept = input.config.vaccineConceptUuids?.[rule.id]?.trim();
    const dose = history.doses.find((item) =>
      item.vaccineConceptUuid === concept && item.sequenceNumber === rule.sequenceNumber);
    if (dose) lines.push(`TT${rule.sequenceNumber}: ${displayDate(dose.administeredDate)}`);
  }
  if (history.issues.some((issue) => !issue.series || issue.series === 'tetanus')) {
    lines.push(TT_HISTORY_DISAGREES);
  }
  return lines.join('\n');
}

export function displayDate(date: string): string {
  return new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' })
    .format(new Date(`${date}T00:00:00.000Z`));
}

export function decideTtGate(input: {
  patientUuid?: string;
  canonicalDoseId?: string;
  ttDate?: string;
  editingEncounterUuid?: string;
  fhir?: readonly FhirImmunization[];
  encounters: readonly NationalEncounter[];
  config: SequenceIdentityConfig;
}): TtGateCode {
  const ttDate = input.ttDate?.trim() ?? '';
  if (!ttDate) {
    return 'allowed';
  }
  const patientUuid = input.patientUuid?.trim() ?? '';
  if (!patientUuid) {
    return 'unresolved';
  }
  const rule = input.canonicalDoseId ? ruleById(input.canonicalDoseId) : undefined;
  if (!rule || rule.series !== 'tetanus') {
    return 'unresolved';
  }
  let administeredDate: string;
  try {
    administeredDate = clinicalDate(ttDate);
  } catch {
    return 'unresolved';
  }
  const editing = input.editingEncounterUuid?.trim() ?? '';
  const encounters = editing ? input.encounters.filter((encounter) => encounter?.uuid !== editing) : input.encounters;
  try {
    const vaccineConceptUuid = input.config.vaccineConceptUuids?.[rule.id]?.trim() ?? '';
    const holdsDose = (dose: { vaccineConceptUuid: string; sequenceNumber: number }) =>
      dose.vaccineConceptUuid === vaccineConceptUuid && dose.sequenceNumber === rule.sequenceNumber;
    const savedHere = !!editing && consolidateHistory({
      patientUuid,
      fhir: [],
      encounters: input.encounters.filter((encounter) => encounter?.uuid === editing),
      config: input.config,
    }).doses.some((dose) => holdsDose(dose) && dose.administeredDate === administeredDate);
    const history = consolidateHistory({
      patientUuid,
      fhir: input.fhir ?? [],
      encounters,
      config: input.config,
    });
    const blocking = history.issues.filter((issue) => !issue.series || issue.series === rule.series);
    if (blocking.length) {
      if (savedHere && onlyConflictingDates(blocking.map((issue) => issue.message))) return 'allowed';
      return blocking.some((issue) => issue.message === CONFLICTING_DATES_ISSUE) ? 'history-conflict' : 'unresolved';
    }
    if (!vaccineConceptUuid) {
      return 'unresolved';
    }
    const existing = history.doses.find(holdsDose);
    if (existing && !savedHere && existing.administeredDate !== administeredDate) {
      return 'history-conflict';
    }
    return 'allowed';
  } catch {
    return 'unresolved';
  }
}
