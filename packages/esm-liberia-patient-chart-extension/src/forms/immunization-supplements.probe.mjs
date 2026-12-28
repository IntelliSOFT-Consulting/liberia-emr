import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the engine's registry and its expression runner import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);

// No chart extension helper is registered here. The section must work with any published version
// of the extension, so it may use only what the form engine itself provides.
const failedExpressions = [];
console.error = (message) => failedExpressions.push(String(message));

const vars = new Map();
for (const pkg of ['content-common', 'content-liberia-national']) {
  for (const line of readFileSync(join(root, 'content-packages', pkg, 'configuration/variables.properties'), 'utf8').split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
const read = (path) =>
  readFileSync(join(root, 'content-packages/content-liberia-national/configuration/backend_configuration', path), 'utf8')
    .replace(/\$\{([^}]+)\}/g, (_token, name) => {
      if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
      return vars.get(name);
    });

const raw = JSON.parse(read('ampathforms/immunization-national.json'));
const label = 'Micronutrient powder and mosquito net';
const yes = vars.get('var.concept.ciel.yes.uuid');
const no = vars.get('var.concept.ciel.no.uuid');

/** Fills the section for a patient of this age, then validates it and builds the obs to save. */
function run(answers, { age = 2, saved = {} } = {}) {
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const section = form.pages.flatMap((page) => page.sections).find((item) => item.label === label);
  const fields = section.questions;
  const patient = { id: 'patient-uuid', age };
  const mode = Object.keys(saved).length ? 'edit' : 'enter';
  const values = { ...answers };
  const hidden = (rule, value, type) =>
    Boolean(rule && evaluateExpression(rule.hideWhenExpression, { value, type }, fields, values, { patient, mode }));
  section.isHidden = hidden(section.hide, section, 'section');
  for (const field of fields) {
    field.isParentHidden = section.isHidden;
    field.isHidden = hidden(field.hide, field, 'field');
    field.isRequired = field.required === true;
    if (field.id in saved) {
      field.meta.initialValue = {
        omrsObject: { uuid: `saved-${field.id}`, concept: { uuid: field.questionOptions.concept }, value: saved[field.id] },
      };
    }
    if (!field.isHidden && !field.isParentHidden && values[field.id] != null) {
      ObsAdapter.transformFieldValue(field, values[field.id], { patient });
    }
  }
  const errors = {};
  const valid = validateForm({
    formFields: fields,
    formFieldValidators: { form_field: FieldValidator, js_expression: ExpressionValidator, default_value: { validate: () => [] } },
    patient,
    sessionMode: mode,
    addInvalidField: (field) => (errors[field.id] = field.meta.submission.errors[0].message),
    updateFormField: () => {},
    methods: { getValues: () => values, trigger: () => {} },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: raw.uuid, encounterType: raw.encounter }, domainObjectValue: null, formFields: fields, visit: null, deletedFields: [] },
    new Date('2026-12-26T08:00:00.000Z'), 'role-uuid', 'provider-uuid', 'location-uuid',
  );
  return {
    valid,
    errors,
    visible: fields.filter((field) => !field.isHidden && !field.isParentHidden).map((field) => field.id),
    obs: encounter.obs.map((obs) => (obs.voided ? ['voided', obs.uuid] : [obs.concept, obs.value])),
  };
}

const questions = raw.pages.flatMap((page) => page.sections).find((item) => item.label === label).questions;
process.stdout.write(
  JSON.stringify({
    yes,
    no,
    mnp: vars.get('var.concept.national.mnp-given.uuid'),
    llin: vars.get('var.concept.national.llin-received-at-anc.uuid'),
    quantity: vars.get('var.concept.national.llin-quantity-given.uuid'),
    answers: Object.fromEntries(
      questions.map((q) => [q.id, [q.questionOptions.concept, (q.questionOptions.answers ?? []).map((a) => a.concept)]]),
    ),
    concepts: Object.fromEntries(
      read('concepts/immunization_supplements-national.csv').trim().split('\n').slice(1).map((line) => {
        const cells = line.split(',');
        return [cells[0], { type: cells[6], answers: cells[7].split(';').filter(Boolean), low: cells[8] }];
      }),
    ),
    blank: run({}),
    given: run({ mnp_given: yes, llin_given: yes, llin_quantity: 2 }),
    refused: run({ mnp_given: no, llin_given: no }),
    noQuantity: run({ llin_given: yes }),
    zero: run({ llin_given: yes, llin_quantity: 0 }),
    half: run({ llin_given: yes, llin_quantity: 1.5 }),
    corrected: run({ llin_given: no, llin_quantity: 2 }, { saved: { llin_given: yes, llin_quantity: 2 } }),
    adult: run({}, { age: 24 }),
    failedExpressions,
  }),
);
