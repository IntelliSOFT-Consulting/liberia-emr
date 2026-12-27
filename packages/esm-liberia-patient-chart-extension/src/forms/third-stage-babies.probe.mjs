import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the validators and the registry import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { cloneRepeatField } = await import(`${engine}/components/repeat/helpers.js`);
const { prepareEncounter, hydrateRepeatField } = await import(
  `${engine}/processors/encounter/encounter-processor-helper.js`
);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);

const vars = new Map();
for (const pkg of readdirSync(join(root, 'content-packages'))) {
  let text = '';
  try {
    text = readFileSync(join(root, 'content-packages', pkg, 'configuration/variables.properties'), 'utf8');
  } catch {
    continue;
  }
  for (const line of text.split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
const v = (key) => vars.get(`var.concept.${key}.uuid`);
const names = new Map(
  [
    'mch.baby-delivered',
    'ciel.birth-outcome',
    'ciel.birth-weight',
    'national.total-apgar-score',
    'mch.breastfed-within-1-hour',
    'national.time-at-which-the-baby-was-delivered',
  ].map((key) => [v(key), key]),
);
const [LIVE, FRESH, YES] = [v('ciel.liveborn'), v('ciel.fresh-stillbirth'), v('ciel.yes')];
const patient = { id: 'patient-uuid' };

const file = 'third_stage_of_labor_and_delivery-mch.json';
const text = readFileSync(
  join(root, 'content-packages/content-liberia-mch/configuration/backend_configuration/ampathforms', file),
  'utf8',
).replace(/\$\{([^}]+)\}/g, (_token, name) => {
  if (!vars.has(name)) throw new Error(`${file}: unresolved ${name}`);
  return vars.get(name);
});

function load() {
  const form = DefaultFormSchemaTransformer.transform(JSON.parse(text));
  const fields = [];
  for (const question of form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)) {
    fields.push(question);
    for (const child of question.questions ?? []) {
      child.meta = { ...child.meta, groupId: question.id };
      fields.push(child);
    }
  }
  return fields;
}
const find = (fields, id) => fields.find((field) => field.id === id);
const set = (fields, id, value) => ObsAdapter.transformFieldValue(find(fields, id), value, { patient });

function encounterFrom(fields, stored = null, deletedFields = []) {
  ObsAdapter.tearDown();
  return prepareEncounter(
    { patient, formJson: { uuid: 'form', encounterType: 'type' }, domainObjectValue: stored, formFields: fields, visit: null, deletedFields },
    new Date('2026-12-26T08:00:00.000Z'),
    'role-uuid',
    'provider-uuid',
    'location-uuid',
  );
}
const slim = (obs) =>
  obs.map((o) => ({
    concept: names.get(o.concept) ?? o.concept,
    uuid: o.uuid,
    voided: o.voided,
    members: o.groupMembers?.map((m) => [names.get(m.concept) ?? m.uuid, m.value]),
  }));

// Twins: a live-born baby and a fresh stillbirth.
const entered = load();
const second = cloneRepeatField(find(entered, 'baby'), null, 1);
entered.push(second, ...second.questions);
set(entered, 'birth_outcome', LIVE);
set(entered, 'time_at_which_baby_delivered', new Date(2026, 11, 26, 7, 45));
set(entered, 'birth_weight', 2.4);
set(entered, 'breastfed_within_1_hour', YES);
set(entered, 'total_apgar_score', 9);
set(entered, 'birth_outcome_1', FRESH);
set(entered, 'birth_weight_1', 1.9);
set(entered, 'total_apgar_score_1', 0);
const created = encounterFrom(entered);

// What each baby's own answers do to its own validators.
function errors(id, values) {
  const field = find(entered, id);
  field.isRequired = field.required === true;
  const context = { formFields: entered, values, expressionContext: { patient, mode: 'enter' } };
  return [
    ...FieldValidator.validate(field, values[id]),
    ...field.validators
      .filter((validator) => validator.type === 'js_expression')
      .flatMap((validator) => ExpressionValidator.validate(field, values[id], { ...validator, ...context })),
  ].map((error) => error.message);
}
const twins = { birth_outcome: LIVE, birth_outcome_1: FRESH };
const checks = {
  liveBreastfed: errors('breastfed_within_1_hour', { ...twins, breastfed_within_1_hour: YES }),
  stillbornBreastfed: errors('breastfed_within_1_hour_1', { ...twins, breastfed_within_1_hour_1: YES }),
  stillbornBreastfedBlank: errors('breastfed_within_1_hour_1', twins),
  liveHeartRate: errors('heart_rate_pulse', { ...twins, heart_rate_pulse: 2 }),
  stillbornHeartRate: errors('heart_rate_pulse_1', { ...twins, heart_rate_pulse_1: 2 }),
  stillbornHeartRateZero: errors('heart_rate_pulse_1', { ...twins, heart_rate_pulse_1: 0 }),
  stillbornBreathing: errors('respiration_breathing_1', { ...twins, respiration_breathing_1: 1 }),
  noOutcome: errors('birth_outcome_1', { birth_outcome: LIVE }),
  heavyBaby: errors('birth_weight_1', { ...twins, birth_weight_1: 11 }),
};

// Reopened: each baby gets its own answers back, one weight is corrected, then the second is removed.
const stored = {
  uuid: 'encounter-uuid',
  encounterProviders: [{ provider: { uuid: 'provider-uuid' } }],
  orders: [],
  diagnoses: [],
  obs: created.obs.map((group, g) => ({
    ...group,
    uuid: `group-${g}`,
    concept: { uuid: group.concept },
    groupMembers: group.groupMembers.map((m, i) => ({
      ...m,
      uuid: `obs-${g}-${i}`,
      concept: { uuid: m.concept },
      value: typeof m.value === 'string' && m.value.length > 30 ? { uuid: m.value } : m.value,
    })),
  })),
};
async function reopen() {
  ObsAdapter.tearDown();
  const fields = load();
  const context = { domainObjectValue: stored, formFieldAdapters: { obs: ObsAdapter, obsGroup: ObsAdapter }, patient };
  const values = {};
  for (const field of fields.filter((f) => ['obs', 'obsGroup'].includes(f.type))) {
    values[field.id] = await ObsAdapter.getInitialValue(field, stored, context);
  }
  fields.push(...(await hydrateRepeatField(find(fields, 'baby'), stored, values, context)));
  return { fields, values };
}
const { fields, values } = await reopen();
set(fields, 'birth_weight_1', 2);
const edited = encounterFrom(fields, stored);

const again = await reopen();
const removed = find(again.fields, 'baby_1');
ObsAdapter.transformFieldValue(removed, null, { patient });
const afterRemoval = encounterFrom(
  again.fields.filter((field) => field !== removed && field.meta.groupId !== removed.id),
  stored,
  [removed],
);

const picked = (suffix) =>
  ['birth_outcome', 'birth_weight', 'breastfed_within_1_hour', 'total_apgar_score'].map((id) => values[id + suffix]);

process.stdout.write(
  JSON.stringify({
    uuids: { LIVE, FRESH, YES },
    created: slim(created.obs),
    checks,
    reopened: [picked(''), picked('_1')],
    edited: slim(edited.obs),
    afterRemoval: slim(afterRemoval.obs),
    blank: encounterFrom(load()).obs,
  }),
);
