import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { getGlobalStore } from '@openmrs/esm-framework';

const packages = resolve(dirname(fileURLToPath(import.meta.url)), '../../../../content-packages');
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the engine's registry and its expression runner import each other.
const { getRegisteredFieldValueAdapter, getRegisteredValidator } = await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { EncounterFormProcessor } = await import(`${engine}/processors/encounter/encounter-form-processor.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { handleFieldLogic, validateFieldValue } = await import(`${engine}/components/renderer/field/fieldLogic.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { recordedTetanusDoses, ttAdministrationGate } = await import('../immunizations/anc-tt-gate.ts');
const { ancContactSchedule } = await import('./anc-contact-schedule-helper.ts');

let editingUuid = '';
const state = getGlobalStore('forms-engine-store', { expressionHelpers: {} }).getState();
state.expressionHelpers = {
  ...state.expressionHelpers, ttAdministrationGate, recordedTetanusDoses, ancContactSchedule,
  vitaminAEditingEncounterUuid: () => editingUuid,
};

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
  JSON.parse(readFileSync(join(packages, path), 'utf8').replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
    return vars.get(name);
  }));
const v = (name) => vars.get(`var.${name}.uuid`);
const c = (name) => v(`concept.${name}`);
const extension = '@liberiaemr/esm-liberia-patient-chart-extension';
const national = read('content-liberia-national/configuration/frontend_configuration/config-national.json')[extension];
const mch = read('content-liberia-mch/configuration/frontend_configuration/config-mch.json')[extension];
globalThis.__esmConfig = {
  ...national, ...mch, routineImmunizations: { ...national.routineImmunizations, ...mch.routineImmunizations },
};
const forms = {
  initial: read('content-liberia-mch/configuration/backend_configuration/ampathforms/anc-initial.json'),
  followup: read('content-liberia-mch/configuration/backend_configuration/ampathforms/anc-followup.json'),
};

const patient = { id: 'patient-uuid', birthDate: '1996-05-01', sex: 'F', age: 30 };
const day = (text) => {
  const [year, month, date] = text.split('-').map(Number);
  return new Date(year, month - 1, date);
};
const settle = () => new Promise((done) => setTimeout(done, 15));

const formFieldAdapters = {};
const formFieldValidators = {};
for (const type of ['obs', 'control', 'encounterDatetime']) formFieldAdapters[type] = await getRegisteredFieldValueAdapter(type);
for (const type of ['form_field', 'date', 'js_expression', 'default_value']) formFieldValidators[type] = await getRegisteredValidator(type);

/** An encounter as the REST list gives it. */
const encounter = (type, form, name, date, obs = {}, uuid = `${form}-${date}`) => ({
  uuid,
  patient: { uuid: patient.id },
  encounterType: { uuid: v(`encountertype.${type}`) },
  form: { uuid: v(`form.${form}`), name },
  encounterDatetime: `${date}T10:00:00.000+0000`,
  encounterProviders: [], orders: [], diagnoses: [],
  obs: Object.entries(obs).map(([field, [concept, value]], at) => ({
    uuid: `${uuid}-${at}`, concept: { uuid: c(concept) }, value, formFieldPath: `rfe-forms-${field}`,
  })),
});
const ga = (weeks, concept = 'ciel.gestational-age') => ({ gestationalAge: [concept, weeks] });
const lmp = (date) => ({ lmp: ['ciel.lmp', `${date}T00:00:00.000+0000`] });
const initial = (date, obs = {}, form = 'anc-initial', uuid) => encounter('anc-initial', form, 'ANC Initial Visit', date, obs, uuid);
const followup = (date, obs = {}, form = 'anc-followup', uuid) => encounter('anc-followup', form, 'ANC Follow-up Visit', date, obs, uuid);
const delivery = (date) =>
  encounter('labor-delivery', 'third-stage-of-labor-and-delivery', '3. Third Stage of Labor and Delivery', date);

