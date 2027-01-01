import { readdirSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { formDateText } from '../immunizations/clinical-date.ts';
import { concept, day, openForm, pregnancy, read, savedVisit } from '../immunizations/immunization-form-engine.mjs';
import { vaccineSavedInVisit } from '../immunizations/saved-row.ts';

const packages = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../content-packages');
const adult = { birthDate: '1990-05-01', gender: 'female', sex: 'F', age: 36 };
const wire = (value) => JSON.parse(JSON.stringify(value ?? null));

/** What OpenmrsDatePicker and the date field of the engine hand over: the day, with the time the field held. */
const picked = (month, date, held) => day(2026, month, date, held?.getHours?.() ?? 0, held?.getMinutes?.() ?? 0);

const visitOn = (schema, encounterDatetime, obs = []) => ({
  uuid: 'saved', patient: { uuid: 'patient-uuid' }, form: { uuid: schema.uuid }, encounterDatetime,
  encounterProviders: [], orders: [], diagnoses: [], obs,
});
const sentVisitDate = (form) => wire(form.save().encounter.encounterDatetime);

/** A new visit opened at that moment, and a saved one. */
async function visitDate(schema, id) {
  const out = { opened: {}, picked: {}, reopened: {} };
  for (const moment of ['2026-12-10T00:10:00.000Z', '2026-12-10T12:00:00.000Z', '2026-12-10T22:30:00.000Z']) {
    const open = () => openForm({ patient: adult, schema, opened: new Date(moment) });
    const form = await open();
    out.opened[moment] = [formDateText(form.values[id]), sentVisitDate(form)];
    await form.enter(id, picked(12, 5, form.values[id]));
    out.picked[moment] = sentVisitDate(form);
    const saved = moment.replace('Z', '+0000');
    const again = await openForm({ patient: adult, schema, opened: day(2026, 12, 20, 9), editing: visitOn(schema, saved) });
    const shown = again.values[id];
    const untouched = sentVisitDate(again);
    await again.enter(id, picked(12, 10, shown));
    const same = sentVisitDate(again);
    await again.enter(id, picked(12, 7, shown));
    out.reopened[moment] = [formDateText(shown), untouched, same, sentVisitDate(again)];
  }
  return out;
}

/** A date answer: sent, read again as the server returns a Date answer, and entered again unchanged. */
async function dateAnswer(schema, id) {
  // Some questions want a day before the visit, others the day itself or one to come.
  for (const [text, date] of [['2026-12-05', day(2026, 12, 5)], ['2026-12-10', day(2026, 12, 10)], ['2099-01-05', day(2099, 1, 5)]]) {
    const form = await openForm({ patient: adult, schema, opened: day(2026, 12, 10, 9) });
    // The date of a viral load is refused without the viral load.
    if (id === 'viral_load_date') await form.enter('viral_load', 40);
    await form.enter(id, date);
    const field = form.field(id);
    const sent = wire(field.meta.submission?.newValue);
    if (!sent) continue;
    const obs = [{ uuid: 'saved-answer', concept: { uuid: field.questionOptions.concept }, formFieldPath: `rfe-forms-${id}`, value: text }];
    const again = await openForm({
      patient: adult, schema, opened: day(2026, 12, 20, 9), editing: visitOn(schema, '2026-12-10T12:00:00.000+0000', obs),
    });
    const shown = formDateText(again.values[id]);
    await again.enter(id, date);
    return { sent: sent.value === text, shown: shown === text, sentAgain: wire(again.field(id).meta.submission?.newValue) !== null };
  }
  return null;
}

/** The same for an answer with a time: sent to the minute, as the clock of the browser shows it. */
async function timeAnswer(schema, id) {
  const schemaOpened = { patient: adult, schema, opened: day(2026, 12, 10, 9) };
  const form = await openForm(schemaOpened);
  await form.enter(id, day(2026, 12, 9, 21, 30));
  const field = form.field(id);
  const obs = [{ uuid: 'saved-answer', concept: { uuid: field.questionOptions.concept }, formFieldPath: `rfe-forms-${id}`, value: '2026-12-09T21:30:00.000+0000' }];
  const again = await openForm({ ...schemaOpened, editing: visitOn(schema, '2026-12-10T12:00:00.000+0000', obs) });
  const shown = again.values[id];
  return { sent: wire(field.meta.submission?.newValue).value, shown: [shown.getDate(), shown.getHours(), shown.getMinutes()] };
}

const out = { timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone, visits: {}, answers: {}, exact: {}, times: {} };
for (const pkg of readdirSync(packages).filter((name) => name.startsWith('content-liberia'))) {
  const folder = 'backend_configuration/ampathforms';
  let files = [];
  try {
    files = readdirSync(resolve(packages, pkg, 'configuration', folder)).filter((name) => name.endsWith('.json'));
  } catch {
    continue;
  }
  for (const file of files) {
    const schema = read(`${folder}/${file}`, pkg);
    const questions = schema.pages.flatMap((page) => page.sections ?? []).flatMap((section) => section.questions ?? [])
      .flatMap((question) => [question, ...(question.questions ?? [])]);
    for (const { id, type, datePickerFormat, questionOptions } of questions) {
      const key = `${file} ${id}`;
      if (type === 'encounterDatetime') {
        (questionOptions.rendering === 'date' ? out.visits : out.exact)[key] = await visitDate(schema, id);
      } else if (questionOptions?.rendering === 'datetime') {
        out.times[key] = await timeAnswer(schema, id);
      } else if (questionOptions?.rendering?.startsWith('date') && datePickerFormat !== 'timer') {
        out.answers[key] = await dateAnswer(schema, id);
      }
    }
  }
}

// Eligibility reads the visit date that is saved. The girl is 9 on 10 December.
const route = concept('national.intradermal');
const girl = { birthDate: '2017-12-10', gender: 'female', sex: 'F', age: 9 };
// 5 on 10 December.
const child = { birthDate: '2021-12-10', gender: 'female', sex: 'F', age: 5 };
const woman = { birthDate: '1996-05-01', gender: 'female', sex: 'F', age: 30 };
async function give(vaccine, patient, history, opened) {
  const form = await openForm({ patient, history, opened: new Date(opened) });
  if (patient.age <= 18) {
    await form.enter('parent_caregiver', 'Test caregiver');
    await form.enter('caregiver_phone_number', '0770000000');
  }
  await form.enter('vaccine_name', concept(vaccine));
  await form.enter('route', route);
  await form.enter('return_date', day(2099, 1, 5));
  return form.save().errors;
}
const td1 = savedVisit('td1', '2026-11-12', [{ vaccine: concept('national.td'), route }]);
out.vaccines = {
  // 23:30 on the 9th in Monrovia is the 10th in Nairobi; 00:30 on the 10th is the 9th in New York.
  dayBeforeBirthday: await give('national.hpv1', girl, [], '2026-12-09T23:30:00.000Z'),
  birthday: await give('national.hpv1', girl, [], '2026-12-10T08:00:00.000Z'),
  dayBeforeInterval: await give('national.td2', woman, [pregnancy('2026-11-01'), td1], '2026-12-09T23:30:00.000Z'),
  interval: await give('national.td2', woman, [pregnancy('2026-11-01'), td1], '2026-12-10T08:00:00.000Z'),
  pfizerDayBeforeBirthday: await give('national.pediatric-pfizer-covid-19-dose-1', child, [], '2026-12-09T23:30:00.000Z'),
  pfizerBirthday: await give('national.pediatric-pfizer-covid-19-dose-1', child, [], '2026-12-10T00:30:00.000Z'),
};
// A visit saved late in the evening in Liberia: the day the form shows is the day it was saved with.
const savedOn = (date) => vaccineSavedInVisit({
  encounters: [{ uuid: 'late', encounterDatetime: '2026-12-10T22:30:00.000+0000', obs: [{ concept: { uuid: 'question' }, value: { uuid: 'opv1' } }] }],
  editingEncounterUuid: 'late', vaccineQuestionUuid: 'question', vaccineConceptUuid: 'opv1', evaluationDate: day(2026, 12, date),
});
out.sameDay = [savedOn(10), savedOn(11), savedOn(9)];
process.stdout.write(JSON.stringify(out));
