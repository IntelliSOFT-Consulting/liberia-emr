import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import { concept, day, openForm, read } from '../immunizations/immunization-form-engine.mjs';

const engine = '@openmrs/esm-form-engine-lib/dist';
const { default: NumberField } = await import(`${engine}/components/inputs/number/number.component.js`);
const { FormProvider } = await import(`${engine}/provider/form-provider.js`);

const triage = read('backend_configuration/ampathforms/triage_form.json', 'content-liberia-opd-ipd');
const opd = read('backend_configuration/ampathforms/opd_consultation_form.json', 'content-liberia-opd-ipd');
const tb = read('backend_configuration/ampathforms/tb_screening-national.json');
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

/** As a visit saved by another application, which gives its answers no path. */
const withoutPaths = (answers) => (editing) => {
  const strip = (list) => list.forEach((item) => { delete item.formFieldPath; strip(item.groupMembers ?? []); });
  Object.assign(editing.obs, visit(opd, answers).obs);
  strip(editing.obs);
  return editing;
};

async function run(schema, patient, steps, saved) {
  const editing = typeof saved === 'function' ? saved(visit(schema, {})) : saved && visit(schema, saved);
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

const YES = concept('ciel.yes');
const NO = concept('ciel.no');
const enter = (id, value) => (form) => form.enter(id, value);
const screened = {
  contact_of_tb_patient: NO, coughing_2_weeks_or_more: NO, night_sweats: NO, weight_loss: NO, fever: NO, swelling_in_any_part_of_the_body: NO,
  date_the_screening_was_conducted: '2026-12-15', result_of_the_sputum_test_or_other_diagnostic_evaluation: 'none', observation: 'none',
};
const treated = Object.entries({ ...screened, previously_treated_for_tb: YES, date_tb_treatment_was_started: '2020-01-05' })
  .map(([id, value]) => enter(id, value));
const savedTb = {
  ...screened, total_score: 0, previously_treated_for_tb_group: { previously_treated_for_tb: YES, date_tb_treatment_was_started: '2020-01-05' },
};
const savedOpd = { patientCategory: concept('visit-type-opd-new'), presentingComplaint: 'cough', temperature: 37, height: 160 };
const referred = Object.entries({
  ...savedOpd, outcomeDisposition: concept('ciel.disposition-refer'), referralDestination: 'County hospital', referralReason: 'review',
}).map(([id, value]) => enter(id, value));

process.stdout.write(JSON.stringify({
  number: {
    complete: await run(triage, child, young),
    emptied: await run(triage, child, [...young, type('weight', '')]),
    optional: await run(triage, adult, [...all, type('muac', '25'), type('muac', '')]),
    edited: await run(triage, adult, [type('muac', '')], saved),
    editedMandatory: await run(triage, adult, [type('weight', '')], saved),
    editedToZero: await run(triage, adult, [type('pain_score', '0')], { ...saved, pain_score: 3 }),
  },
  hidden: {
    shown: await run(tb, adult, treated),
    hidden: await run(tb, adult, [...treated, enter('previously_treated_for_tb', NO)]),
    back: await run(tb, adult, [...treated, enter('previously_treated_for_tb', NO), enter('previously_treated_for_tb', YES)]),
    unchanged: await run(tb, adult, [], savedTb),
    edited: await run(tb, adult, [enter('previously_treated_for_tb', NO)], savedTb),
    referral: await run(opd, adult, [...referred, enter('outcomeDisposition', concept('ciel.disposition-discharge'))]),
    referralShown: await run(opd, adult, referred),
    opdEdited: await run(opd, adult, [enter('followupRequired', NO), enter('jaundice', NO)], {
      ...savedOpd, followup_group: { followupRequired: YES, followupDate: '2099-01-05' }, jaundice_group: { jaundice: YES, jaundiceClinicalFindings: 'yellow' },
    }),
    otherFinding: await run(opd, adult, [], withoutPaths({
      ...savedOpd, jaundice_group: { jaundice: NO }, pallor_group: { pallor: YES, pallorClinicalFindings: 'pale' },
    })),
  },
}));
