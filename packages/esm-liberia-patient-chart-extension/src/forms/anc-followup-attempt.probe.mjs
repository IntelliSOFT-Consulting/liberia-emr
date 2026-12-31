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
    .map((line) => line.match(/("[^"]*"|[^,]*)(,|$)/g).map((cell) => cell.replace(/,$/, '')));
const v = (name) => vars.get(`var.${name}.uuid`);
const c = (name) => v(`concept.${name}`);

const FORM = `${backend}/ampathforms/anc_followup_attempt-mch.json`;
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const attemptDate = new Date('2026-12-28T08:00:00.000Z');
const patient = { id: 'patient-uuid', birthDate: '1995-05-01', sex: 'F', age: 31 };

/** Opens a form, new or saved, with the answers given, then validates it and builds the encounter to be saved. */
async function run(answers, stored = null) {
  const raw = JSON.parse(read(FORM));
  const schema = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = schema.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const expression = { patient, mode: stored ? 'edit' : 'enter' };
  const blank = fields.map((field) => [field.id, field.questionOptions.rendering === 'checkbox' ? [] : '']);
  const values = { ...Object.fromEntries(blank), encounterDate: attemptDate };
  if (stored) {
    for (const field of fields.filter((f) => f.type === 'obs')) {
      values[field.id] = (await ObsAdapter.getInitialValue(field, stored, { patient })) ?? values[field.id];
    }
  }
  Object.assign(values, answers);
  for (const field of fields) {
    field.isHidden = Boolean(
      field.hide && evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, expression),
    );
    field.isRequired =
      typeof field.required === 'object' ? evalConditionalRequired(field, fields, values) : field.required === true;
    const value = values[field.id];
    if (!field.isHidden && field.type === 'obs' && field.id in answers && value !== '' && value.length !== 0) {
      ObsAdapter.transformFieldValue(field, value, { patient });
    }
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
    { patient, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: stored, formFields: fields, visit: null, deletedFields: [] },
    attemptDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    errors,
    encounter,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: encounter.obs.map((obs) => [obs.formFieldPath?.replace('rfe-forms-', ''), obs.concept, obs.value]),
  };
}

/** The same encounter as the server returns it. */
const saved = (encounter) => ({
  ...encounter,
  uuid: 'encounter-uuid',
  encounterProviders: [{ provider: { uuid: 'provider-uuid' }, encounterRole: 'role-uuid' }],
  obs: encounter.obs.map((obs) => ({
    ...obs,
    uuid: `obs-${obs.formFieldPath}`,
    concept: { uuid: obs.concept },
    value: /^[0-9a-f]{8}-|^\d+A+$/.test(obs.value) ? { uuid: obs.value } : obs.value,
  })),
});

const phone = { method: c('mch.followup-method-phone') };
const reached = { ...phone, reached: c('ciel.yes') };
const missed = { ...phone, reached: c('ciel.no') };
const result = (name) => ({ result: c(name) });
const day = (date) => new Date(`${date}T00:00:00`);
const rebooked = { ...reached, will_return: c('ciel.yes'), ...result('mch.followup-result-rebooked'), new_date: day('2027-01-04') };
const handedOver = { ...missed, ...result('mch.followup-result-handed-over'), chw_name: 'Example CHW', note: 'No answer' };
const booked = await run(rebooked);

const text = source(FORM);
const raw = JSON.parse(text);
const questionsOf = (form) => form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const questions = questionsOf(raw);
const resolved = questionsOf(JSON.parse(read(FORM)));
const concepts = csv('concepts/concepts-missed-anc-mch.csv');
const cases = {
  blank: {},
  handedOver,
  tryAgain: { ...missed, ...result('mch.followup-result-try-again') },
  notSure: { ...reached, will_return: c('ciel.unknown'), ...result('mch.followup-result-handed-over') },
  transferred: { ...reached, ...result('mch.anc-transferred-out') },
  lost: { ...missed, ...result('national.lost-to-follow-up') },
  delivered: { ...reached, ...result('mch.followup-result-delivered') },
  loss: { ...reached, ...result('mch.followup-result-pregnancy-loss') },
  died: { ...missed, ...result('ciel.deceased') },
  homeVisit: { ...missed, method: c('mch.followup-method-home-visit'), ...result('mch.followup-result-try-again') },
  rebookedWithoutDate: { ...rebooked, new_date: '' },
  rebookedBeforeAttempt: { ...rebooked, new_date: day('2026-12-27') },
  rebookedOnTheDay: { ...rebooked, new_date: day('2026-12-28') },
  rebookedNotReached: { ...rebooked, reached: c('ciel.no'), will_return: '' },
  rebookedRefused: { ...rebooked, will_return: c('ciel.no') },
  rebookedNotSure: { ...rebooked, will_return: c('ciel.unknown') },
  lostButReached: { ...reached, ...result('national.lost-to-follow-up') },
};

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    runs: Object.fromEntries(await Promise.all(Object.entries(cases).map(async ([name, answers]) => [name, await run(answers)]))),
    booked,
    // The result is corrected later: the date that was agreed must go.
    corrected: await run({ ...result('mch.followup-result-try-again'), will_return: c('ciel.no') }, saved(booked.encounter)),
    // Every concept in the source must be a variable, never a UUID.
    rawConcepts: questions
      .flatMap((q) => [q.questionOptions.concept, ...(q.questionOptions.answers ?? []).map((a) => a.concept)])
      .filter(Boolean),
    hardCodedUuid: /[0-9a-f]{8}-[0-9a-f]{4}-|\d+A{20,}/i.test(text),
    // Every rule and every text the user reads.
    rules: questions
      .flatMap((q) => [
        ...(q.validators ?? []).flatMap((rule) => Object.entries(rule).filter(([key]) => key !== 'type').map(([, value]) => value)),
        q.hide?.hideWhenExpression ?? '',
        q.label ?? '',
        q.questionInfo ?? '',
        ...(q.value ?? []),
      ])
      .map((rule) => String(rule).replace(/\$\{[^}]+\}/g, '')),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    form: { name: raw.name, version: raw.version, encounter: raw.encounter },
    answers: resolved
      .filter((q) => q.questionOptions.answers)
      .map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    conceptAnswers: Object.fromEntries(concepts.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    dataTypes: Object.fromEntries(concepts.map((row) => [row[0], row[6]])),
    renderings: resolved.filter((q) => q.type === 'obs').map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
    encounterType: csv('encountertypes/encountertypes-anc-followup-attempt-mch.csv')[0],
    managesAnc: v('privilege.manage-anc'),
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]+)</,
    )[1],
    menu: source('content-liberia-national/configuration/frontend_configuration/config-national.json'),
  }),
);
