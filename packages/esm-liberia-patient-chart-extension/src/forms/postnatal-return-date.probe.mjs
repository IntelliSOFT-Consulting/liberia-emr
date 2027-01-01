import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const packages = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../content-packages');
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
const read = (path) =>
  readFileSync(join(packages, path), 'utf8').replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
    return vars.get(name);
  });
const c = (name) => vars.get(`var.concept.${name}.uuid`);
const form = (name) =>
  JSON.parse(read(`content-liberia-mch/configuration/backend_configuration/ampathforms/${name}.json`));
const questionsOf = (json) => json.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const raw = { mother: form('pnc-visit'), newborn: form('newborn-pnc'), antenatal: form('anc-followup') };

const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const visitDate = new Date(2026, 11, 28, 9);
const day = (year, month, date) => new Date(year, month - 1, date);

/** Fills a form, validates it and builds what is saved. With `saved`, the form is opened again with that date. */
async function run(name, answers, saved) {
  ObsAdapter.tearDown();
  const fields = questionsOf(DefaultFormSchemaTransformer.transform(structuredClone(raw[name])));
  const patient = { id: 'patient-uuid', birthDate: '2026-12-20', sex: 'F', age: 0 };
  const mode = saved ? 'edit' : 'enter';
  const blank = (field) => (field.questionOptions.rendering.startsWith('checkbox') ? [] : null);
  const values = { ...Object.fromEntries(fields.map((field) => [field.id, blank(field)])), encounterDate: visitDate };
  const date = fields.find((field) => field.id === 'returnDate');
  if (saved) {
    const obs = { uuid: 'saved-obs', concept: { uuid: date.questionOptions.concept }, formFieldPath: 'rfe-forms-returnDate', value: saved };
    values.returnDate = await ObsAdapter.getInitialValue(date, { obs: [obs] }, {});
  }
  Object.assign(values, answers);
  for (const field of fields) {
    field.isHidden = Boolean(
      field.hide && evaluateExpression(field.hide.hideWhenExpression, { value: field, type: 'field' }, fields, values, { patient, mode }),
    );
    field.isRequired = field.required === true;
  }
  for (const id of Object.keys(answers)) {
    ObsAdapter.transformFieldValue(fields.find((field) => field.id === id), answers[id], { patient });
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
    { patient, formJson: { uuid: raw[name].uuid, encounterType: raw[name].encounter }, domainObjectValue: null, formFields: fields, visit: null, deletedFields: [] },
    visitDate, 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return { errors, obs: encounter.obs.filter((obs) => obs.uuid === 'saved-obs' || obs.formFieldPath === 'rfe-forms-returnDate') };
}

const required = {
  mother: {},
  newborn: {
    newbornPostnatalContact: c('mch.pnc-2-received-within-7-days'),
    currentWeight: 3.1,
    temperature: 36.8,
    newbornPostnatalComplications: [c('ciel.1107')],
  },
};
const SAVED = '2027-01-04T00:00:00.000+0000';
const runs = {};
for (const [name, base] of Object.entries(required)) {
  runs[name] = {
    blank: await run(name, base),
    dated: await run(name, { ...base, returnDate: day(2027, 1, 4) }),
    sameDay: await run(name, { ...base, returnDate: day(2026, 12, 28) }),
    early: await run(name, { ...base, returnDate: day(2026, 12, 27) }),
    moved: await run(name, { ...base, returnDate: day(2027, 1, 11) }, SAVED),
    cleared: await run(name, { ...base, returnDate: null }, SAVED),
  };
}

process.stdout.write(
  JSON.stringify({
    ids: Object.fromEntries([...vars].map(([name, value]) => [name.slice(4, -5), value])),
    forms: Object.fromEntries(
      Object.entries(raw).map(([name, json]) => [
        name,
        {
          version: json.version,
          uuid: json.uuid,
          encounter: json.encounter,
          order: questionsOf(json).map((question) => question.id),
          questions: Object.fromEntries(questionsOf(json).map((question) => [question.id, question])),
        },
      ]),
    ),
    runs,
    bookingConcept: read('content-common/configuration/backend_configuration/globalproperties/globalproperties-common.xml').match(
      /nextContactDateConceptUuid<\/property>\s*<value>([^<]*)/,
    )?.[1],
    services: read('content-liberia-national/configuration/backend_configuration/appointmentservicedefinitions/service_definitions-national.csv')
      .trim().split('\n').slice(1).map((line) => line.split(',').slice(0, 3)),
  }),
);
