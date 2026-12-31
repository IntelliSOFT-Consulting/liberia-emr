import { clinicalDate, formDateText } from './clinical-date.ts';
import { CONFLICTING_DATES_ISSUE, flattenObs, type NationalEncounter } from './history.ts';

/**
 * A vaccine row that an earlier save stored, in a visit reopened for correction (LE-672).
 *
 * When the same dose was recorded in two visits, each visit repeats a dose of the other. The checks
 * return `saved` in place of that refusal when this visit already holds the vaccine on the same visit
 * date, so the rest of the visit can be corrected. The form accepts `saved` only for a row whose
 * answers are as they were stored. History that cannot be read never gives `saved`.
 */
export const SAVED_ROW = 'saved';

/** Whether the stored visit being edited holds this vaccine, and its date is not changed. */
export function vaccineSavedInVisit(input: {
  encounters: readonly NationalEncounter[];
  editingEncounterUuid?: string;
  vaccineQuestionUuid?: string;
  vaccineConceptUuid?: string;
  evaluationDate: unknown;
}): boolean {
  const editing = input.editingEncounterUuid?.trim() ?? '';
  const question = input.vaccineQuestionUuid?.trim() ?? '';
  const vaccine = input.vaccineConceptUuid?.trim() ?? '';
  if (!editing || !question || !vaccine) return false;
  const encounter = input.encounters.find((item) => item?.uuid?.trim() === editing);
  if (!encounter?.encounterDatetime || encounter.voided || !Array.isArray(encounter.obs)) return false;
  if (!sameVisitDay(encounter.encounterDatetime, input.evaluationDate)) return false;
  return flattenObs(encounter.obs).some((obs) =>
    obs.concept?.uuid?.trim() === question && answerUuid(obs.value) === vaccine);
}

/** The form holds a Date: both are then the day the browser shows, so choosing the same day again is no change. */
function sameVisitDay(saved: string, entered: unknown): boolean {
  if (typeof entered !== 'string') {
    const day = formDateText(new Date(saved));
    return day !== '' && day === formDateText(entered);
  }
  try {
    return clinicalDate(saved) === clinicalDate(entered);
  } catch {
    return false;
  }
}

/** True when the only thing wrong with the history is that a dose has two dates. */
export function onlyConflictingDates(issues: readonly string[]): boolean {
  return issues.length > 0 && issues.every((issue) => issue === CONFLICTING_DATES_ISSUE);
}

type RowField = { id?: string; meta?: { initialValue?: { omrsObject?: { value?: unknown } | null }; submission?: { newValue?: unknown } } };
const ROW_FIELD = /^(vaccine_name|route|return_date)(_\d+)?$/;

/**
 * Whether this answer of a row, or the row's vaccine, differs from what was stored. A new row does.
 * Values are compared, because the form engine does not record a change that it refuses. Only the
 * field's own answer counts beside the vaccine: the engine also drops an answer that was refused
 * because of another field, even after that field is put right.
 */
export function vaccineRowChanged(currentFieldId: unknown, allFieldValues: unknown, allFields: unknown): boolean {
  const row = typeof currentFieldId === 'string' ? ROW_FIELD.exec(currentFieldId) : null;
  if (!row || !allFieldValues || typeof allFieldValues !== 'object' || !Array.isArray(allFields)) return true;
  const values = allFieldValues as Record<string, unknown>;
  const vaccine = `vaccine_name${row[2] ?? ''}`;
  const stored = answerUuid(savedValue(allFields, vaccine));
  if (stored !== answerUuid(values[vaccine])) return true;
  const read = row[1] === 'return_date' ? day : answerUuid;
  const answer = read(savedValue(allFields, row[0]));
  // A stored row without a vaccine holds the route and return date of Vitamin A (LE-682).
  if (!stored && !answer) return true;
  return answer !== read(values[row[0]]);
}

/** As above, and also changed when the user has entered a visit date. */
export function vaccineRowOrDateChanged(
  currentFieldId: unknown, allFieldValues: unknown, allFields: unknown, visitDateFieldId: unknown,
): boolean {
  if (vaccineRowChanged(currentFieldId, allFieldValues, allFields)) return true;
  const visitDate = (allFields as RowField[]).find((field) => field?.id === visitDateFieldId);
  return !visitDate || !!visitDate.meta?.submission?.newValue;
}

/**
 * Whether the user has emptied Vaccine Name in a stored row. The first row has no Remove button, so this
 * is how it is removed: the form then empties the row's route and return date as well. With a Vitamin A
 * strength chosen it is false, because Vitamin A uses the route and return date of the row.
 */
export function savedVaccineCleared(
  currentFieldId: unknown, allFieldValues: unknown, allFields: unknown, vitaminA: unknown,
): boolean {
  if (vitaminA) return false;
  const row = typeof currentFieldId === 'string' ? ROW_FIELD.exec(currentFieldId) : null;
  if (!row || !allFieldValues || typeof allFieldValues !== 'object' || !Array.isArray(allFields)) return false;
  const id = `vaccine_name${row[2] ?? ''}`;
  const values = allFieldValues as Record<string, unknown>;
  return !!answerUuid(savedValue(allFields, id)) && !answerUuid(values[id]);
}

function savedValue(allFields: readonly RowField[], id: string): unknown {
  return allFields.find((field) => field?.id === id)?.meta?.initialValue?.omrsObject?.value;
}

function answerUuid(value: unknown): string {
  if (typeof value === 'string') return value.trim();
  const uuid = (value as { uuid?: unknown } | null | undefined)?.uuid;
  return typeof uuid === 'string' ? uuid.trim() : '';
}

/** The engine keeps a stored date as local text, "2026-11-17 00:00". */
function day(value: unknown): string {
  return formDateText(value).slice(0, 10);
}