/** Opens the real form, fills it as a user does and saves it. Only the drawing on screen is left out. */
async function run(name, answers, { opened = '2026-12-28', history = [], fail = false, editing, typed } = {}) {
  ObsAdapter.tearDown();
  editingUuid = editing?.uuid ?? '';
  const mode = editing ? 'edit' : 'enter';
  let loads = 0;
  globalThis.__openmrsFetch = (url) => {
    loads += 1;
    if (fail) return Promise.reject(new Error('history is not available'));
    return Promise.resolve({
      data: url.includes('/Immunization')
        ? { resourceType: 'Bundle', type: 'searchset', total: 0 }
        : { results: editing ? [...history, editing] : history },
    });
  };
  const raw = forms[name];
  const processor = new EncounterFormProcessor(raw);
  const formJson = processor.prepareFormSchema(DefaultFormSchemaTransformer.transform(structuredClone(raw)));
  const formFields = formJson.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const values = {};
  const sessionDate = day(opened);
  sessionDate.setHours(9);
  const context = {
    patient, sessionMode: mode, visit: null, formJson, formFields, formFieldAdapters, formFieldValidators, processor,
    sessionDate, domainObjectValue: editing ? structuredClone(editing) : null, deletedFields: [],
    location: { uuid: 'location-uuid' }, currentProvider: { uuid: 'provider-uuid' }, customDependencies: {},
    methods: { getValues: () => ({ ...values }), setValue: (id, value) => { values[id] = value; }, trigger: () => {} },
    updateFormField: () => {}, setForm: () => {}, addInvalidField: () => {},
  };
  const field = (id) => formFields.find((item) => item.id === id);
  const hide = () => formFields.forEach((item) => {
    item.isRequired = item.required === true;
    item.isHidden = Boolean(item.hide && evaluateExpression(
      item.hide.hideWhenExpression, { value: item, type: 'field' }, formFields, values, { patient, mode },
    ));
  });
  // As FormFieldRenderer does when the user changes a field.
  const enter = (id, value) => {
    values[id] = value;
    const { errors } = validateFieldValue(field(id), value, formFieldValidators, {
      formFields, values: { ...values }, expressionContext: { patient, mode },
    });
    if (!errors.length) formFieldAdapters[field(id).type].transformFieldValue(field(id), value, context);
    handleFieldLogic(field(id), context);
  };

  Object.assign(values, await processor.getInitialValues(context));
  hide();
  const atOpen = values.ancSchedule;
  for (const [id, value] of Object.entries(answers)) {
    enter(id, value);
    await settle();
  }
  // Without waiting between the keys.
  for (const value of typed ?? []) enter('gestationalAge', value);
  await settle();
  hide();
  const errors = {};
  const saved = validateForm({
    ...context,
    addInvalidField: (item) => { errors[item.id] = item.meta.submission.errors[0].message; },
  });
  const built = prepareEncounter(context, sessionDate, 'role-uuid', 'provider-uuid', 'location-uuid');
  const shown = (id) => !field(id).isHidden;
  return {
    saved,
    errors,
    atOpen,
    schedule: values.ancSchedule,
    showsSchedule: shown('ancSchedule'),
    reminder: shown('ancDangerSignsMissing'),
    urgent: shown('ancDangerSignsFound'),
    returnDate: values.returnDate ?? null,
    loads,
    obs: built.obs.map((o) => [String(o.formFieldPath ?? '').replace('rfe-forms-', ''), o.concept, o.value, o.voided === true]),
  };
}

const base = {
  systolicBloodPressure: 118,
  diastolicBloodPressure: 76,
  weight: 62,
  gestationalAge: 24,
  pregnancyTrimester: c('national.2nd-trimester'),
  womanReceivingIpt: c('ciel.no'),
  returnDate: day('2027-01-25'),
};
const answers = {
  followup: base,
  // 24 weeks and 1 day on 28 December 2026.
  initial: {
    gravida: 2, parity: 1, lmp: day('2026-07-12'), fullTermBirths: 1, pretermBirths: 0, abortions: 0, livingChildren: 1,
    ...base, healthCardIssueDate: day('2026-12-28'),
  },
};
const at = (name, weeks, extra = {}) => ({ ...answers[name], gestationalAge: weeks, ...extra });
const without = (object, key) => Object.fromEntries(Object.entries(object).filter(([k]) => k !== key));
const none = c('ciel.1107');
const bleeding = c('ciel.147232');
const pain = c('mch.anc-severe-pain');
// Everything a saved follow-up needs to open again.
const saved = (weeks, more = {}) => ({
  systolicBloodPressure: ['national.blood-pressure-systolic', 118],
  diastolicBloodPressure: ['national.blood-pressure-diastolic', 76],
  weight: ['ciel.weight-kg', 62],
  gestationalAge: ['ciel.gestational-age', weeks],
  pregnancyTrimester: ['ciel.pregnancy-status', { uuid: c('national.2nd-trimester') }],
  womanReceivingIpt: ['national.woman-receiving-ipt', { uuid: c('ciel.no') }],
  returnDate: ['ciel.return-visit-date', '2027-01-25T00:00:00.000+0000'],
  ...more,
});
const signs = (...uuids) => ({ ancDangerSigns: uuids });
let edits = 0;
// A new uuid each time, as each run opens another record.
const editedFollowup = (weeks, more) => followup('2026-12-28', saved(weeks, more), 'anc-followup', `editing-${(edits += 1)}`);

