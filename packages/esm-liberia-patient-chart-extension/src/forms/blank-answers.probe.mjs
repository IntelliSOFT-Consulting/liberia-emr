import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { day, openForm, read } from '../immunizations/immunization-form-engine.mjs';

const engine = '@openmrs/esm-form-engine-lib/dist';
const { default: NumberField } = await import(`${engine}/components/inputs/number/number.component.js`);
const { FormProvider } = await import(`${engine}/provider/form-provider.js`);

const triage = read('backend_configuration/ampathforms/triage_form.json', 'content-liberia-opd-ipd');
const child = { birthDate: '2024-05-01', gender: 'female', sex: 'F', age: 2 };
const adult = { birthDate: '1990-05-01', gender: 'female', sex: 'F', age: 36 };

/** Types in the real number field of the engine. As the Carbon input does, it hands over '' or a number. */
const type = (id, text) => async (form) => {
  let entered;
  globalThis.__rbsUi = [];
  renderToStaticMarkup(React.createElement(
    FormProvider,
    { sessionMode: 'enter', layoutType: 'small-desktop', workspaceLayout: 'minimized' },
    React.createElement(NumberField, {
      field: form.field(id), value: form.values[id], errors: [], warnings: [], setFieldValue: (value) => { entered = [value]; },
    }),
  ));
  globalThis.__rbsUi.find((item) => item.name === 'NumberInput').onChange({}, { value: text === '' ? '' : Number(text) });
  await form.enter(id, entered[0]);
};

const path = (id) => `rfe-forms-${id}`;
const find = (schema, id) => schema.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)
  .flatMap((question) => [question, ...(question.questions ?? [])]).find((question) => question.id === id);
/** A saved answer. A group has an object of answers. */
const obs = (schema, id, value) => ({
  uuid: `saved-${id}`,
  concept: { uuid: find(schema, id).questionOptions.concept },
  formFieldPath: path(id),
  ...(value?.constructor === Object
    ? { groupMembers: Object.entries(value).map(([member, answer]) => obs(schema, member, answer)) }
    : { value: find(schema, id).questionOptions.answers ? { uuid: value } : value }),
});
const visit = (schema, answers) => ({
  uuid: 'saved', patient: { uuid: 'patient-uuid' }, form: { uuid: schema.uuid }, encounterDatetime: '2026-12-15T10:00:00.000+0000',
  encounterProviders: [], orders: [], diagnoses: [], obs: Object.entries(answers).map(([id, value]) => obs(schema, id, value)),
});

/** Sent answers by question: the value, 'voided', or the answers of a group. */
const sent = (list) => Object.fromEntries(list.map((item) => [
  (item.formFieldPath ?? path(item.uuid.replace('saved-', ''))).slice(10),
  item.voided ? 'voided' : item.groupMembers ? sent(item.groupMembers) : item.value,
]));

async function run(schema, patient, steps, saved) {
  const editing = saved && visit(schema, saved);
  const form = await openForm({ patient, schema, opened: day(2026, 12, 28, 9, 30), editing });
  for (const step of steps) await step(form);
  const { saved: ok, errors, encounter } = form.save();
  return { saved: ok, errors, sent: sent(encounter.obs), values: form.values };
}

const vitals = { temp: 36.8, hr: 100, rr: 24, sbp: 100, dbp: 60, spo2: 98, weight: 12, height: 90, pain_score: 0 };
const saved = { ...vitals, bmi: 14.8, muac: 25 };
const all = Object.entries(vitals).map(([id, value]) => type(id, String(value)));
// Blood pressure and pain are not asked for a child. Two choices are mandatory.
const choose = (id, label) => (form) => form.enter(id, form.field(id).questionOptions.answers.find((answer) => answer.label === label).concept);
const young = [
  ...all.filter((_, index) => !['sbp', 'dbp', 'pain_score'].includes(Object.keys(vitals)[index])),
  type('muac', '14'), choose('ebola_screen', 'Negative'), choose('triage_category_child', 'Non-urgent Priority'),
];

process.stdout.write(JSON.stringify({
  number: {
    complete: await run(triage, child, young),
    emptied: await run(triage, child, [...young, type('weight', '')]),
    optional: await run(triage, adult, [...all, type('muac', '25'), type('muac', '')]),
    edited: await run(triage, adult, [type('muac', '')], saved),
    editedMandatory: await run(triage, adult, [type('weight', '')], saved),
    editedToZero: await run(triage, adult, [type('pain_score', '0')], { ...saved, pain_score: 3 }),
  },
}));
