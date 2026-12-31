import { getGlobalStore } from '@openmrs/esm-framework';
import { coded, concept, day, openForm, savedVisit } from './immunization-form-engine.mjs';
import { vitaminAAdministrationsFromObs } from '../forms/vitamin-a-supplementation.ts';

const question = concept('national.supplementary-immunization-activities');
const received = concept('national.date-received');
const blue = concept('national.vit-a-blue-100-000iu');
const red = concept('national.vit-a-red-200-000iu');
const returnDate = concept('national.return-date-for-the-next-vaccination');
const oral = concept('ciel.oral');
const caregiver = concept('national.parent-caregiver');
const names = new Map([[blue, 'blue'], [red, 'red'], [oral, 'oral']]);

// On 20 October 2026 the infant is 8 months old and the child 2 years old.
const infant = { birthDate: '2026-02-10', gender: 'female', sex: 'F', age: 0 };
const child = { birthDate: '2024-09-10', gender: 'female', sex: 'F', age: 2 };

/** A visit with Vitamin A only, as the form engine stores it. */
const visit = (date, strength, { given = date, next = '2099-01-05', uuid = `visit-${date}` } = {}) => {
  const saved = savedVisit(uuid, date, []);
  const path = (id) => ({ formFieldPath: `rfe-forms-${id}` });
  saved.obs.push(
    { ...coded(`${uuid}-strength`, question, strength), ...path('supp_activities') },
    { ...coded(`${uuid}-context`, concept('national.immunization-administration-context'), concept('national.supplementary-immunization-activity')), ...path('administration_context') },
    ...(given ? [{ uuid: `${uuid}-received`, concept: { uuid: received }, value: `${given}T00:00:00.000+0000`, ...path('vitamin_a_date_received') }] : []),
    {
      uuid: `${uuid}-group`, concept: { uuid: concept('national.vaccine-administration') }, ...path('vaccine_administration'),
      groupMembers: [
        { ...coded(`${uuid}-route`, concept('national.route'), oral), ...path('route') },
        { uuid: `${uuid}-return`, concept: { uuid: returnDate }, value: `${next}T00:00:00.000+0000`, ...path('return_date') },
      ],
    },
  );
  return saved;
};

const helpers = getGlobalStore('forms-engine-store', {}).getState().expressionHelpers;
/** What the /obs request returns: each strength with the visit that holds it. */
const serve = (visits, down) => {
  helpers.loadVitaminAAdministrations = async () => {
    if (down) return 'error';
    const entries = visits.flatMap((encounter) => encounter.obs
      .filter((obs) => obs.concept.uuid === question).map((obs) => ({ ...obs, encounter })));
    const read = vitaminAAdministrationsFromObs(entries, { blue, red, dateReceived: received });
    return read.complete ? JSON.stringify(read.administrations) : 'error';
  };
};

const text = (value) => names.get(value) ?? String(value).slice(0, 10);
const flat = (obs) => (obs.groupMembers ? obs.groupMembers.flatMap(flat) : [obs]);
const sent = (encounter) => encounter.obs.flatMap(flat)
  .filter((obs) => obs.voided || obs.value !== undefined)
  .map((obs) => `${obs.uuid ?? 'new'} ${obs.voided ? 'voided' : text(obs.value)}`)
  .sort();

/** Reopens the visit of that date, or a new one, makes the change and saves. */
async function run(visits, date, change = async () => {}, { patient = infant, down = false, opened = day(2026, 12, 28, 9, 30) } = {}) {
  serve(visits, down);
  const editing = visits.find((item) => item.encounterDatetime.startsWith(date));
  const form = await openForm({ patient, history: visits, opened, editing });
  await change(form);
  const { saved, errors, encounter } = form.save();
  return { saved, errors, sent: sent(encounter) };
}

const strength = (value) => (form) => form.enter('supp_activities', value);
const given = (month, date) => (form) => form.enter('vitamin_a_date_received', day(2026, month, date));
const visitDate = (month, date) => (form) => form.enter('tdEncounterDate', day(2026, month, date));
const note = (form) => form.enter('parent_caregiver', 'Corrected caregiver');
const both = (...steps) => async (form) => { for (const step of steps) await step(form); };
const newDose = (value, date) => both(
  (form) => form.enter('parent_caregiver', 'Test caregiver'), (form) => form.enter('caregiver_phone_number', '0770000000'),
  strength(value), (form) => form.enter('vitamin_a_date_received', date),
);

const OCT = '2026-10-20';
const NOV = '2026-11-24';
const DEC = '2026-12-15';
const SOON = '2026-10-28';
const out = { caregiver };

// Blue is given once. It is in both visits by mistake.
const twice = [visit(OCT, blue), visit(NOV, blue)];
out.blue = {
  first: await run(twice, OCT),
  firstOther: await run(twice, OCT, note),
  second: await run(twice, NOV),
  secondOther: await run(twice, NOV, note),
  removed: await run(twice, NOV, both(
    strength(null), (form) => form.enter('vitamin_a_date_received', null),
    (form) => form.enter('route', null), (form) => form.enter('return_date', null),
  )),
  givenChanged: await run(twice, NOV, given(11, 23)),
  givenAndBack: await run(twice, NOV, both(given(11, 23), given(11, 24))),
  visitDateChanged: await run(twice, NOV, visitDate(11, 25)),
  historyDown: await run(twice, NOV, note, { down: true }),
  newDose: await run(twice, 'none', newDose(blue, day(2026, 12, 28)), { opened: day(2026, 12, 28, 9, 30) }),
};
const thrice = [...twice, visit(DEC, blue)];
out.blue.third = await run(thrice, DEC, note);
const late = savedVisit(`visit-${DEC}`, DEC, []);
out.blue.changedToThird = await run([...twice, late], DEC, both(strength(blue), given(12, 15)));

// The birth date was corrected after the visit: the child was 13 months old.
out.blue.ageStillChecked = await run(twice, OCT, note, { patient: { ...infant, birthDate: '2025-09-10', age: 1 } });

// The same Red dose, saved again eight days later.
const reds = [visit(OCT, red), visit(SOON, red)];
const redRun = (visits, date, change, options) => run(visits, date, change, { patient: child, ...options });
out.red = {
  first: await redRun(reds, OCT, note),
  second: await redRun(reds, SOON, note),
  stillTooSoon: await redRun(reds, SOON, given(10, 25)),
  tooSoonNew: await redRun([reds[0]], 'none', newDose(red, day(2026, 11, 10)), { opened: day(2026, 11, 10, 9, 30) }),
  onTheDayNew: await redRun([reds[0]], 'none', newDose(red, day(2026, 11, 19)), { opened: day(2026, 11, 19, 9, 30) }),
};
// Both saves carry the same Date received: the same dose, entered twice.
const sameDate = [visit(OCT, red), visit(SOON, red, { given: OCT })];
out.red.sameDateFirst = await redRun(sameDate, OCT, note);
out.red.sameDateSecond = await redRun(sameDate, SOON, note);
// A form from before Date received: the visit date is the date of the dose.
const old = [visit(OCT, red, { given: null }), visit(SOON, red)];
out.red.oldForm = await redRun(old, OCT, given(10, 20));

// A return date that has passed since the visit.
const past = [visit(OCT, blue, { next: NOV }), visit(NOV, blue, { next: DEC })];
out.past = {
  first: await run(past, OCT, note),
  second: await run(past, NOV, note),
  returnDate: await run(past, OCT, (form) => form.enter('return_date', day(2026, 11, 25))),
  visitDate: await run([past[0]], OCT, visitDate(10, 21)),
};
process.stdout.write(JSON.stringify(out));
