/**
 * What a printed letter says, worked out from what the server returned for one saved encounter. No clinical
 * rule and no wording of its own: the questions, their labels and their order are those of the form.
 */
import { holdsHiddenValue } from '../sensitive-values/sensitive-values.ts';
import type { LetterConfig } from './print-config.ts';

export type Named = { uuid?: string; display?: string } | null;

export interface LetterObs {
  uuid?: string;
  voided?: boolean;
  concept?: Named;
  value?: string | number | boolean | Named;
  groupMembers?: LetterObs[] | null;
}

export interface LetterDiagnosis {
  voided?: boolean;
  rank?: number;
  display?: string;
  diagnosis?: { coded?: Named; nonCoded?: string | null } | null;
}

export interface LetterLocation {
  uuid?: string;
  display?: string;
  tags?: Array<{ uuid?: string }> | null;
  parentLocation?: LetterLocation | null;
}

export interface LetterEncounter {
  uuid: string;
  voided?: boolean;
  encounterDatetime: string;
  patient?: { uuid?: string };
  form?: { uuid?: string; name?: string; version?: string } | null;
  location?: LetterLocation | null;
  encounterProviders?: Array<{
    voided?: boolean;
    auditInfo?: { dateCreated?: string } | null;
    provider?: { display?: string; person?: Named } | null;
  }> | null;
  obs?: LetterObs[] | null;
  diagnoses?: LetterDiagnosis[] | null;
}

export interface LetterPatient {
  uuid: string;
  identifiers?: Array<{ identifier: string; preferred?: boolean; voided?: boolean; identifierType?: Named }>;
  person?: { display?: string; gender?: string | null; birthdate?: string | null; birthdateEstimated?: boolean };
}

export interface Question {
  id?: string;
  label?: string;
  type?: string;
  questionOptions?: {
    rendering?: string;
    concept?: string;
    answers?: Array<{ concept?: string; label?: string }>;
    diagnosis?: { rank?: number };
  };
  questions?: Question[];
}

export interface FormSchema {
  name?: string;
  pages?: Array<{ sections?: Array<{ label?: string; questions?: Question[] }> }>;
}

/** Dates as the chart writes them. */
export interface DateFormat {
  date: (value: Date) => string;
  dateTime: (value: Date) => string;
  age: (birthDate: string, on: string) => string | null;
}

export interface Item {
  label: string;
  /** Long text gets the width of the page. */
  isLong: boolean;
  state: 'recorded' | 'blank' | 'hidden' | 'notLoaded';
  values: string[];
}

export interface Letter {
  facility: string | null;
  /** The ward or department, when the record was not saved at the facility itself. */
  service: string | null;
  name: string;
  identifier: { type: string; value: string };
  sex: string | null;
  birthDate: string | null;
  isBirthDateEstimated: boolean;
  age: string | null;
  /** Null when a question of the form already prints it. */
  date: string | null;
  sections: Array<{ label: string; items: Item[] }>;
  /** In the order they were added, so the first is the one who saved the record. Null: not loaded. */
  providers: string[] | null;
  /** Labels of answered questions that this document does not print. */
  notPrinted: string[];
  hasHiddenValues: boolean;
  /** Without the form there are no labels, so answers are listed under the names of their concepts. */
  hasForm: boolean;
  diagnosesLoaded: boolean;
  isFacilityKnown: boolean;
  form: string;
  printedBy: string;
  printedAt: string;
}

const longRenderings = new Set(['textarea', 'liberia-admission-chart']);

/** A calendar day, as saved. The time and the zone of a date answer mean nothing. */
export function calendarDay(value: string): Date | null {
  const [, year, month, day] = /^(\d{4})-(\d{2})-(\d{2})/.exec(value) ?? [];
  return year ? new Date(Number(year), Number(month) - 1, Number(day)) : null;
}

export const answersOf = (observations: LetterObs[]): LetterObs[] =>
  observations
    .filter((one) => !one.voided)
    .flatMap((one) => (one.groupMembers?.length ? answersOf(one.groupMembers) : [one]));

