import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import dayjs from 'dayjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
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
const { evaluateExpression, evaluateAsyncExpression } = await import(`${engine}/utils/expression-runner.js`);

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
const forms = (layer) => `content-liberia-${layer}/configuration/backend_configuration/ampathforms`;
const FORMS = {
  delivery: `${forms('mch')}/third_stage_of_labor_and_delivery-mch.json`,
  late: `${forms('mch')}/birth_record-mch.json`,
  death: `${forms('opd-ipd')}/death_notification_form.json`,
};
const all = (questions = []) => questions.flatMap((question) => [question, ...all(question.questions)]);
const questionsOf = (form) => all(form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions));
const validators = {
  form_field: FieldValidator, date: DateValidator, js_expression: ExpressionValidator, default_value: { validate: () => [] },
};
const recordDate = new Date('2026-12-30T08:00:00.000Z');

/** Opens a form for a client with the answers given, then validates it and builds the encounter to be saved. */
function run(name, answers, client = {}) {
  const raw = JSON.parse(read(FORMS[name]));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = questionsOf(form);
  for (const group of fields.filter((field) => field.type === 'obsGroup')) {
    for (const child of group.questions) child.meta = { ...child.meta, groupId: group.id };
  }
  const patient = { id: 'client-uuid', birthDate: '1994-03-12', sex: 'F', age: 32, ...client };
  const expression = { patient, mode: 'enter' };
  const values = { ...Object.fromEntries(fields.map((field) => [field.id, ''])), encounterDate: recordDate, ...answers };
  for (const field of fields) {
    field.isHidden = Boolean(
      field.hide && evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, expression),
    );
    field.isRequired = field.required === true;
  }
  for (const field of fields) {
    if (!field.isHidden && field.type === 'obs' && values[field.id] !== '') ObsAdapter.transformFieldValue(field, values[field.id], { patient });
  }
  const errors = {};
  validateForm({
    formFields: fields, formFieldValidators: validators, patient, sessionMode: 'enter',
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: null, formFields: fields, visit: null, deletedFields: [] },
    recordDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  const flat = encounter.obs.flatMap((obs) => (obs.groupMembers ? obs.groupMembers.map((one) => ({ ...one, group: obs.concept })) : [obs]));
  return {
    errors,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: Object.fromEntries(flat.map((obs) => [obs.formFieldPath.replace('rfe-forms-', ''), [obs.concept, obs.value, obs.group ?? null]])),
  };
}

/** What the form fills in when it opens. */
async function filled(id, client) {
  const fields = questionsOf(DefaultFormSchemaTransformer.transform(JSON.parse(read(FORMS.death))));
  const field = fields.find((one) => one.id === id);
  const patient = { id: 'client-uuid', birthDate: '1994-03-12', ...client };
  const value = await evaluateAsyncExpression(
    field.questionOptions.calculate.calculateExpression, { value: field, type: 'field' }, fields, {}, { patient, mode: 'enter' },
  );
  // parseDate of the framework is a stub here and gives back the text.
  return value ? dayjs(value).format('YYYY-MM-DD') : null;
}

const day = (date) => new Date(`${date}T00:00:00`);
const died = { date_of_death: day('2026-12-29'), place_of_death: c('ciel.health-facility') };
const birth = {
  birth_outcome: c('ciel.liveborn'), birth_date: day('2026-12-20'), sex: c('ciel.1535'), place_of_birth: c('national.place-of-delivery-home'),
};
const describeForm = (file) => {
  const questions = questionsOf(JSON.parse(source(file)));
  return {
    ids: questions.map((one) => one.id),
    required: questions.filter((one) => one.required).map((one) => one.id),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(source(file)),
    choices: questions.filter((one) => one.questionOptions.answers).map((one) => one.id),
    answers: Object.fromEntries(questionsOf(JSON.parse(read(file))).filter((one) => one.questionOptions.answers)
      .map((one) => [one.questionOptions.concept, one.questionOptions.answers.map((answer) => answer.concept)])),
  };
};
const conceptAnswers = {};
for (const file of ['content-liberia-mch/configuration/backend_configuration/concepts/vital_records-mch.csv',
  'content-liberia-opd-ipd/configuration/backend_configuration/concepts/vital_records-opd-ipd.csv']) {
  for (const line of read(file).trim().split('\n').slice(1)) {
    const found = /,Question,Coded,([^,]+),/.exec(line);
    if (found) conceptAnswers[line.split(',')[0]] = found[1].split(';');
  }
}

process.stdout.write(JSON.stringify({
  ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
  forms: Object.fromEntries(Object.entries(FORMS).map(([name, file]) => [name, describeForm(file)])),
  conceptAnswers,
  blank: { late: run('late', {}), death: run('death', {}), delivery: run('delivery', {}) },
  late: run('late', { ...birth, head_circumference: 33.5, baby_name: 'Musu', father_name: 'Saye', gestational_age_at_birth: 38 }),
  lateFuture: run('late', { ...birth, birth_date: day('2999-01-01') }).errors,
  daysNotWeeks: run('late', { ...birth, gestational_age_at_birth: 266 }).errors,
  adult: run('death', { ...died, cause_a: 'A', interval_a: '2 hours', cause_b: 'B', time_of_death: new Date(2026, 11, 29, 14, 30) }),
  skippedLine: run('death', { ...died, cause_a: 'A', cause_c: 'C', interval_b: '1 day' }).errors,
  disease: run('death', { ...died, manner_of_death: c('death.manner-disease') }).visible,
  accident: run('death', { ...died, manner_of_death: c('death.manner-accident') }).visible,
  man: run('death', died, { sex: 'M' }).visible,
  pregnant: run('death', { ...died, pregnant: c('ciel.yes') }).visible,
  infant: run('death', died, { birthDate: '2026-02-01', age: 0 }).visible,
  noBirthDate: run('death', died, { birthDate: undefined }).visible,
  grams: run('death', { ...died, birth_weight: 900 }, { birthDate: '2026-12-20' }).errors,
  deathBeforeBirth: run('death', died, { birthDate: '2026-12-30' }).errors,
  deathOnDayOfBirth: run('death', died, { birthDate: '2026-12-29' }).errors,
  filled: {
    marked: await filled('date_of_death', { deceasedDateTime: '2026-12-29T14:30:00+00:00' }),
    notMarked: await filled('date_of_death', {}),
  },
}));
