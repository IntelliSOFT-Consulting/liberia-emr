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
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { DateValidator } = await import(`${engine}/validators/date-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { evalConditionalRequired } = await import(`${engine}/utils/form-helper.js`);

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
const csv = (path) =>
  read(`${backend}/${path}`)
    .trim()
    .split('\n')
    .slice(1)
    .map((line) => line.split(','));
const v = (name) => vars.get(`var.${name}.uuid`);
const c = (name) => v(`concept.${name}`);

const FORM = `${backend}/ampathforms/ncd_visit_form.json`;
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const visitDate = new Date('2026-12-26T08:00:00.000Z');

/** Opens the form with the answers given, then validates it and builds the encounter to be saved. */
function run(answers, sex = 'F') {
  const raw = JSON.parse(read(FORM));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const patient = { id: 'patient-uuid', birthDate: '1974-05-01', sex, age: 52 };
  const expression = { patient, mode: 'enter' };
  const blank = fields.map((field) => [field.id, field.questionOptions.rendering === 'checkbox' ? [] : '']);
  const values = { ...Object.fromEntries(blank), encounterDate: visitDate, ...answers };
  const hidden = (node, rule) =>
    Boolean(rule && evaluateExpression(rule.hideWhenExpression, { value: node, type: 'field' }, fields, values, expression));
  for (const field of fields) {
    field.isHidden = hidden(field, field.hide);
    field.isRequired =
      typeof field.required === 'object' ? evalConditionalRequired(field, fields, values) : field.required === true;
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
    visitDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    errors,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    diabetesTypes: fields
      .find((field) => field.id === 'diabetes_type')
      .questionOptions.answers.filter((answer) => !hidden(answer, answer.hide))
      .map((answer) => answer.concept),
    obs: encounter.obs.map((obs) => [obs.formFieldPath.replace('rfe-forms-', ''), obs.concept, obs.value]),
  };
}

const HT = c('ciel.117399');
const DM = c('ciel.119481');
const first = c('ciel.new-visit');
const followUp = c('ciel.follow-up-visit-regular');
const lifestyle = {
  tobacco_use: c('ciel.1090'),
  alcohol_use: c('ciel.159452'),
  diet: c('ncd.lifestyle-needs-improvement'),
  physical_activity: c('ncd.lifestyle-satisfactory'),
};
const complete = {
  visit_kind: first,
  ncd_conditions: [HT, DM],
  ...lifestyle,
  repeat_systolic: 158,
  repeat_diastolic: 96,
  hypertension_stage: c('ncd.hypertension-stage-1'),
  hypertension_control: c('ncd.not-controlled'),
  diabetes_type: c('ciel.diabetes-type-2'),
  hba1c: 7.2,
  foot_exam_date: new Date('2026-12-26T00:00:00'),
  foot_exam_finding: c('ciel.abnormal'),
  foot_exam_detail: 'Callus on the left heel',
  diabetes_control: c('ncd.controlled'),
  plan: 'Less salt',
  next_visit_date: new Date('2027-01-20T00:00:00'),
};
const hypertension = { visit_kind: followUp, ncd_conditions: [HT], hypertension_control: c('ncd.controlled') };
const diabetes = { visit_kind: followUp, ncd_conditions: [DM], diabetes_control: c('ncd.controlled') };

const text = source(FORM);
const raw = JSON.parse(text);
const questions = raw.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const resolved = JSON.parse(read(FORM)).pages.flatMap((page) => page.sections).flatMap((section) => section.questions);

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    blank: run({}),
    firstHypertension: run({ visit_kind: first, ncd_conditions: [HT] }),
    firstDiabetes: run({ visit_kind: first, ncd_conditions: [DM] }),
    followUpBoth: run({ visit_kind: followUp, ncd_conditions: [HT, DM] }),
    complete: run(complete),
    hypertension: run(hypertension),
    diabetes: run(diabetes),
    male: run(diabetes, 'M').diabetesTypes,
    footDated: run({ ...diabetes, foot_exam_date: new Date('2026-12-01T00:00:00') }),
    eyeAbnormal: run({
      ...hypertension,
      eye_exam_date: new Date('2026-12-01T00:00:00'),
      eye_exam_finding: c('ciel.abnormal'),
    }),
    errors: Object.fromEntries(
      Object.entries({
        systolicOnly: { ...hypertension, repeat_systolic: 158 },
        diastolicOnly: { ...hypertension, repeat_diastolic: 96 },
        reversed: { ...hypertension, repeat_systolic: 96, repeat_diastolic: 158 },
        veryHigh: { ...hypertension, repeat_systolic: 240, repeat_diastolic: 140 },
        highHba1c: { ...diabetes, hba1c: 15.4 },
        futureFoot: { ...diabetes, foot_exam_date: new Date('2999-01-01T00:00:00'), foot_exam_finding: c('ciel.normal') },
        nextDatePast: { ...diabetes, next_visit_date: new Date('2026-12-01T00:00:00') },
        nextDateFar: { ...diabetes, next_visit_date: new Date('2028-12-01T00:00:00') },
      }).map(([name, answers]) => [name, run(answers).errors]),
    ),
    // Every concept in the source must be a variable, never a UUID.
    rawConcepts: questions
      .flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)])
      .filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    // Every number in a rule or a text the user reads. Entry limits are listed apart.
    rules: questions.flatMap((q) => [
      ...(q.validators ?? []).flatMap((rule) => Object.entries(rule).filter(([key]) => key !== 'type').map(([, value]) => value)),
      q.hide?.hideWhenExpression ?? '',
      q.label ?? '',
      q.questionInfo ?? '',
      q.required?.message ?? '',
      ...(q.value ?? []),
    ]).map((rule) => String(rule).replace(/\$\{[^}]+\}/g, '')),
    limits: questions
      .filter((q) => q.questionOptions.rendering === 'number')
      .map((q) => [q.id, q.questionOptions.min, q.questionOptions.max]),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    warnings: text.includes('warnsWhenExpression'),
    form: { name: raw.name, encounter: raw.encounter },
    answers: Object.fromEntries(
      resolved
        .filter((q) => q.questionOptions.answers)
        .map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(
      csv('concepts/concepts-ncd-opd-ipd.csv').filter((row) => row[7]).map((row) => [row[0], row[7].split(';')]),
    ),
    encounterTypes: csv('encountertypes/encountertypes-ncd-opd-ipd.csv').map((row) => row[2]),
    program: csv('programs/programs-ncd-opd-ipd.csv').map((row) => row[0]),
    states: csv('programworkflowstates/programworkflowstates-ncd-opd-ipd.csv').map(
      ([uuid, , , concept, initial, terminal]) => [uuid, concept, initial, terminal],
    ),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]*)/,
    )[1],
  }),
);