export const questionsOf = (questions: Question[] = []): Question[] =>
  questions.flatMap((question) => [question, ...questionsOf(question.questions)]);

export function textOf(value: LetterObs['value'], question: Question | null, format: DateFormat): string {
  if (value && typeof value === 'object') {
    const answer = question?.questionOptions?.answers?.find((one) => one.concept === value.uuid);
    return answer?.label || value.display || '';
  }
  const text = value === null || value === undefined ? '' : String(value);
  const isDate = question ? question.questionOptions?.rendering === 'date' : /^\d{4}-\d{2}-\d{2}T[\d:.]+/.test(text);
  const day = isDate ? calendarDay(text) : null;
  return day ? format.date(day) : text;
}

export function item(label: string, isLong: boolean, answers: unknown[], text: (answer: never) => string): Item {
  if (answers.some(holdsHiddenValue)) return { label, isLong, state: 'hidden', values: [] };
  const values = answers.map((answer) => text(answer as never).trim()).filter(Boolean);
  return { label, isLong, state: values.length ? 'recorded' : 'blank', values };
}

/** The first location at or above the encounter's that is tagged as a facility. */
export function facilityOf(location: LetterLocation | null | undefined, tag: string): LetterLocation | null {
  let current = location;
  while (current && !current.tags?.some((one) => one.uuid === tag)) current = current.parentLocation;
  return current ?? null;
}

export function providersOf(encounter: LetterEncounter): string[] | null {
  if (!Array.isArray(encounter.encounterProviders)) return null;
  const added = (one: { auditInfo?: { dateCreated?: string } | null }) => Date.parse(one.auditInfo?.dateCreated ?? '') || 0;
  const names = encounter.encounterProviders
    .filter((one) => !one.voided)
    .sort((a, b) => added(a) - added(b))
    .map((one) => one.provider?.person?.display || one.provider?.display || '')
    .filter(Boolean);
  return [...new Set(names)];
}