const out = {
  ids: Object.fromEntries([...vars].map(([k, value]) => [k.slice(4, -5), value])),
  sections: Object.fromEntries(Object.entries(forms).map(([name, form]) => [name, form.pages[0].sections.map((s) => s.label)])),
  questions: Object.fromEntries(Object.entries(forms).map(([name, form]) => [
    name, Object.fromEntries(form.pages[0].sections.flatMap((s) => s.questions).map((q) => [q.id, q])),
  ])),
  runs: {
    firstVisit: await run('initial', answers.initial),
    firstVisitLmpOnly: await run('initial', without(answers.initial, 'gestationalAge')),
    lateFirst: await run('followup', at('followup', 22)),
    lmpFromInitial: await run('followup', at('followup', 24), { history: [initial('2026-10-05', { ...ga(12), ...lmp('2026-07-12') })] }),
    lmpDiffers: await run('followup', at('followup', 27), { history: [initial('2026-10-05', { ...ga(12), ...lmp('2026-07-12') })] }),
    unknownAge: await run('followup', without(base, 'gestationalAge'), { history: [followup('2026-11-02')] }),
    missed: await run('followup', at('followup', 31), {
      history: [initial('2026-08-10', ga(11)), followup('2026-08-25', ga(13, 'national.gestational-age-weeks'), 'anc-follow-up-visit.v1-1')],
    }),
    sameWindow: await run('followup', at('followup', 24), { history: [initial('2026-10-05', ga(12)), followup('2026-12-07', ga(21))] }),
    sameDay: await run('followup', at('followup', 24), { history: [initial('2026-10-05', ga(12)), followup('2026-12-28', ga(24))] }),
    last: await run('followup', at('followup', 40), { history: [initial('2026-06-15', ga(12))] }),
    postTerm: await run('followup', at('followup', 42), { history: [initial('2026-06-01', ga(12))] }),
    afterDelivery: await run('followup', at('followup', 20), {
      history: [initial('2025-02-03', { ...ga(12), ...lmp('2024-11-11') }), delivery('2025-08-18'), initial('2026-11-02', ga(12))],
    }),
    noDeliveryOnFile: await run('followup', at('followup', 20), {
      history: [initial('2025-02-03', { ...ga(12), ...lmp('2024-11-11') }), initial('2026-11-02', ga(12))],
    }),
    nationalForm: await run('followup', at('followup', 24), {
      history: [encounter('consultation', 'anc-national', '1. ANC Form', '2026-10-05', ga(12))],
    }),
    typed: await run('followup', answers.followup, { history: [initial('2026-10-05', ga(12))], typed: [2, 26] }),
    unreadable: await run('followup', answers.followup, { fail: true }),
    unreadableInitial: await run('initial', answers.initial, { fail: true }),
    edit: await run('followup', {}, {
      editing: editedFollowup(24), history: [initial('2026-10-05', ga(12)), followup('2027-01-18', ga(27))],
    }),
    editAge: await run('followup', { gestationalAge: 26 }, { editing: editedFollowup(24), history: [initial('2026-10-05', ga(12))] }),
    editUnreadable: await run('followup', {}, { editing: editedFollowup(24), fail: true }),
  },
  signs: {},
};
for (const name of ['initial', 'followup']) {
  out.signs[name] = {
    blank: await run(name, answers[name]),
    none: await run(name, { ...answers[name], ...signs(none) }),
    one: await run(name, { ...answers[name], ...signs(bleeding) }),
    two: await run(name, { ...answers[name], ...signs(bleeding, pain) }),
    both: await run(name, { ...answers[name], ...signs(none, bleeding) }),
  };
}
const withSign = { ancDangerSigns: ['mch.anc-danger-signs', { uuid: bleeding }] };
out.signs.edit = {
  opened: await run('followup', {}, { editing: editedFollowup(24, withSign) }),
  corrected: await run('followup', signs(none), { editing: editedFollowup(24, withSign) }),
};
// A stack whose chart extension is older than the form.
delete state.expressionHelpers.ancContactSchedule;
out.older = {
  initial: await run('initial', { ...answers.initial, ...signs(bleeding) }),
  followup: await run('followup', { ...answers.followup, ...signs(none) }),
  edit: await run('followup', { gestationalAge: 26 }, { editing: editedFollowup(24) }),
};

process.stdout.write(JSON.stringify(out));
