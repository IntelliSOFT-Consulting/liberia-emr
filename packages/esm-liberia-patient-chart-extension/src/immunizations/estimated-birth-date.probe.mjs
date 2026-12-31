import { getGlobalStore } from '@openmrs/esm-framework';
import { concept, day, openForm, pregnancy, raw, savedVisit } from './immunization-form-engine.mjs';

const { evaluateExpression } = await import('@openmrs/esm-form-engine-lib/dist/utils/expression-runner.js');

const VACCINE = {
  hpv1: concept('national.hpv1'), hpv2: concept('national.hpv2'), jj: concept('national.j-j'), opv1: concept('national.opv1'),
  bcg: concept('national.bcg'), td1: concept('national.td'), pfizer1: concept('national.pediatric-pfizer-covid-19-dose-1'),
};
const route = concept('national.intradermal');
const config = globalThis.__esmConfig.routineImmunizations;
const question = raw.pages[0].sections[1].questions.find((item) => item.id === 'vaccine_administration').questions[0];
const isOffered = (vaccine, patient, values = {}) => !evaluateExpression(
  question.questionOptions.answers.find((answer) => answer.concept === VACCINE[vaccine]).hide.hideWhenExpression,
  { value: question, type: 'field' }, [], values, { patient, mode: 'enter' },
);

/** `birthDate` as FHIR gives it, `storedBirthDate` as registration saved it. The age is the form engine's. */
const girl = (birthDate, storedBirthDate, age, more = {}) => ({ birthDate, storedBirthDate, age, gender: 'female', sex: 'F', ...more });
const given = (vaccine, date, uuid = `given-${date}`) => savedVisit(uuid, date, [{ vaccine: VACCINE[vaccine], route }]);

async function run(patient, vaccine = 'hpv1', { history = [], historyDown = false, editing, opened = day(2026, 12, 28, 9, 30), then } = {}) {
  const form = await openForm({ patient, history, historyDown, editing, opened });
  if (!editing) {
    if (patient.age <= 18) {
      await form.enter('parent_caregiver', 'Test caregiver');
      await form.enter('caregiver_phone_number', '0770000000');
    }
    await form.enter('vaccine_name', VACCINE[vaccine]);
    await form.enter('route', route);
    await form.enter('return_date', day(2099, 1, 5));
  }
  await then?.(form);
  const { saved, errors, encounter } = form.save();
  const sent = JSON.stringify(encounter.obs);
  return {
    saved, errors, gate: form.values.hpv_gate ?? null, status: form.values.hpv_status ?? null,
    note: form.values.hpv_age_note || '', isNoteSent: sent.includes('estimated'),
    offered: vaccine.startsWith('hpv') && isOffered(vaccine, patient, form.values),
  };
}

const ten = girl('2016', '2016-08-28T00:00:00.000+0000', 10);
// The year alone makes her 14. She is 13 by the date in registration.
const thirteen = girl('2012', '2012-12-31T00:00:00.000+0000', 14);
const fourteen = girl('2012', '2012-12-28T00:00:00.000+0000', 14);
// The year alone makes her 9. She is 8 by the date in registration.
const eight = girl('2017', '2017-12-29T00:00:00.000+0000', 9);
const nine = girl('2017', '2017-12-28T00:00:00.000+0000', 9);
const exact = { birthDate: '2016-08-28', age: 10, gender: 'female', sex: 'F' };
const first = given('hpv1', '2026-05-01');

const all = async () => ({
  ten: await run(ten),
  yearAndMonth: await run(girl('2016-08', '2016-08-28T00:00:00.000+0000', 10)),
  thirteen: await run(thirteen),
  fourteen: await run(fourteen),
  eight: await run(eight),
  nine: await run(nine),
  exact: await run(exact),
  boy: await run({ ...ten, gender: 'male', sex: 'M' }),
  noStoredDate: await run({ ...ten, storedBirthDate: undefined }),
  historyDown: await run(ten, 'hpv1', { historyDown: true }),
  duplicate: await run(ten, 'hpv1', { history: [first] }),
  hpv2: await run(ten, 'hpv2', { history: [first] }),
  hpv2TooSoon: await run(ten, 'hpv2', { history: [given('hpv1', '2026-10-01')] }),
  hpv2TooOld: await run(fourteen, 'hpv2', { history: [first] }),
  otherVaccine: await run(ten, 'hpv1', { then: async (form) => {
    await form.enter('vaccine_name', VACCINE.opv1);
    await form.enter('route', route);
  } }),
  edited: await run(ten, 'hpv1', { history: [given('hpv1', '2026-12-01', 'editing')], editing: given('hpv1', '2026-12-01', 'editing') }),
});

const out = {};
config.hpvOnEstimatedAge = true;
out.allowed = await all();
config.hpvOnEstimatedAge = false;
out.refused = await all();
config.hpvOnEstimatedAge = true;

const offered = (patient) => isOffered('hpv1', patient);
out.offered = {
  estimated: [3, 8, 9, 14, 18, 19].filter((age) => offered(girl('2016', '', age))),
  exact: [3, 8, 9, 13, 14, 18].filter((age) => offered({ ...exact, age })),
};

// What the other checks of the form do with an estimated date.
const baby = girl('2026-10', '2026-10-20T00:00:00.000+0000', 0);
out.others = {
  opv1: await run(baby, 'opv1'),
  bcg: await run(baby, 'bcg'),
  pfizer1: await run(girl('2018', '2018-08-28T00:00:00.000+0000', 8), 'pfizer1'),
  td1: await run(girl('1996', '1996-08-28T00:00:00.000+0000', 30), 'td1', { history: [pregnancy('2026-12-01')] }),
};
const { expressionHelpers } = getGlobalStore('forms-engine-store', {}).getState();
out.others.vitaminA = expressionHelpers.vitaminACurrentStrength('2025-10', day(2026, 12, 28));

// Form 1.17 with this extension: it does not pass the last argument, so nothing changes for it.
const gate = expressionHelpers.hpvAdministrationGate;
expressionHelpers.hpvAdministrationGate = (...args) => gate(...args.slice(0, 8));
out.olderForm = { ten: await run(ten), exact: await run(exact) };

// This form with an older extension: no isBirthDateEstimated, and the last argument is not read.
delete expressionHelpers.isBirthDateEstimated;
out.olderExtension = {
  ten: await run(ten), exact: await run(exact), tooOld: await run({ ...exact, birthDate: '2012-12-01', age: 14 }),
  hpv2: await run(exact, 'hpv2', { history: [first] }),
  offered: [8, 9, 13, 14].filter((age) => offered(girl('2016', '', age))),
};

process.stdout.write(JSON.stringify(out));
