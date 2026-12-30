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

const FORM = `${backend}/ampathforms/srh_visit_form.json`;
const raw = JSON.parse(read(FORM));
const all = (form) => form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const visitDate = new Date('2026-12-26T08:00:00');

/** Opens the form (again, if there is a stored encounter), gives the answers, validates and builds what is saved. */
async function run(answers, { sex = 'F', stored = null } = {}) {
  ObsAdapter.tearDown();
  const patient = { id: 'patient-uuid', sex, birthDate: '2009-05-01' };
  const fields = all(DefaultFormSchemaTransformer.transform(structuredClone(raw)));
  const values = { encounterDate: visitDate };
  for (const field of fields.filter((f) => f.type === 'obs')) {
    const empty = field.questionOptions.rendering === 'checkbox' ? [] : '';
    const value = stored ? await ObsAdapter.getInitialValue(field, stored, { domainObjectValue: stored }) : empty;
    values[field.id] = value === '' ? empty : value;
  }
  const mode = stored ? 'edit' : 'enter';
  Object.assign(values, answers);
  // The engine logs a rule that fails and then shows the question, so a broken rule must fail here.
  const failures = [];
  const { error } = console;
  console.error = (...message) => failures.push(message.join(' '));
  for (const field of fields) {
    field.isRequired = field.required === true;
    field.isHidden = Boolean(
      field.hide &&
        evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, { patient, mode }),
    );
  }
  console.error = error;
  if (failures.length) throw new Error(failures.join('\n'));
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
    visitDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    errors,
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
  encounterProviders: [{ provider: { uuid: 'provider-uuid' } }],
  obs: encounter.obs.map((obs) => ({
    ...obs,
    uuid: obs.formFieldPath.replace('rfe-forms-', 'stored-'),
    concept: { uuid: obs.concept },
    value: /^[0-9a-f-]{36}$|A{10}$/.test(obs.value) ? { uuid: obs.value } : obs.value,
  })),
});

const s = (name) => c(`srh.${name}`);
const [YES, NO, NONE, OTHER, DECLINED] = ['ciel.yes', 'ciel.no', 'ciel.1107', 'ciel.5622', 'ciel.167156'].map(c);
const LOWER_PAIN = c('ciel.157544');
const day = (date) => new Date(`${date}T00:00:00`);
const complete = {
  pregnant: NO,
  symptoms: [c('ciel.123396'), LOWER_PAIN, OTHER],
  other_symptom: 'Written by the provider',
  symptom_days: 4,
  syndrome: [s('vaginal-discharge-syndrome'), OTHER],
  other_syndrome: 'Written by the provider',
  tests: [c('ciel.165303'), DECLINED],
  treatment_given: YES,
  treatment_details: 'As written by the provider',
  condoms_given: 0,
  partner_offered: YES,
  partner_response: s('partner-accepted'),
  partner_method: s('method-client'),
  partner_done: NO,
  adolescent_counselling: YES,
  adolescent_topics: 'As written by the provider',
  follow_up_date: day('2027-01-02'),
};
const full = await run(complete);
const text = source(FORM);
const questions = all(JSON.parse(text));
const resolved = all(raw);
const table = (path) =>
  read(`${backend}/${path}`)
    .trim()
    .split('\n')
    .slice(1)
    .map((line) => line.match(/("[^"]*"|[^,]*)(,|$)/g).map((cell) => cell.replace(/,$/, '')));
const rows = table('concepts/srh-opd-ipd.csv');
const visible = async (answers, options) => (await run(answers, options)).visible;
const errorsOf = async (answers) => Object.keys((await run(answers)).errors);
const configs = readdirSync(packages)
  .filter((pkg) => pkg.startsWith('content-') && pkg !== 'content-demo')
  .flatMap((pkg) => {
    const folder = `${pkg}/configuration/frontend_configuration`;
    return readdirSync(join(packages, folder)).filter((file) => file.endsWith('.json')).map((file) => source(`${folder}/${file}`));
  });

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    blank: await run({}),
    full,
    reopened: await run({}, { stored: store(full.encounter) }),
    male: {
      blank: await visible({}, { sex: 'M' }),
      saved: await run({ symptoms: [c('ciel.123529')], syndrome: [s('urethral-discharge-syndrome')] }, { sex: 'M' }),
      // The recorded sex is corrected after the visit was saved.
      corrected: await run({}, { sex: 'M', stored: store(full.encounter) }),
    },
    unknownSex: await visible({}, { sex: undefined }),
    pregnant: await visible({ pregnant: YES }),
    notPregnant: await visible({ pregnant: NO }),
    noSymptoms: await visible({ symptoms: [NONE] }),
    notDisclosed: await run({ symptoms: [s('not-disclosed')] }),
    painSymptom: await visible({ symptoms: [LOWER_PAIN] }),
    painSyndrome: await visible({ syndrome: [LOWER_PAIN] }),
    notOffered: await visible({ partner_offered: NO }),
    offered: await visible({ partner_offered: YES }),
    accepted: await visible({ partner_offered: YES, partner_response: s('partner-accepted') }),
    notWanted: await visible({ partner_offered: YES, partner_response: DECLINED }),
    withdrawn: (await run({ partner_response: DECLINED }, { stored: store(full.encounter) })).obs,
    doneAtLaterVisit: await run({ partner_done: YES }),
    errors: {
      symptomsNone: await errorsOf({ symptoms: [NONE, LOWER_PAIN] }),
      symptomsNotDisclosed: await errorsOf({ symptoms: [s('not-disclosed'), LOWER_PAIN] }),
      syndromeNone: await errorsOf({ syndrome: [NONE, LOWER_PAIN] }),
      testsNone: await errorsOf({ tests: [NONE, c('ciel.1040')] }),
      otherWithoutText: await errorsOf({ symptoms: [OTHER], syndrome: [OTHER] }),
      numbers: await errorsOf({ symptom_days: 1.5, condoms_given: -1 }),
      earlyFollowUp: await errorsOf({ follow_up_date: day('2026-12-25') }),
      sameDayFollowUp: await errorsOf({ follow_up_date: day('2026-12-26') }),
    },
    required: questions.filter((q) => q.required).map((q) => q.id),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    warnings: text.includes('warnsWhenExpression'),
    // Every text the user reads.
    wording: questions
      .flatMap((q) => [q.label, q.questionInfo, ...(q.value ?? []), ...(q.questionOptions.answers ?? []).map((a) => a.label)])
      .filter(Boolean),
    notes: Object.fromEntries(questions.filter((q) => q.type === 'markdown').map((q) => [q.id, q.value.join(' ')])),
    concepts: questions.flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)]).filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    answers: Object.fromEntries(
      resolved.filter((q) => q.questionOptions.answers).map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(rows.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    dataTypes: Object.fromEntries(rows.map((row) => [row[0], row[6]])),
    classes: [...new Set(rows.map((row) => row[5]))],
    renderings: resolved.filter((q) => q.type === 'obs').map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
    form: { name: raw.name, encounter: raw.encounter },
    encounterTypes: table('encountertypes/encountertypes-srh-opd-ipd.csv').map(([uuid, , name, , view, edit]) => [uuid, name, view, edit]),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
    configs,
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]*)/,
    )[1],
  }),
);
