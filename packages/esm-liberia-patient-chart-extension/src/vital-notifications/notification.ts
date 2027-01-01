/**
 * What a printed birth or death notification says (LE-709), worked out from the saved record and the layout in the
 * configuration. The number, the prints and which records can be notified come from the server.
 */
import {
  answersOf, calendarDay, facilityOf, item, providersOf, questionsOf, textOf,
  type DateFormat, type FormSchema, type LetterEncounter, type LetterLocation, type LetterObs, type LetterPatient,
  type Named, type Question,
} from '../print-letters/letter.ts';
import { holdsHiddenValue } from '../sensitive-values/sensitive-values.ts';
import type { NotificationTemplate, VitalNotificationsConfig } from './notification-config.ts';

export interface Print {
  date: string | number;
  by: string;
  reason: string | null;
}

/** One birth or death of the client, as the server lists it. */
export interface NotifiedRecord {
  kind: 'BIRTH' | 'DEATH';
  encounter: string;
  /** The baby, or for a death the encounter. */
  record: string;
  date: string | number;
  order: number;
  of: number;
  /** False for one that was printed, and then corrected to another outcome or deleted. */
  valid: boolean;
  /** Null before the first print. */
  number: string | null;
  prints: Print[];
}

export interface PlaceLocation extends LetterLocation {
  stateProvince?: string | null;
  countyDistrict?: string | null;
  cityVillage?: string | null;
  parentLocation?: PlaceLocation | null;
}

export interface NotificationEncounter extends LetterEncounter {
  location?: PlaceLocation | null;
  encounterType?: { uuid?: string } | null;
  visit?: { uuid?: string } | null;
}

export interface NotificationPatient extends LetterPatient {
  person?: LetterPatient['person'] & {
    dead?: boolean;
    deathDate?: string | null;
    causeOfDeath?: Named;
    causeOfDeathNonCoded?: string | null;
    preferredAddress?: Record<string, string | null> | null;
    attributes?: Array<{ voided?: boolean; value?: unknown; attributeType?: { uuid?: string } }> | null;
  };
}

export type FieldState = 'recorded' | 'blank' | 'hidden' | 'notLoaded' | 'notAsked';
interface Value { state: FieldState; values: string[] }

export interface Line extends Value {
  label: string;
  writeIn: boolean;
}

/** What is known to be wrong or missing. The page says so. */
export type Problem = 'noFacility' | 'otherDateOfDeath' | 'notMarkedDead' | 'severalDeaths';

export interface Sheet {
  isOfficial: boolean;
  title: string;
  heading: string[];
  client: string;
  sections: Array<{ label: string; lines: Line[] }>;
  signatures: string[];
  problems: Problem[];
  hasHiddenValues: boolean;
  form: string;
}

/** Words that are not in the record. */
export interface Words {
  estimated: string;
  dateOfRecord: string;
  single: string;
  babyOf: (order: number, of: number) => string;
  sexes: Record<string, string>;
}

/** Fields of the layout that are not questions of the form. */
export const chartFields = [
  'client.name', 'client.identifier', 'client.nationalId', 'client.birthDate', 'client.ageAtEvent', 'client.sex',
  'client.residence', 'client.phone', 'facility.name', 'facility.district', 'facility.county', 'record.date', 'record.place',
  'record.providers', 'baby.order', 'delivery.facility', 'delivery.area', 'delivery.method', 'chart.causeOfDeath',
] as const;
type ChartField = (typeof chartFields)[number];

const BLANK: Value = { state: 'blank', values: [] };
const given = (...values: Array<string | null | undefined>): Value => {
  const found = values.map((value) => value?.trim()).filter((value): value is string => Boolean(value));
  return found.length ? { state: 'recorded', values: [found.join(', ')] } : BLANK;
};

/** OpenMRS keeps a time of day with a date that means nothing. */
const timeOfDay = (value: unknown) => /(?:^|T)(\d{2}:\d{2})/.exec(String(value ?? ''))?.[1] ?? '';
const isTime = (question: Question & { datePickerFormat?: string }) => question.datePickerFormat === 'timer';

