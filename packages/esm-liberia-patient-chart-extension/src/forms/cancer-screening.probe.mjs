import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const packages = join(root, 'content-packages');
const engine = '@openmrs/esm-form-engine-lib/dist';
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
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
const local = (name) => vars.get(`var.concept.national.cancer-screening-${name}.uuid`);
const ciel = (name) => vars.get(`var.concept.ciel.${name}.uuid`);

const text = readFileSync(
  join(packages, 'content-liberia-national/configuration/backend_configuration/ampathforms/cancer_screening-national.json'),
  'utf8',
).replace(/\$\{([^}]+)\}/g, (_token, name) => {
  if (!vars.has(name)) throw new Error(`unresolved ${name}`);
  return vars.get(name);
});
const raw = JSON.parse(text);
const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
const field = (id) => fields.find((item) => item.id === id);
const encounterDate = new Date('2026-12-26T08:00:00.000Z');
// The renderer passes only these two. Anything else an expression names must be a question.
const context = { mode: 'enter', patient: { sex: 'female', age: 28 } };

const visible = (values) =>
  fields
    .filter((item) => {
      const rule = item.hide?.hideWhenExpression;
      return !rule || !evaluateExpression(rule, { value: item, type: 'field' }, fields, values, { ...context });
    })
    .map((item) => item.id);

const errors = (id, value) =>
  field(id)
    .validators.filter((validator) => validator.type === 'js_expression')
    .flatMap((validator) =>
      ExpressionValidator.validate(field(id), value, {
        ...validator,
        formFields: fields,
        values: { ...blank },
        expressionContext: { ...context },
      }),
    )
    .map((error) => error.message);

const NOT_DONE = ciel('1118');
const NONE = ciel('1107');
const blank = Object.fromEntries(
  fields.map((item) => [item.id, item.questionOptions.rendering === 'checkbox' ? [] : '']),
);
blank.encounterDate = encounterDate;
const withMethods = (...names) => visible({ ...blank, cervical_screening_method: names });

const set = (id, value) => ObsAdapter.transformFieldValue(field(id), value, { patient: { id: 'p' } });
set('reason_for_screening', local('reason-first'));
set('pregnant_now', ciel('no'));
set('cervical_screening_method', [local('via'), local('hpv-test')]);
set('via_result', ciel('159008'));
set('clinical_breast_exam_result', ciel('normal'));
set('follow_up_action', [local('action-referred')]);
const saved = prepareEncounter(
  {
    patient: { id: 'p' },
    formJson: { uuid: raw.uuid, encounterType: raw.encounter },
    domainObjectValue: null,
    formFields: fields,
    visit: null,
    deletedFields: [],
  },
  encounterDate,
  'role',
  'provider',
  'location',
);

process.stdout.write(
  JSON.stringify({
    required: fields.filter((item) => item.required).map((item) => item.id),
    visible: {
      blank: withMethods(),
      notDone: withMethods(NOT_DONE),
      via: withMethods(local('via')),
      papAndHpv: withMethods(local('pap-smear'), local('hpv-test')),
    },
    errors: {
      viaOnly: errors('cervical_screening_method', [local('via')]),
      notDoneOnly: errors('cervical_screening_method', [NOT_DONE]),
      viaAndNotDone: errors('cervical_screening_method', [local('via'), NOT_DONE]),
      noneOnly: errors('follow_up_action', [NONE]),
      noneAndReferral: errors('follow_up_action', [local('action-referred'), NONE]),
      nextDateBlank: errors('next_screening_date', ''),
      nextDatePast: errors('next_screening_date', new Date('2026-12-01T00:00:00')),
      nextDateFuture: errors('next_screening_date', new Date('2029-12-26T00:00:00')),
    },
    saved: saved.obs.map((obs) => [obs.formFieldPath.replace('rfe-forms-', ''), obs.value]),
    expected: {
      via: local('via'),
      hpv: local('hpv-test'),
      suspicious: ciel('159008'),
      normal: ciel('normal'),
      referred: local('action-referred'),
      first: local('reason-first'),
      no: ciel('no'),
    },
    usesAge: /\bage\b|birthDate|calcAge/.test(text),
    concepts: fields.map((item) => item.questionOptions.concept).filter(Boolean),
    pregnancyStatus: ciel('pregnancy-status'),
  }),
);
