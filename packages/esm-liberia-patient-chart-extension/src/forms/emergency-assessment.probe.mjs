import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const backend = 'content-liberia-opd-ipd/configuration/backend_configuration';
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the engine's registry and its expression runner import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { EncounterDatetimeAdapter } = await import(`${engine}/adapters/encounter-datetime-adapter.js`);
const { getMutableSessionProps, hydrateRepeatField, prepareEncounter } = await import(
  `${engine}/processors/encounter/encounter-processor-helper.js`
);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { DateValidator } = await import(`${engine}/validators/date-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);
const { evaluateAsyncExpression, evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);

const vars = new Map();
for (const pkg of readdirSync(packages)) {
  let text = '';
  try {
    text = readFileSync(join(packages, pkg, 'configuration/variables.properties'), 'utf8');
  } catch {
    continue;
  }
  for (const line of text.split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
const source = (path) => readFileSync(join(packages, path), 'utf8');
const read = (path) =>
  source(path).replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
    return vars.get(name);
  });
const c = (name) => vars.get(`var.concept.${name}.uuid`);

const FORM = `${backend}/ampathforms/emergency_assessment_form.json`;
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const patient = { id: 'patient-uuid', birthDate: '1990-05-01', sex: 'F', age: 36 };
const opened = new Date('2026-12-26T08:00:00.000Z');
const raw = JSON.parse(read(FORM));
const load = () =>
  DefaultFormSchemaTransformer.transform(structuredClone(raw)).pages
    .flatMap((page) => page.sections)
    .flatMap((section) => section.questions);

/** What the engine does with the date and time: the starting value, then the calculate expression, then the save. */
async function assessedAt(fields, values, mode, stored) {
  const field = fields.find((f) => f.id === 'encounterDate');
  values.encounterDate ??= EncounterDatetimeAdapter.getInitialValue(field, stored, { sessionDate: opened });
  const { calculate } = field.questionOptions;
  if (calculate) {
    values.encounterDate = await evaluateAsyncExpression(
      calculate.calculateExpression, { value: field, type: 'field' }, fields, values, { patient, mode },
    );
    EncounterDatetimeAdapter.transformFieldValue(field, values.encounterDate, {});
  }
  return getMutableSessionProps({
    formFields: fields,
    location: { uuid: 'location-uuid' },
    currentProvider: { uuid: 'provider-uuid' },
    customDependencies: {},
    sessionDate: opened,
    domainObjectValue: stored,
    visit: { startDatetime: '2026-12-26T07:00:00.000Z' },
  }).encounterDate;
}

/** Opens the form (again, if there is a stored encounter), gives the answers, validates and builds what is saved. */
async function run(answers, stored = null) {
  ObsAdapter.tearDown();
  const fields = load();
  const mode = stored ? 'edit' : 'enter';
  const values = {};
  for (const field of fields.filter((f) => f.type === 'obs')) {
    const empty = field.questionOptions.rendering === 'checkbox' ? [] : '';
    const value = stored ? await ObsAdapter.getInitialValue(field, stored, { domainObjectValue: stored }) : empty;
    values[field.id] = value === '' ? empty : value;
  }
  const reopened = { ...values };
  Object.assign(values, answers);
  const encounterDate = await assessedAt(fields, values, mode, stored);
  for (const field of fields) {
    field.isRequired = field.required === true;
    field.isHidden = Boolean(
      field.hide &&
        evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, { patient, mode }),
    );
  }
  for (const id of Object.keys(answers)) {
    const field = fields.find((f) => f.id === id);
    if (field.type === 'obs') ObsAdapter.transformFieldValue(field, answers[id], { patient });
  }
  const errors = {};
  validateForm({
    formFields: fields,
    formFieldValidators: validators,
    patient,
    sessionMode: mode,
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: stored, formFields: fields, visit: null, deletedFields: [] },
    encounterDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    errors,
    reopened,
    encounterDate,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: encounter.obs.map((obs) =>
      obs.voided ? [obs.uuid, 'voided'] : [obs.uuid ?? obs.formFieldPath.replace('rfe-forms-', ''), obs.concept, obs.value],
    ),
    encounter,
  };
}

/** The encounter as the server returns it. */
const store = (encounter) => ({
  ...encounter,
  uuid: 'encounter-uuid',
  encounterDatetime: '2026-12-26T07:40:00.000+0000',
  encounterProviders: [{ provider: { uuid: 'provider-uuid' } }],
  obs: encounter.obs.map((obs) => ({
    ...obs,
    uuid: obs.formFieldPath.replace('rfe-forms-', 'stored-'),
    concept: { uuid: obs.concept },
    value: /^\d\d:\d\d$/.test(obs.value)
      ? `1970-01-01T${obs.value}:00.000+0000`
      : /^[0-9a-f-]{36}$|A{10}$/.test(obs.value) ? { uuid: obs.value } : obs.value,
  })),
});

/**
 * A repeating group with an answer missing in its first row, saved and reopened. The engine looks
 * for a missing answer by its concept in the whole encounter, so row 1 gets the answer of row 2.
 */
async function reopenedRepeatingGroup() {
  ObsAdapter.tearDown();
  const child = (id) => ({ id, type: 'obs', questionOptions: { rendering: 'text', concept: `${id}-concept` } });
  const schema = {
    pages: [{ sections: [{ questions: [{
      id: 'row', type: 'obsGroup', questionOptions: { rendering: 'repeating', concept: 'row-concept' },
      questions: [child('action'), child('dose')],
    }] }] }],
  };
  const [group] = DefaultFormSchemaTransformer.transform(schema).pages[0].sections[0].questions;
  const member = (id, value) => ({ uuid: `${id}-obs`, concept: { uuid: `${id.split('_')[0]}-concept` }, formFieldPath: `rfe-forms-${id}`, value });
  const row = (id, groupMembers) => ({ uuid: `${id}-obs`, concept: { uuid: 'row-concept' }, formFieldPath: `rfe-forms-${id}`, groupMembers });
  const stored = {
    obs: [row('row', [member('action', 'Oxygen')]), row('row_1', [member('action_1', 'Diazepam'), member('dose_1', 'Dose of row 2')])],
    orders: [],
    diagnoses: [],
  };
  const context = { domainObjectValue: stored, formFieldAdapters: { obs: ObsAdapter, obsGroup: ObsAdapter }, patient };
  const values = {};
  for (const field of [group, ...group.questions]) values[field.id] = await ObsAdapter.getInitialValue(field, stored, context);
  await hydrateRepeatField(group, stored, values, context);
  return [[values.action, values.dose], [values.action_1, values.dose_1]];
}

const INJURY = c('ciel.124193');
const BITE = c('emergency.bite');
const POISONING = c('ciel.114088');
const time = (hours, minutes) => new Date(2026, 11, 26, hours, minutes);
const complete = {
  emergency_signs: [c('sign.apnoea'), c('emergency.severe-dehydration')],
  treatment_log: '10:05 oxygen by mask, Nurse A.\n10:10 fluids, PA B.',
  emergency_cause: [INJURY, BITE, POISONING],
  injury_mechanism: c('ciel.118350'),
  injury_place: c('emergency.place-home'),
  injury_details: 'Fell from a tree',
  bite_type: c('emergency.bite-snake'),
  poison_type: c('ciel.1067'),
  agent_details: 'Black snake',
  exposure_date: new Date('2026-12-25T00:00:00'),
  exposure_time: time(21, 30),
  ended_time: time(11, 15),
  emergency_outcome: c('ciel.disposition-admit'),
};
const outcome = (name) => run({ emergency_outcome: c(name) });

const blank = await run({});
const full = await run(complete);
const started = await run({ treatment_log: '10:05 oxygen by mask, Nurse A.', emergency_cause: [INJURY], injury_details: 'Fell' });
const text = source(FORM);
const rawForm = JSON.parse(text);
const questions = rawForm.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const resolved = raw.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const rows = read(`${backend}/concepts/concepts-emergency-opd-ipd.csv`)
  .trim()
  .split('\n')
  .slice(1)
  .map((line) => line.match(/("[^"]*"|[^,]*)(,|$)/g).map((cell) => cell.replace(/,$/, '')));

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    opened,
    blank,
    full,
    injury: (await run({ emergency_cause: [INJURY] })).visible,
    bite: (await run({ emergency_cause: [BITE] })).visible,
    poisoning: (await run({ emergency_cause: [POISONING] })).visible,
    home: await outcome('ciel.disposition-discharge'),
    admitted: await outcome('ciel.disposition-admit'),
    referred: await outcome('emergency.referred'),
    died: await outcome('ciel.disposition-died'),
    endedWithoutOutcome: (await run({ ended_time: time(11, 15) })).errors,
    futureExposure: (await run({ emergency_cause: [BITE], exposure_date: new Date('2999-01-01T00:00:00') })).errors,
    // Saved during treatment, then edited when the emergency ends.
    finished: await run({ ended_time: time(11, 15), emergency_outcome: c('ciel.disposition-discharge') }, store(started.encounter)),
    notInjury: (await run({ emergency_cause: [] }, store(started.encounter))).obs,
    reopenedFull: (await run({}, store(full.encounter))),
    correctedDate: (await run({ encounterDate: new Date('2026-12-26T07:10:00.000Z') })).encounterDate,
    repeatingGroup: await reopenedRepeatingGroup(),
    renderings: questions.map((q) => q.questionOptions.rendering),
    required: questions.filter((q) => q.required).map((q) => q.id),
    notes: Object.fromEntries(questions.filter((q) => q.type === 'markdown').map((q) => [q.id, q.value.join(' ')])),
    concepts: questions.map((q) => q.questionOptions.concept).filter(Boolean),
    answers: Object.fromEntries(
      resolved.filter((q) => q.questionOptions.answers).map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(rows.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    datatypes: Object.fromEntries(rows.map((row) => [row[0], row[6]])),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    // Every number a rule or a text could hold.
    wording: questions.flatMap((q) => [
      q.label, q.questionInfo, q.hide?.hideWhenExpression, ...(q.value ?? []),
      ...(q.validators ?? []).flatMap((rule) => [rule.failsWhenExpression, rule.warnsWhenExpression, rule.message]),
    ]).filter(Boolean).map((line) => line.replace(/\$\{[^}]+\}/g, '')),
    form: { name: raw.name, encounter: raw.encounter, description: raw.description },
    encounterTypes: read(`${backend}/encountertypes/encountertypes-emergency-opd-ipd.csv`).trim().split('\n').slice(1).map((line) => line.split(',')[2]),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
  }),
);
