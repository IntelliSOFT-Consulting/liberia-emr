import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const backend = 'content-liberia-national/configuration/backend_configuration';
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

const FORM = `${backend}/ampathforms/private_consultation-national.json`;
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

const g = (name) => c(`gbv.${name}`);
const [YES, NO, OTHER] = ['ciel.yes', 'ciel.no', 'ciel.5622'].map(c);
const at = (time) => new Date(time);
const consents = ['consent_examination', 'consent_genital', 'consent_evidence', 'consent_photo', 'consent_sharing', 'consent_referral'];
const care = ['care_hiv_test', 'care_pep', 'care_pregnancy_test', 'care_ec', 'care_sti', 'care_tetanus', 'care_hepatitis_b', 'care_counselling'];
const referrals = ['referral_health', 'referral_psychosocial', 'referral_legal', 'referral_police', 'referral_shelter'];
const injuries = ['injuries_head', 'injuries_trunk', 'injuries_abdomen', 'injuries_arms', 'injuries_legs', 'injuries_genital'];
const each = (ids, value) => Object.fromEntries(ids.map((id) => [id, value]));
const complete = {
  visit_kind: g('visit-first'),
  ...each(consents, YES),
  sharing_details: 'As agreed with the client',
  violence_type: [g('type-sexual'), g('type-physical')],
  event_datetime: at('2026-12-25T21:30:00'),
  event_time_known: g('time-estimate'),
  relationship: [g('relationship-acquaintance')],
  ...each(injuries, 'As seen by the provider'),
  ...each(care, g('care-given')),
  hiv_test_result: c('ciel.664'),
  care_notes: 'As written by the provider',
  safety_plan: g('plan-made'),
  ...each(referrals, g('referral-agreed')),
  referral_police: g('referral-declined'),
  safe_contact: [g('contact-call')],
  safe_contact_details: 'As agreed with the client',
  follow_up_date: at('2027-01-09T00:00:00'),
};
const everythingDeclined = {
  ...each(consents.filter((id) => id !== 'consent_genital'), NO),
  violence_type: [g('not-disclosed')],
  relationship: [g('not-disclosed')],
  ...each(care, g('care-declined')),
  safety_plan: g('plan-declined'),
  safe_contact: [g('contact-none')],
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
const rows = table('concepts/gbv-national.csv');
const visible = async (answers, options) => (await run(answers, options)).visible;
const errorsOf = async (answers) => Object.keys((await run(answers)).errors);
const configs = readdirSync(packages)
  .filter((pkg) => pkg.startsWith('content-') && pkg !== 'content-demo')
  .flatMap((pkg) => {
    const folder = `${pkg}/configuration/frontend_configuration`;
    return readdirSync(join(packages, folder)).filter((file) => file.endsWith('.json')).map((file) => source(`${folder}/${file}`));
  });
const metadata = (folder) =>
  readdirSync(packages)
    .filter((pkg) => pkg.startsWith('content-') && pkg !== 'content-demo')
    .flatMap((pkg) => {
      const path = `${pkg}/configuration/backend_configuration/${folder}`;
      try {
        return readdirSync(join(packages, path)).filter((file) => /\.(csv|xml|json)$/.test(file)).map((file) => source(`${path}/${file}`));
      } catch {
        return [];
      }
    });

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    groups: { consents, care, referrals, injuries },
    blank: await run({}),
    full,
    reopened: await run({}, { stored: store(full.encounter) }),
    declined: await run(everythingDeclined),
    declinedLater: await run({ consent_examination: NO, consent_referral: NO, consent_sharing: NO }, { stored: store(full.encounter) }),
    examined: await visible({ consent_examination: YES }),
    examinedFully: await visible({ consent_examination: YES, consent_genital: YES }),
    male: await visible({}, { sex: 'M' }),
    maleCorrected: await run({}, { sex: 'M', stored: store(full.encounter) }),
    sexual: await visible({ violence_type: [g('type-sexual'), g('type-economic')] }),
    notSexual: await visible({ violence_type: [g('type-economic')] }),
    tested: await visible({ care_hiv_test: g('care-given') }),
    testCorrected: await run({ care_hiv_test: g('care-accepted') }, { stored: store(full.encounter) }),
    testDeclined: await visible({ care_hiv_test: g('care-declined') }),
    errors: {
      typeAlone: await errorsOf({ violence_type: [g('not-disclosed'), OTHER] }),
      relationshipAlone: await errorsOf({ relationship: [g('not-disclosed'), OTHER] }),
      contactAlone: await errorsOf({ safe_contact: [g('contact-none'), g('contact-call')] }),
      eventAfterVisit: await errorsOf({ event_datetime: at('2026-12-26T08:30:00') }),
      eventSameMorning: await errorsOf({ event_datetime: at('2026-12-26T07:30:00') }),
      timeNotKnown: await errorsOf({ event_datetime: at('2026-12-20T07:30:00'), event_time_known: g('time-not-known') }),
      earlyFollowUp: await errorsOf({ follow_up_date: at('2026-12-25T00:00:00') }),
      sameDayFollowUp: await errorsOf({ follow_up_date: at('2026-12-26T00:00:00') }),
    },
    required: questions.filter((q) => q.required).map((q) => q.id),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    wording: questions
      .flatMap((q) => [q.label, q.questionInfo, ...(q.value ?? []), ...(q.questionOptions.answers ?? []).map((a) => a.label)])
      .filter(Boolean),
    notes: Object.fromEntries(questions.filter((q) => q.type === 'markdown').map((q) => [q.id, q.value.join(' ')])),
    concepts: questions.flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)]).filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    answers: Object.fromEntries(
      resolved.filter((q) => q.questionOptions.answers).map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(
      [...rows, ...table('concepts/hiv-national.csv').filter((row) => row[0] === c('hiv.test-result'))].filter((row) => row[7]).map((row) => [row[0], row[7].split(';')]),
    ),
    dataTypes: Object.fromEntries(rows.map((row) => [row[0], row[6]])),
    renderings: resolved.filter((q) => q.type === 'obs').map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
    form: { name: raw.name, encounter: raw.encounter, description: raw.description },
    encounterTypes: table('encountertypes/encountertypes-private-consultation-national.csv').map(([uuid, , name, description, view, edit]) => [uuid, name, description, view, edit]),
    menu: JSON.parse(source('content-liberia-national/configuration/frontend_configuration/config-national.json')),
    configs,
    // What other staff see: visit types, services, queues, flags, programmes, and the settings of the audit log and the reminders.
    elsewhere: ['visittypes', 'appointmentservicedefinitions', 'appointmentservicetypes', 'queues', 'patientflags', 'programs', 'billableservices'].flatMap(metadata),
    sensitive: source(`${backend}/globalproperties/gp-sensitive-values.xml`),
    roles: metadata('roles').flatMap((file) => file.split('\n')).filter((line) => line.includes('Manage Private Consultation')).map((line) => line.split(',')[2]),
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]*)/,
    )[1],
  }),
);
