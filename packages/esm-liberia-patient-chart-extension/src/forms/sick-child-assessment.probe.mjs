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

const FORM = `${backend}/ampathforms/sick_child_assessment_form.json`;
const raw = JSON.parse(read(FORM));
const all = (form) => form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const visitDate = new Date('2026-12-26T08:00:00');
const TWO_YEARS = '2024-12-01';

/** Opens the form (again, if there is a stored encounter), gives the answers, validates and builds what is saved. */
async function run(answers, { birthDate = TWO_YEARS, stored = null } = {}) {
  ObsAdapter.tearDown();
  const patient = { id: 'patient-uuid', sex: 'F', birthDate };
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

const sc = (name) => c(`sick-child.${name}`);
const [YES, NO, NONE] = [c('ciel.yes'), c('ciel.no'), c('ciel.1107')];
const complete = {
  danger_signs: [c('ciel.113054'), sc('vomits-everything')],
  danger_classification: [sc('class-very-severe-disease')],
  cough: YES,
  difficult_breathing: NO,
  cough_days: 3,
  respiratory_rate: 85,
  chest_indrawing: YES,
  stridor: NO,
  cough_classification: c('ciel.114100'),
  diarrhoea: YES,
  diarrhoea_days: 15,
  blood_in_stool: YES,
  dehydration_signs: [sc('sunken-eyes'), sc('drinks-eagerly')],
  skin_pinch: sc('skin-pinch-slow'),
  dehydration_classification: sc('class-some-dehydration'),
  diarrhoea_classification: [sc('class-persistent-diarrhoea'), c('ciel.152')],
  fever: YES,
  fever_days: 2,
  malariaRdt: c('ciel.703'),
  fever_classification: c('ciel.116128'),
  measles_classification: c('ciel.134561'),
  ear_signs: [c('ciel.873')],
  ear_days: 4,
  ear_classification: sc('class-acute-ear-infection'),
  oedema_grade: c('ciel.1498'),
  muac: 12.1,
  appetite_test: c('nutrition.appetite-good'),
  head_circumference: 47.5,
  nutrition_classification: c('ciel.162331'),
  anaemia_classification: sc('class-no-anaemia'),
  other_findings: 'Runny nose',
  treatment_given: [c('national.item-98764756'), sc('treatment-zinc')],
  treatment_details: 'ORS given in the clinic',
  deworming_medicine: c('ciel.70439'),
  deworming_date: new Date('2026-12-26T00:00:00'),
  advice: 'Give more fluids',
  followup_date: new Date('2026-12-28T00:00:00'),
  referral_needed: YES,
};

const blank = await run({});
const full = await run(complete);
const text = source(FORM);
const questions = all(JSON.parse(text));
const resolved = all(raw);
const rows = read(`${backend}/concepts/sick_child-opd-ipd.csv`)
  .trim()
  .split('\n')
  .slice(1)
  .map((line) => line.match(/("[^"]*"|[^,]*)(,|$)/g).map((cell) => cell.replace(/,$/, '')));
const visibleAt = async (birthDate, answers = {}) => (await run(answers, { birthDate })).visible;
const errorsOf = async (answers) => Object.keys((await run(answers)).errors);

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    blank,
    full,
    reopened: await run({}, { stored: store(full.encounter) }),
    // The visit date is 26 December 2026.
    ages: {
      oneMonth: await visibleAt('2026-10-27'),
      twoMonths: await visibleAt('2026-10-26'),
      fourYears: await visibleAt('2021-12-27'),
      fiveYears: await visibleAt('2021-12-26'),
      noBirthDate: await visibleAt(undefined),
      headAt24: await visibleAt('2024-11-27'),
      headAt25: await visibleAt('2024-11-26'),
    },
    infantSaved: (await run({ danger_signs: [c('ciel.113054')], treatment_details: 'Kept warm', referral_needed: YES }, { birthDate: '2026-12-01' })),
    // Classified, and then the date of birth is corrected.
    ageCorrected: await run({}, { stored: store(full.encounter), birthDate: '2021-01-01' }),
    onlyFollowUpAndReferral: await run({ followup_date: complete.followup_date, referral_needed: YES }),
    allNo: await run({ danger_signs: [NONE], cough: NO, difficult_breathing: NO, diarrhoea: NO, fever: NO, ear_signs: [NONE] }),
    coughOnlyNo: (await run({ cough: NO })).visible,
    noDiarrhoeaAfterAll: (await run({ diarrhoea: NO }, { stored: store(full.encounter) })).obs,
    errors: {
      noneAndSign: await errorsOf({ danger_signs: [NONE, sc('vomits-everything')], dehydration_signs: [NONE, sc('sunken-eyes')], ear_signs: [NONE, c('ciel.873')] }),
      halfDay: await errorsOf({ cough_days: 1.5, fever_days: -1, diarrhoea_days: 0 }),
      rate: await errorsOf({ respiratory_rate: 100 }),
      muac: await errorsOf({ muac: 121 }),
      head: await errorsOf({ head_circumference: 0 }),
      medicineOnly: await errorsOf({ deworming_medicine: c('ciel.70439') }),
      dateOnly: await errorsOf({ deworming_date: complete.deworming_date }),
      futureDeworming: await errorsOf({ deworming_medicine: c('ciel.70439'), deworming_date: new Date('2999-01-01T00:00:00') }),
      earlyFollowUp: await errorsOf({ followup_date: new Date('2026-12-25T00:00:00') }),
    },
    signAndNone: (await run({ danger_signs: [NONE, sc('vomits-everything')] })).visible,
    required: questions.filter((q) => q.required).map((q) => q.id),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    warnings: text.includes('warnsWhenExpression'),
    hides: Object.fromEntries(questions.filter((q) => q.hide).map((q) => [q.id, q.hide.hideWhenExpression])),
    // Every text the user reads.
    wording: questions
      .flatMap((q) => [q.label, q.questionInfo, ...(q.value ?? []), ...(q.questionOptions.answers ?? []).map((a) => a.label)])
      .filter(Boolean),
    notes: Object.fromEntries(questions.filter((q) => q.type === 'markdown').map((q) => [q.id, q.value.join(' ')])),
    concepts: questions.map((q) => q.questionOptions.concept).filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    labels: Object.fromEntries(
      questions.filter((q) => q.questionOptions.answers).map((q) => [q.id, q.questionOptions.answers.map((a) => a.label)]),
    ),
    answers: Object.fromEntries(
      resolved.filter((q) => q.questionOptions.answers).map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(rows.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    dataTypes: Object.fromEntries(rows.map((row) => [row[0], row[6]])),
    renderings: resolved.filter((q) => q.type === 'obs').map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
    form: { name: raw.name, encounter: raw.encounter },
    encounterTypes: read(`${backend}/encountertypes/encountertypes-sick_child-opd-ipd.csv`).trim().split('\n').slice(1).map((line) => line.split(',')[2]),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
  }),
);
