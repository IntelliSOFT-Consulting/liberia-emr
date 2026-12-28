import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { getGlobalStore } from '@openmrs/esm-framework';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const national = 'content-packages/content-liberia-national/configuration';
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the engine's registry and its expression runner import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { ProgramStateAdapter } = await import(`${engine}/adapters/program-state-adapter.js`);
const { prepareEncounter, preparePatientPrograms } = await import(
  `${engine}/processors/encounter/encounter-processor-helper.js`
);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { DateValidator } = await import(`${engine}/validators/date-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { evalConditionalRequired } = await import(`${engine}/utils/form-helper.js`);
const { calcLiberiaWhz, isMuacRequired } = await import('./who-whz.ts');

// The form engine reads the helpers this package registers at startup from the same store.
const state = getGlobalStore('forms-engine-store', { expressionHelpers: {} }).getState();
state.expressionHelpers = { ...state.expressionHelpers, calcLiberiaWhz, isMuacRequired };

const vars = new Map();
for (const pkg of readdirSync(join(root, 'content-packages'))) {
  let text = '';
  try {
    text = readFileSync(join(root, 'content-packages', pkg, 'configuration/variables.properties'), 'utf8');
  } catch {
    continue;
  }
  for (const line of text.split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
const read = (path) =>
  readFileSync(join(root, path), 'utf8').replace(/\$\{([^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
    return vars.get(name);
  });
const csv = (path) =>
  read(`${national}/backend_configuration/${path}`)
    .trim()
    .split('\n')
    .slice(1)
    .map((line) => line.split(','));

const adapters = { obs: ObsAdapter, programState: ProgramStateAdapter };
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
// 13 months old on the visit date.
const patient = { id: 'patient-uuid', birthDate: '2025-11-20', sex: 'M', age: 1 };
const visitDate = new Date('2026-12-26T08:00:00.000Z');
const v = (name) => vars.get(`var.${name}.uuid`);
const status = (name) => v(`workflowstate.nutrition.${name}`);

/** Fills a form, evaluates what is visible and required, validates it and builds both payloads. */
function run(file, answers, { mode = 'enter', enrolments = [enrolledIn('outpatient')], sex = 'M' } = {}) {
  const raw = JSON.parse(read(`${national}/backend_configuration/ampathforms/${file}`));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const subject = { ...patient, sex };
  const values = { encounterDate: visitDate };
  const context = { patient: subject, customDependencies: { patientPrograms: enrolments } };
  const expression = { patient: subject, mode };
  for (const field of fields) {
    if (field.type === 'programState') values[field.id] = ProgramStateAdapter.getInitialValue(field, null, context);
  }
  const opened = values.treatment_status ?? null;
  Object.assign(values, answers);
  const node = (field) => ({ value: field, type: 'field' });
  for (const field of fields) {
    field.isHidden = Boolean(
      field.hide && evaluateExpression(field.hide.hideWhenExpression, node(field), fields, values, expression),
    );
    field.isRequired =
      typeof field.required === 'object' ? evalConditionalRequired(field, fields, values) : field.required === true;
  }
  const whz = fields.find((field) => field.id === 'whz');
  if (whz) {
    values.whz = evaluateExpression(whz.questionOptions.calculate.calculateExpression, node(whz), fields, values, expression);
  }
  for (const field of fields) {
    if (!field.isHidden && adapters[field.type] && values[field.id] != null) {
      adapters[field.type].transformFieldValue(field, values[field.id], context);
    }
  }
  const errors = {};
  const valid = validateForm({
    formFields: fields,
    formFieldValidators: validators,
    patient: subject,
    sessionMode: mode,
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    { patient: subject, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: null, formFields: fields, visit: null, deletedFields: [] },
    visitDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  let programs;
  try {
    programs = preparePatientPrograms(fields, subject, enrolments).map(({ uuid, program, states }) => ({
      uuid,
      program,
      states: states.map((s) => s.state),
    }));
  } catch (error) {
    programs = error.constructor.name;
  }
  return {
    valid,
    errors,
    opened,
    whz: values.whz ?? null,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: encounter.obs.map((o) => [o.concept, o.value]),
    programs,
    questions: Object.fromEntries(
      fields
        .filter((field) => field.questionOptions.answers)
        .map((field) => [
          field.id,
          { concept: field.questionOptions.concept, answers: field.questionOptions.answers.map((a) => a.value ?? a.concept) },
        ]),
    ),
  };
}

function enrolledIn(arm) {
  return {
    uuid: 'enrolment-uuid',
    program: { uuid: v('program.nutrition') },
    states: arm
      ? [{ endDate: null, state: { uuid: status(arm), programWorkflow: { uuid: v('workflow.nutrition-treatment') } } }]
      : [],
  };
}

const ADMISSION = 'nutrition_admission-national.json';
const FOLLOWUP = 'nutrition_followup-national.json';
const admitted = {
  weight: 7,
  height: 75,
  muac: 11.2,
  oedema_grade: v('concept.ciel.1107'),
  admission_criterion: [v('concept.nutrition.criterion-muac'), v('concept.nutrition.criterion-whz')],
  appetite_test: v('concept.nutrition.appetite-good'),
  medical_complications: v('concept.ciel.no'),
  treatment_status: status('outpatient'),
  rutf_sachets_given: 14,
  next_visit: new Date('2027-01-02T00:00:00.000Z'),
};
const seen = { weight: 7.4, muac: 11.6, oedema_grade: v('concept.ciel.1107'), rutf_sachets_given: 14 };
const without = (object, ...keys) => Object.fromEntries(Object.entries(object).filter(([key]) => !keys.includes(key)));
const unset = { enrolments: [enrolledIn(null)] };
const exits = ['cured', 'defaulted', 'died', 'non-response', 'transferred'];

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].filter(([k]) => /nutrition/.test(k)).map(([k, value]) => [k.slice(4, -5), value])),
    femaleOnly: read('content-packages/content-liberia-mch/configuration/backend_configuration/globalproperties/gp-forms.xml')
      .match(/femaleOnlyUuids<\/property>\s*<value>([^<]*)/)[1].split(','),
    episodeRules: JSON.parse(
      read('content-packages/content-liberia-mch/configuration/backend_configuration/globalproperties/gp-forms.xml')
        .match(/programEpisodeRules<\/property>\s*<value>([^<]*)/)[1],
    ),
    states: csv('programworkflowstates/programworkflowstates-nutrition-national.csv').map(([uuid, , workflow, , initial, terminal]) => ({ uuid, workflow, initial, terminal })),
    conceptAnswers: Object.fromEntries(
      csv('concepts/nutrition-national.csv').filter((row) => row[7]).map((row) => [row[0], row[7].split(';')]),
    ),
    admission: Object.fromEntries([['male', 'M'], ['female', 'F']].map(([name, sex]) => [name, run(ADMISSION, admitted, { ...unset, sex })])),
    admissionMissing: run(ADMISSION, {}, unset),
    admissionLargeMuac: run(ADMISSION, { ...admitted, muac: 14, weight: 10 }, unset),
    admissionMillimetres: run(ADMISSION, { ...admitted, muac: 112 }, unset),
    admissionNoHeight: run(ADMISSION, without(admitted, 'height'), unset),
    admissionComplicated: run(ADMISSION, { ...admitted, medical_complications: v('concept.ciel.yes') }, unset),
    admissionPastVisit: run(ADMISSION, { ...admitted, next_visit: new Date('2026-12-20T00:00:00.000Z') }, unset),
    neverEnrolled: run(ADMISSION, admitted, { enrolments: null }),
    routine: run(FOLLOWUP, seen),
    moved: run(FOLLOWUP, { ...seen, treatment_status: status('inpatient') }),
    exits: Object.fromEntries(exits.map((name) => [name, run(FOLLOWUP, { ...seen, treatment_status: status(name) })])),
    absent: Object.fromEntries(exits.map((name) => [name, run(FOLLOWUP, { treatment_status: status(name) }).errors])),
    editAfterExit: run(FOLLOWUP, seen, { mode: 'edit', enrolments: [] }),
    editDefaulter: run(FOLLOWUP, {}, { mode: 'edit', enrolments: [] }),
  }),
);
