import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const national = 'content-liberia-national/configuration';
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
const source = (path) => readFileSync(join(packages, national, path), 'utf8');
const read = (path) =>
  source(path).replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
    return vars.get(name);
  });
const csv = (path) =>
  read(`backend_configuration/${path}`)
    .trim()
    .split('\n')
    .slice(1)
    .map((line) => line.match(/("[^"]*"|[^,]*)(,|$)/g).map((cell) => cell.replace(/,$/, '')));
const c = (name) => vars.get(`var.concept.${name}.uuid`);

const FORM = 'backend_configuration/ampathforms/referral-national.json';
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const patient = { id: 'patient-uuid', birthDate: '1998-05-01', sex: 'F', age: 28 };
const referredOn = new Date('2026-12-01T09:30:00');

/** Fills in the form, new or reopened, then validates it and builds the encounter to be saved. */
async function run(answers, stored = null, provider = 'referrer-uuid') {
  const raw = JSON.parse(read(FORM));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const values = { ...Object.fromEntries(fields.map((field) => [field.id, ''])), encounterDate: referredOn };
  if (stored) {
    for (const field of fields.filter((f) => f.type === 'obs')) {
      values[field.id] = await ObsAdapter.getInitialValue(field, stored, { patient });
    }
  }
  const opened = { ...values };
  Object.assign(values, answers);
  for (const field of fields) {
    field.isRequired = field.required === true;
    if (field.type === 'obs' && field.id in answers) ObsAdapter.transformFieldValue(field, values[field.id], { patient });
  }
  const errors = {};
  validateForm({
    formFields: fields,
    formFieldValidators: validators,
    patient,
    sessionMode: stored ? 'edit' : 'enter',
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    {
      patient,
      formJson: { uuid: raw.uuid, encounterType: raw.encounter },
      domainObjectValue: stored,
      formFields: fields,
      visit: null,
      deletedFields: [],
    },
    referredOn, 'role-uuid', provider, 'location-uuid',
  );
  return {
    errors,
    opened,
    questions: fields.map((field) => field.id),
    encounter,
    obs: encounter.obs.map((obs) => [obs.formFieldPath?.replace('rfe-forms-', ''), obs.concept, obs.value]),
  };
}

/** The same encounter as the server returns it. */
const saved = (encounter) => ({
  ...encounter,
  uuid: 'referral-encounter-uuid',
  encounterProviders: [{ provider: { uuid: 'referrer-uuid' }, encounterRole: 'role-uuid' }],
  obs: encounter.obs.map((obs, i) => ({
    ...obs,
    uuid: `obs-${i}`,
    concept: { uuid: obs.concept },
    value: /^[0-9a-f]{8}-|^\d+A+$/.test(obs.value) ? { uuid: obs.value } : obs.value,
  })),
});

const day = (date) => new Date(`${date}T00:00:00`);
const minimum = {
  urgency: c('ciel.queue-emergency'),
  direction: c('national.referral-direction-up'),
  receiving_facility: 'Example Hospital',
  referral_reason: 'Needs a caesarean section',
};
const complete = {
  ...minimum,
  contact_person: 'Duty midwife',
  contact_phone: '0000000000',
  clinical_summary: 'Labour not progressing',
  treatment_given: 'IV fluids',
  transport: c('national.referral-transport-ambulance'),
};
const arrival = { referral_accepted: c('ciel.yes'), arrival_date: day('2026-12-01'), receiver_name: 'Example Receiver' };
const closing = { services_provided: 'Caesarean section', referral_outcome: 'Back for PNC', closed_date: day('2026-12-05') };

const sent = await run(complete);
const arrived = await run(arrival, saved(sent.encounter), 'colleague-uuid');

const text = source(FORM);
const raw = JSON.parse(text);
const questions = raw.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const resolved = JSON.parse(read(FORM)).pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const concepts = csv('concepts/referral-national.csv');

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    blank: await run({}),
    minimum: await run(minimum),
    sent,
    arrived,
    closedLater: await run({ ...arrival, ...closing }, saved(sent.encounter), 'colleague-uuid'),
    // The client never went. There is no arrival date, and the referral can still be closed.
    neverWent: await run({ referral_outcome: 'Client did not go', closed_date: day('2026-12-20') }, saved(sent.encounter)),
    errors: Object.fromEntries(
      await Promise.all(
        Object.entries({
          futureArrival: { arrival_date: day('2999-01-01') },
          earlyArrival: { arrival_date: day('2026-11-30') },
          earlyClosing: { referral_outcome: 'Seen', closed_date: day('2026-11-30') },
          closedBeforeArrival: { arrival_date: day('2026-12-05'), referral_outcome: 'Seen', closed_date: day('2026-12-04') },
          closedWithoutOutcome: { closed_date: day('2026-12-05') },
          outcomeWithoutDate: { referral_outcome: 'Seen' },
          refusedButArrived: { referral_accepted: c('ciel.no'), arrival_date: day('2026-12-01') },
        }).map(async ([name, answers]) => [name, (await run({ ...minimum, ...answers })).errors]),
      ),
    ),
    // Every concept in the source must be a variable, never a UUID.
    rawConcepts: questions
      .flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)])
      .filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    // Every rule and every text the user reads.
    rules: questions
      .flatMap((q) => [
        ...(q.validators ?? []).flatMap((rule) => Object.entries(rule).filter(([key]) => key !== 'type').map(([, value]) => value)),
        q.label ?? '',
        q.questionInfo ?? '',
        ...(q.value ?? []),
      ])
      .map(String),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    warnings: text.includes('warnsWhenExpression'),
    form: { name: raw.name, encounter: raw.encounter },
    answers: Object.fromEntries(
      resolved
        .filter((q) => q.questionOptions.answers)
        .map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    ),
    conceptAnswers: Object.fromEntries(concepts.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    dataTypes: Object.fromEntries(concepts.map((row) => [row[0], row[6]])),
    renderings: resolved
      .filter((q) => q.type === 'obs')
      .map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
    encounterTypes: csv('encountertypes/encountertypes-referral-national.csv').map((row) => row[2]),
    menu: JSON.parse(source('frontend_configuration/config-national.json')),
  }),
);