export function buildLetter({ encounter, patient, schema, config, facilityTag, format, printedBy, now }: {
  encounter: LetterEncounter;
  patient: LetterPatient;
  /** Null when it could not be loaded. */
  schema: FormSchema | null;
  config: LetterConfig;
  facilityTag: string;
  format: DateFormat;
  printedBy: string;
  now: Date;
}): Letter {
  const name = patient.person?.display?.trim();
  const identifiers = (patient.identifiers ?? []).filter((one) => !one.voided);
  const identifier = identifiers.find((one) => one.preferred) ?? identifiers[0];
  // A letter that does not say whose it is must not leave the printer.
  if (!name || !identifier?.identifier) throw new Error('The name or the identifier of the client was not returned');
  if (!Array.isArray(encounter.obs)) throw new Error('The answers were not returned');

  const answers = answersOf(encounter.obs);
  const diagnoses = (encounter.diagnoses ?? []).filter((one) => !one.voided);
  const diagnosesLoaded = Array.isArray(encounter.diagnoses);
  const formSections = (schema?.pages ?? [])
    .flatMap((page) => page.sections ?? [])
    .map((section) => ({ label: section.label ?? '', questions: questionsOf(section.questions) }));
  const questions = formSections.flatMap((section) => section.questions);

  const placed = new Set<unknown>();
  const isHere = (question: Question) => {
    const { concept, diagnosis } = question.questionOptions ?? {};
    if (question.type === 'obs') return answers.filter((one) => concept && one.concept?.uuid === concept);
    // The first rank is the main diagnosis. Everything else goes to the question for the others.
    if (question.type === 'diagnosis') return diagnoses.filter((one) => (one.rank === 1) === (diagnosis?.rank === 1));
    return null;
  };
  const found = new Map(questions.map((question) => [question, isHere(question)]));
  found.forEach((own) => own?.forEach((one) => placed.add(one)));

  const isKey = new Set(config.keyQuestions);
  for (const rule of config.keyQuestionsWhen) {
    const deciding = questions.find((question) => question.id === rule.question);
    const given = (deciding && found.get(deciding)) || [];
    // When the answer that decides is hidden, blank questions are shown rather than left out unnoticed.
    if (given.some((one) => holdsHiddenValue(one) || rule.answers.includes(((one as LetterObs).value as Named)?.uuid ?? ''))) {
      rule.keyQuestions.forEach((id) => isKey.add(id));
    }
  }

  const other = [...answers, ...diagnoses].filter((one) => !placed.has(one));
  // A hidden answer whose question is hidden too. Any blank may be that one.
  const hasUnnamed = other.some(holdsHiddenValue);
  const diagnosisText = (one: LetterDiagnosis) =>
    one.diagnosis?.coded?.display || one.diagnosis?.nonCoded || one.display || '';

  const itemOf = (question: Question): Item | null => {
    const label = question.label ?? '';
    const isLong = longRenderings.has(question.questionOptions?.rendering ?? '');
    if (question.type === 'encounterDatetime') {
      return { label, isLong, state: 'recorded', values: [format.date(new Date(encounter.encounterDatetime))] };
    }
    if (question.type === 'diagnosis' && !diagnosesLoaded) return { label, isLong, state: 'notLoaded', values: [] };
    const own = found.get(question);
    if (!own) return null;
    const made = question.type === 'diagnosis'
      ? item(label, isLong, own, diagnosisText)
      : item(label, isLong, own, (one: LetterObs) => textOf(one.value, question, format));
    if (made.state !== 'blank') return made;
    if (!isKey.has(question.id ?? '')) return null;
    return hasUnnamed ? { ...made, state: 'hidden' } : made;
  };

  const isLeftOut = (question: Question) => config.leaveOut.includes(question.id ?? '');
  const sections = formSections
    .map((section) => ({
      // The first section of a form often has the name of the form, which is already the title.
      label: section.label === schema?.name ? '' : section.label,
      items: section.questions.filter((one) => !isLeftOut(one)).map(itemOf).filter((one): one is Item => one !== null),
    }))
    .filter((section) => section.items.length);

  // Nothing is dropped unnoticed: an answer that no question of the form asks for is still printed.
  const others = other.map((one) => 'concept' in one
    ? item((one as LetterObs).concept?.display ?? '', true, [one], (obs: LetterObs) => textOf(obs.value, null, format))
    : item('', true, [one], diagnosisText)).filter((one) => one.state !== 'blank');
  if (others.length) sections.push({ label: '', items: others });

  const birth = patient.person?.birthdate ? calendarDay(patient.person.birthdate) : null;
  const facility = facilityOf(encounter.location, facilityTag);
  const here = encounter.location?.display ?? null;
  return {
    facility: facility?.display ?? here,
    service: facility && facility.uuid !== encounter.location?.uuid ? here : null,
    isFacilityKnown: Boolean(facility),
    name,
    identifier: { type: identifier.identifierType?.display ?? '', value: identifier.identifier },
    sex: patient.person?.gender ?? null,
    birthDate: birth && format.date(birth),
    isBirthDateEstimated: Boolean(patient.person?.birthdateEstimated),
    age: patient.person?.birthdate ? format.age(patient.person.birthdate.slice(0, 10), encounter.encounterDatetime) : null,
    date: questions.some((one) => one.type === 'encounterDatetime') ? null : format.date(new Date(encounter.encounterDatetime)),
    sections,
    providers: providersOf(encounter),
    notPrinted: questions.filter((one) => isLeftOut(one) && found.get(one)?.length).map((one) => one.label ?? ''),
    hasHiddenValues: holdsHiddenValue(encounter),
    hasForm: Boolean(schema),
    diagnosesLoaded,
    form: [encounter.form?.name, encounter.form?.version].filter(Boolean).join(' '),
    printedBy,
    printedAt: format.dateTime(now),
  };
}