/** The questions of the group that repeats for each baby, and the concept of that group. */
function babyQuestions(schema: FormSchema, group: LetterObs | undefined) {
  const all = (schema.pages ?? []).flatMap((page) => page.sections ?? []).flatMap((section) => section.questions ?? []);
  const own = all.find((one) => one.type === 'obsGroup' && one.questionOptions?.concept === group?.concept?.uuid);
  return { all: questionsOf(all), own: new Set(questionsOf(own?.questions)) };
}

export function buildSheet({ record, encounter, patient, schema, delivery, template, config, facilityTag, hidesCause, severalDeaths, format, words }: {
  record: NotifiedRecord;
  encounter: NotificationEncounter;
  patient: NotificationPatient;
  schema: FormSchema;
  /** How the baby was born, from the labor form of the same visit. Null when it could not be read. */
  delivery: string | null;
  template: NotificationTemplate;
  config: VitalNotificationsConfig;
  facilityTag: string;
  /** The server hides sensitive answers, and the cause of death in the chart is not an answer. */
  hidesCause: boolean;
  /** The client has another Death Notification. */
  severalDeaths: boolean;
  format: DateFormat;
  words: Words;
}): Sheet {
  const person = patient.person;
  const name = person?.display?.trim();
  const identifiers = (patient.identifiers ?? []).filter((one) => !one.voided);
  const identifier = identifiers.find((one) => one.preferred) ?? identifiers[0];
  // A notification that does not say whose it is must not leave the printer.
  if (!name || !identifier?.identifier) throw new Error('The name or the identifier of the client was not returned');
  if (!Array.isArray(encounter.obs)) throw new Error('The answers were not returned');

  const top = encounter.obs.filter((one) => !one.voided);
  const isBirth = record.kind === 'BIRTH';
  const baby = isBirth ? top.find((one) => one.uuid === record.record) : undefined;
  if (isBirth && !baby) throw new Error('The baby was not returned');
  // "Single" and "Baby 1 of 2" come from the list, and the rest from the record. They must be of the same moment.
  if (baby && top.filter((one) => one.concept?.uuid === baby.concept?.uuid).length !== record.of) {
    throw new Error('The record changed while it was read');
  }
  const { all: questions, own: ofBaby } = babyQuestions(schema, baby);
  const babyAnswers = baby ? answersOf([baby]) : [];
  // The answers about other babies are never on this paper.
  const otherAnswers = answersOf(top.filter((one) => !isBirth || one.concept?.uuid !== baby?.concept?.uuid));
  const asked = new Set(questions.map((one) => one.questionOptions?.concept));
  // A hidden answer whose question is hidden too. Any blank may be that one.
  const hasUnnamed = (answers: LetterObs[]) => answers.some((one) => holdsHiddenValue(one) && !asked.has(one.concept?.uuid));

  const answer = (id: string): Value => {
    const question = questions.find((one) => one.id === id);
    const concept = question?.questionOptions?.concept;
    if (!question || !concept) return { state: 'notAsked', values: [] };
    const scope = ofBaby.has(question) ? babyAnswers : otherAnswers;
    const made = item('', false, scope.filter((one) => one.concept?.uuid === concept), (one: LetterObs) =>
      isTime(question) ? timeOfDay(one.value) : textOf(one.value, question, format));
    return made.state === 'blank' && hasUnnamed(scope) ? { state: 'hidden', values: [] } : { state: made.state, values: made.values };
  };

  const facility = facilityOf(encounter.location, facilityTag) as PlaceLocation | null;
  const address = person?.preferredAddress;
  const phone = person?.attributes?.find((one) => !one.voided && one.attributeType?.uuid === config.phoneAttributeTypeUuid)?.value;
  const birth = person?.birthdate ? calendarDay(person.birthdate) : null;
  const estimated = person?.birthdateEstimated ? ` (${words.estimated})` : '';
  const recordDay = format.date(new Date(encounter.encounterDatetime));
  const deathDay = person?.deathDate ? calendarDay(person.deathDate) : null;
  const eventDay = deathDay ? person?.deathDate : encounter.encounterDatetime;
  const providers = providersOf(encounter);
  // Only a labor form says that the baby was born here. A Birth Record names the place itself.
  const isBornHere = isBirth && encounter.encounterType?.uuid === config.laborEncounterTypeUuid;
  const unread: Value = { state: 'notLoaded', values: [] };

  const fromChart: Record<ChartField, () => Value> = {
    'client.name': () => given(name),
    'client.identifier': () => given([identifier.identifierType?.display, identifier.identifier].filter(Boolean).join(': ')),
    'client.nationalId': () => given(identifiers.find((one) => one.identifierType?.uuid === config.nationalIdentifierTypeUuid)?.identifier),
    'client.birthDate': () => given(birth && format.date(birth) + estimated),
    'client.ageAtEvent': () => {
      const age = person?.birthdate && format.age(person.birthdate.slice(0, 10), eventDay ?? encounter.encounterDatetime);
      return given(age && age + estimated);
    },
    'client.sex': () => given(person?.gender && (words.sexes[person.gender] ?? person.gender)),
    'client.residence': () =>
      given(address?.address1, address?.address2, address?.cityVillage, address?.countyDistrict, address?.stateProvince),
    'client.phone': () => given(typeof phone === 'string' ? phone : null),
    'facility.name': () => given(facility?.display ?? encounter.location?.display),
    'facility.district': () => given(facility?.countyDistrict || facility?.cityVillage),
    'facility.county': () => given(facility?.stateProvince),
    // It is not the day of the birth or the death, so it says what it is.
    'record.date': () => given(`${recordDay} (${words.dateOfRecord})`),
    'record.place': () => given(encounter.location?.display),
    'record.providers': () => (providers ? given(...providers) : unread),
    'baby.order': () => given(record.of > 1 ? words.babyOf(record.order, record.of) : words.single),
    'delivery.facility': () => (isBornHere ? fromChart['facility.name']() : BLANK),
    'delivery.area': () => (isBornHere ? given(facility?.countyDistrict || facility?.cityVillage, facility?.stateProvince) : BLANK),
    'delivery.method': () => (delivery === null ? unread : given(delivery)),
    'chart.causeOfDeath': () => (hidesCause
      ? { state: 'hidden', values: [] }
      : given(person?.causeOfDeath?.display, person?.causeOfDeathNonCoded)),
  };
  const valueOf = (from: string): Value =>
    from in fromChart ? fromChart[from as ChartField]() : answer(from);

  const line = ({ label, from, writeIn }: NotificationTemplate['sections'][number]['lines'][number]): Line => {
    const tried = from.map(valueOf);
    const found = tried.find((one) => one.state !== 'blank' && one.state !== 'notAsked')
      ?? tried.find((one) => one.state === 'blank') ?? tried[0] ?? BLANK;
    return { label, writeIn, ...found };
  };
  const sections = template.sections
    .map((section) => ({ label: section.label, lines: section.lines.map(line), isOptional: section.hideWhenBlank }))
    .filter((one) => !one.isOptional || one.lines.some(({ state }) => state !== 'blank' && state !== 'notAsked'))
    .map(({ label, lines }) => ({ label, lines }));

  const problems: Problem[] = [];
  if (!facility) problems.push('noFacility');
  if (!isBirth) {
    if (severalDeaths) problems.push('severalDeaths');
    const certified = answer(config.dateOfDeathQuestion).values[0];
    if (!person?.dead) problems.push('notMarkedDead');
    else if (deathDay && certified && certified !== format.date(deathDay)) problems.push('otherDateOfDeath');
  }
  return {
    isOfficial: template.isOfficial,
    title: template.title,
    heading: template.heading,
    client: name,
    sections,
    signatures: template.signatures,
    problems,
    hasHiddenValues: sections.some((section) => section.lines.some((one) => one.state === 'hidden')),
    form: [encounter.form?.name, encounter.form?.version].filter(Boolean).join(' '),
  };
}
