import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const backend = 'content-liberia-mch/configuration/backend_configuration';
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the engine's registry and its expression runner import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { DateValidator } = await import(`${engine}/validators/date-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);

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
const csv = (path, from = backend) =>
  read(`${from}/${path}`)
    .trim()
    .split('\n')
    .slice(1)
    .map((line) => line.split(','));
const c = (name) => vars.get(`var.concept.${name}.uuid`);

const path = (name) => `${backend}/ampathforms/${name}`;
const FORMS = {
  enrolment: path('kmc_enrolment-mch.json'),
  daily: path('kmc_daily-mch.json'),
  end: path('kmc_end-mch.json'),
};
const questionsOf = (form) => form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const recordDate = new Date('2026-12-26T08:00:00.000Z');

/** Opens a form with the answers given, then validates it and builds the encounter to be saved. */
function run(name, answers) {
  const raw = JSON.parse(read(FORMS[name]));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = questionsOf(form);
  // No programme enrolment is passed in: the forms must work without one.
  const patient = { id: 'baby-uuid', birthDate: '2026-12-20', sex: 'F', age: 0 };
  const expression = { patient, mode: 'enter' };
  const blank = fields.map((field) => [field.id, field.questionOptions.rendering.startsWith('checkbox') ? [] : '']);
  const values = { ...Object.fromEntries(blank), encounterDate: recordDate, ...answers };
  for (const field of fields) {
    field.isHidden = Boolean(
      field.hide && evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, expression),
    );
    field.isRequired = field.required === true;
  }
  for (const field of fields) {
    const value = values[field.id];
    if (!field.isHidden && field.type === 'obs' && value !== '' && value.length !== 0) {
      ObsAdapter.transformFieldValue(field, value, { patient });
    }
  }
  const errors = {};
  validateForm({
    formFields: fields,
    formFieldValidators: validators,
    patient,
    sessionMode: 'enter',
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: null, formFields: fields, visit: null, deletedFields: [] },
    recordDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    errors,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: encounter.obs.map((obs) => [obs.formFieldPath.replace('rfe-forms-', ''), obs.concept, obs.value]),
  };
}

const started = new Date('2026-12-21T00:00:00');
const future = new Date('2999-01-01T00:00:00');
const enrolment = { enrolment_reason: [c('ciel.low-birth-weight')], start_date: started };
const daily = { skin_to_skin_hours: 0, danger_signs: [c('ciel.1107')] };
const end = { end_outcome: c('kmc.discharged'), end_date: started };
const errorsOf = (name, base, changes) =>
  Object.fromEntries(Object.entries(changes).map(([key, change]) => [key, run(name, { ...base, ...change }).errors]));

const describeForm = (file) => {
  const text = source(file);
  const raw = JSON.parse(text);
  const questions = questionsOf(raw);
  return {
    name: raw.name,
    encounter: raw.encounter,
    ids: questions.map((q) => q.id),
    types: questions.map((q) => q.type),
    rawConcepts: questions
      .flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)])
      .filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    // Anything that could calculate, warn, or decide from a figure.
    decides: /warnsWhenExpression|calculateExpression|program/i.test(
      JSON.stringify(questions.map(({ value: _value, ...rest }) => rest)),
    ),
    // Every rule that can block or hide. Entry limits are checked by saving values.
    rules: questions
      .flatMap((q) => [...(q.validators ?? []).map((rule) => rule.failsWhenExpression ?? ''), q.hide?.hideWhenExpression ?? ''])
      .map((rule) => rule.replace(/\$\{[^}]+\}/g, ''))
      .filter(Boolean),
    notes: questions.flatMap((q) => q.value ?? []),
    answers: Object.fromEntries(
      questionsOf(JSON.parse(read(file)))
        .filter((q) => q.questionOptions.answers)
        .map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
  };
};
const newborn = questionsOf(JSON.parse(read(path('newborn-pnc.json'))));

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    forms: Object.fromEntries(Object.entries(FORMS).map(([name, file]) => [name, describeForm(file)])),
    blank: Object.fromEntries(Object.keys(FORMS).map((name) => [name, run(name, {})])),
    smallBaby: {
      enrolment: run('enrolment', {
        enrolment_reason: [c('ciel.low-birth-weight'), c('ciel.premature-birth')],
        birth_weight: 0.9,
        gestational_age_at_birth: 27,
        start_date: started,
      }),
      daily: run('daily', {
        weight: 0.905,
        temperature: 36.4,
        skin_to_skin_hours: 20.5,
        infant_feeding: c('mch.infant-feeding-exclusive'),
        feeding_method: [c('kmc.feeding-cup-or-spoon'), c('kmc.feeding-tube')],
        danger_signs: [c('mch.not-able-to-feed'), c('ciel.5622')],
        other_danger_sign_details: 'Pale',
        note: 'Aunt helps at night',
      }),
      end: run('end', { ...end, end_reason: 'Feeds well' }),
    },
    died: run('end', { end_outcome: c('ciel.deceased'), end_date: started }),
    errors: {
      ...errorsOf('enrolment', enrolment, {
        minimal: {},
        // The reason is the provider's: the weight entered does not have to agree with it.
        heavierThanReason: { birth_weight: 3.1 },
        gramsAtBirth: { birth_weight: 900 },
        zeroBirthWeight: { birth_weight: 0 },
        halfWeek: { gestational_age_at_birth: 31.5 },
        daysNotWeeks: { gestational_age_at_birth: 220 },
        futureStart: { start_date: future },
      }),
      ...errorsOf('daily', daily, {
        noHours: {},
        allDay: { skin_to_skin_hours: 24 },
        tooManyHours: { skin_to_skin_hours: 24.5 },
        negativeHours: { skin_to_skin_hours: -1 },
        grams: { weight: 900 },
        cold: { temperature: 33 },
        notATemperature: { temperature: 365 },
        noneAndSign: { danger_signs: [c('ciel.1107'), c('ciel.140238')] },
      }),
      ...errorsOf('end', end, { discharged: {}, futureEnd: { end_date: future } }),
    },
    newbornConcepts: Object.fromEntries(newborn.map((q) => [q.id, q.questionOptions.concept])),
    conceptAnswers: Object.fromEntries(
      [
        ...csv('concepts/concepts-kmc-mch.csv'),
        ...csv('concepts/concepts-mch.csv'),
        ...csv('concepts/infant_feeding-national.csv', backend.replace('mch', 'national')),
      ]
        .filter((row) => row[6] === 'Coded' && row[7])
        .map((row) => [row[0], row[7].split(';')]),
    ),
    hoursConcept: csv('concepts/concepts-kmc-mch.csv').find((row) => row[0] === c('kmc.skin-to-skin-hours')).slice(6),
    encounterTypes: csv('encountertypes/encountertypes-kmc-mch.csv').map((row) => row[2]),
    states: csv('programworkflowstates/programworkflowstates-kmc-mch.csv').map(([, , , concept, initial, terminal]) => [
      concept,
      initial,
      terminal,
    ]),
    programmeRules: read(`${backend}/globalproperties/gp-forms.xml`),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
  }),
);
