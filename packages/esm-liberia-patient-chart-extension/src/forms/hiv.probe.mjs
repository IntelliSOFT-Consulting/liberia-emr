import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const national = 'content-liberia-national/configuration';
const backend = `${national}/backend_configuration`;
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

const FORMS = {
  testing: `${backend}/ampathforms/hiv_testing-national.json`,
  care: `${backend}/ampathforms/hiv_care_visit-national.json`,
};
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const visitDate = new Date('2026-12-28T08:00:00.000Z');
const patient = { id: 'patient-uuid', birthDate: '1995-05-01', sex: 'M', age: 31 };

/** Opens a form, new or saved, with the answers given, then validates it and builds the encounter to be saved. */
async function run(form, answers, stored = null) {
  const raw = JSON.parse(read(FORMS[form]));
  const schema = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = schema.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const expression = { patient, mode: stored ? 'edit' : 'enter' };
  const blank = fields.map((field) => [field.id, field.questionOptions.rendering === 'checkbox' ? [] : '']);
  const values = { ...Object.fromEntries(blank), encounterDate: visitDate };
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
    visitDate, 'role-uuid', 'provider-uuid', 'location-uuid',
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

const yes = { consent: c('ciel.yes') };
const tested = { ...yes, test_reason: c('hiv.test-reason-client') };
const positive = { ...tested, test_result: c('ciel.703') };
const day = (date) => new Date(`${date}T00:00:00`);
const active = { follow_up_status: c('hiv.status-active') };
const care = {
  ...active,
  enrolment_date: day('2026-12-28'),
  who_stage: c('hiv.who-stage-2'),
  art_regimen: 'As written by the provider',
  art_line: c('hiv.art-line-1'),
  art_start_date: day('2026-12-28'),
  adherence: c('hiv.adherence-good'),
  viral_load: 250000,
  viral_load_date: day('2026-12-20'),
  preventive_therapy: [c('ciel.drug.co-trimoxazole'), c('hiv.tb-preventive-treatment')],
  next_visit_date: day('2027-01-28'),
};
const undetected = [c('ciel.1306')];

const linked = await run('testing', { ...positive, linkage: c('hiv.linkage-here') });
const describeForm = (path) => {
  const text = source(path);
  const raw = JSON.parse(text);
  const questions = raw.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const resolved = JSON.parse(read(path)).pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  return {
    name: raw.name,
    encounter: raw.encounter,
    uuid: raw.uuid,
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
        q.required?.message ?? '',
      ])
      .map((rule) => String(rule).replace(/\$\{[^}]+\}/g, '')),
    limits: questions
      .filter((q) => q.questionOptions.rendering === 'number')
      .map((q) => [q.id, q.questionOptions.min, q.questionOptions.max ?? null]),
    calculated: questions.filter((q) => q.questionOptions.calculate).map((q) => q.id),
    warnings: text.includes('warnsWhenExpression'),
    answers: resolved
      .filter((q) => q.questionOptions.answers)
      .map((q) => [q.questionOptions.concept, q.questionOptions.answers.map((a) => a.concept)]),
    renderings: resolved.filter((q) => q.type === 'obs').map((q) => [q.questionOptions.concept, q.questionOptions.rendering]),
  };
};
const concepts = csv('concepts/hiv-national.csv');
const results = async (form, cases) =>
  Object.fromEntries(await Promise.all(Object.entries(cases).map(async ([name, answers]) => [name, await run(form, answers)])));

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    testing: await results('testing', {
      blank: {},
      declined: { consent: c('ciel.no') },
      // Answers left over from before consent was changed to No.
      declinedAfterAnswers: { ...positive, linkage: c('hiv.linkage-here'), consent: c('ciel.no') },
      consented: yes,
      pending: tested,
      negative: { ...tested, test_result: c('ciel.664') },
      inconclusive: { ...tested, test_result: c('ciel.1138') },
      positive,
    }),
    linked,
    // Opened while its answers are hidden (ADR 0016), and saved with nothing changed.
    openedHidden: await run('testing', {}, {
      ...saved(linked.encounter),
      obs: saved(linked.encounter).obs.map((obs) => ({ ...obs, value: { uuid: 'hidden-sensitive-value', display: 'Hidden: sensitive' } })),
    }),
    withdrawn: await run('testing', { consent: c('ciel.no') }, saved(linked.encounter)),
    care: await results('care', {
      blank: {},
      minimum: active,
      complete: care,
      undetected: { ...active, viral_load_undetected: undetected, viral_load_date: day('2026-12-20') },
      zero: { ...active, viral_load: 0, viral_load_date: day('2026-12-20') },
      bothLoads: { ...care, viral_load_undetected: undetected },
      loadWithoutDate: { ...active, viral_load: 40 },
      undetectedWithoutDate: { ...active, viral_load_undetected: undetected },
      dateWithoutLoad: { ...active, viral_load_date: day('2026-12-20') },
      noneAndOther: { ...active, preventive_therapy: [c('ciel.1107'), c('ciel.drug.co-trimoxazole')] },
      none: { ...active, preventive_therapy: [c('ciel.1107')] },
      lateEnrolment: { ...active, enrolment_date: day('2026-12-29') },
      futureStart: { ...active, art_start_date: day('2999-01-01') },
      pastNextVisit: { ...active, next_visit_date: day('2026-12-01') },
      died: { follow_up_status: c('ciel.deceased') },
    }),
    forms: Object.fromEntries(Object.entries(FORMS).map(([name, path]) => [name, describeForm(path)])),
    conceptAnswers: Object.fromEntries(concepts.filter((row) => row[7]).map((row) => [row[0], row[7].split(';')])),
    dataTypes: Object.fromEntries(concepts.map((row) => [row[0], row[6]])),
    classes: [...new Set(concepts.map((row) => row[5]))],
    encounterTypes: csv('encountertypes/encountertypes-hiv-national.csv').map(([uuid, , name, , view, edit]) => [uuid, name, view, edit]),
    programs: readdirSync(join(packages, backend, 'programs')).flatMap((file) => source(`${backend}/programs/${file}`)),
    menu: JSON.parse(source(`${national}/frontend_configuration/config-national.json`)),
    // Every frontend configuration a production build loads, to see where these records could be shown.
    configs: readdirSync(packages)
      .filter((pkg) => pkg.startsWith('content-') && pkg !== 'content-demo')
      .flatMap((pkg) => {
        const folder = join(packages, pkg, 'configuration/frontend_configuration');
        return readdirSync(folder).filter((file) => file.endsWith('.json')).map((file) => source(`${pkg}/configuration/frontend_configuration/${file}`));
      }),
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]*)/,
    )[1],
  }),
);
