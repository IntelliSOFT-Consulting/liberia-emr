import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { getGlobalStore } from '@openmrs/esm-framework';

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
const { evaluateAsyncExpression, evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { recordedTetanusDoses, ttAdministrationGate } = await import('../immunizations/anc-tt-gate.ts');

const state = getGlobalStore('forms-engine-store', { expressionHelpers: {} }).getState();
let editing = '';
const helpers = { ttAdministrationGate, recordedTetanusDoses, vitaminAEditingEncounterUuid: () => editing };
state.expressionHelpers = { ...state.expressionHelpers, ...helpers };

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
const v = (name) => vars.get(`var.${name}.uuid`);
const extension = '@liberiaemr/esm-liberia-patient-chart-extension';
const layer = (path) => JSON.parse(read(path))[extension];
const national = layer('content-liberia-national/configuration/frontend_configuration/config-national.json');
const mch = layer('content-liberia-mch/configuration/frontend_configuration/config-mch.json');
// Config layers merge objects and replace arrays.
globalThis.__esmConfig = { routineImmunizations: { ...national.routineImmunizations, ...mch.routineImmunizations } };

const patient = { id: 'patient-uuid', birthDate: '1996-05-01', sex: 'F', age: 30 };
const visitDate = new Date(2026, 11, 28, 9);
const day = (year, month, date) => new Date(year, month - 1, date);
const validators = {
  form_field: FieldValidator,
  date: DateValidator,
  js_expression: ExpressionValidator,
  default_value: { validate: () => [] },
};
const FORMS = {
  initial: 'content-liberia-mch/configuration/backend_configuration/ampathforms/anc-initial.json',
  followup: 'content-liberia-mch/configuration/backend_configuration/ampathforms/anc-followup.json',
  national: 'content-liberia-national/configuration/backend_configuration/ampathforms/anc-national.json',
};
const raw = Object.fromEntries(Object.entries(FORMS).map(([name, path]) => [name, JSON.parse(read(path))]));

/** An earlier ANC contact with one TT date on file. */
const ttOnFile = (form, dose, date, uuid = 'earlier') => ({
  uuid,
  patient: { uuid: patient.id },
  form: { uuid: v(`form.${form}`) },
  encounterDatetime: '2026-11-02T09:00:00.000+0000',
  obs: [{ uuid: `${uuid}-obs`, concept: { uuid: v(`concept.national.date-of-tt${dose}`) }, value: `${date}T00:00:00.000+0000` }],
});

/** Fills a form, runs what it calculates, validates it and builds what is saved. */
async function run(name, answers, { mode = 'enter', history = [], unreadable = false, edited = '' } = {}) {
  editing = edited;
  globalThis.__openmrsFetch = (url) => {
    if (unreadable) return Promise.reject(new Error('history is not available'));
    return Promise.resolve({
      data: url.includes('/Immunization') ? { resourceType: 'Bundle', type: 'searchset', total: 0 } : { results: history },
    });
  };
  ObsAdapter.tearDown();
  const fields = DefaultFormSchemaTransformer.transform(structuredClone(raw[name])).pages
    .flatMap((page) => page.sections)
    .flatMap((section) => section.questions);
  // As the engine starts them: text is '', everything else null.
  const values = Object.fromEntries(fields.map((field) => [field.id, field.questionOptions.rendering === 'text' ? '' : null]));
  Object.assign(values, { encounterDate: visitDate }, answers);
  const node = (field) => ({ value: field, type: 'field' });
  const context = { patient, mode };
  for (const field of fields.filter((f) => f.type === 'control' && f.questionOptions.calculate)) {
    try {
      const value = await evaluateAsyncExpression(field.questionOptions.calculate.calculateExpression, node(field), fields, values, context);
      if (value) values[field.id] = value;
    } catch (error) {
      console.error(error); // as the engine does: the field stays empty
    }
  }
  for (const field of fields) {
    field.isHidden = Boolean(field.hide && evaluateExpression(field.hide.hideWhenExpression, node(field), fields, values, context));
    field.isRequired = field.required === true;
  }
  for (const id of Object.keys(answers)) {
    ObsAdapter.transformFieldValue(fields.find((f) => f.id === id), answers[id], { patient });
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
  return {
    errors,
    recorded: values.ttRecorded,
    showsRecorded: fields.some((field) => field.id === 'ttRecorded' && !field.isHidden),
    obs: Object.fromEntries(encounter.obs.map((o) => [o.formFieldPath.replace('rfe-forms-', ''), [o.concept, o.value]])),
  };
}

const contact = {
  systolicBloodPressure: 118,
  diastolicBloodPressure: 76,
  weight: 62,
  gestationalAge: 24,
  pregnancyTrimester: v('concept.national.2nd-trimester'),
  womanReceivingIpt: v('concept.ciel.no'),
  fundalHeight: 23,
  fetalHeartTone: 140,
  returnDate: day(2027, 1, 25),
};
const answers = {
  followup: contact,
  initial: {
    ...contact,
    gravida: 2, parity: 1, lmp: day(2026, 7, 12), fullTermBirths: 1, pretermBirths: 0, abortions: 0, livingChildren: 1,
    healthCardIssueDate: day(2026, 12, 28),
  },
};
const without = (object, key) => Object.fromEntries(Object.entries(object).filter(([k]) => k !== key));

const out = {
  ids: Object.fromEntries([...vars].map(([k, value]) => [k.slice(4, -5), value])),
  definitions: Object.fromEntries(
    Object.entries(raw).map(([name, form]) => [
      name,
      {
        ...Object.fromEntries(['name', 'version', 'uuid', 'encounter', 'published', 'retired'].map((key) => [key, form[key]])),
        questions: Object.fromEntries(
          form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions).map((question) => [question.id, question]),
        ),
      },
    ]),
  ),
  sections: ['followup', 'initial'].map((name) => raw[name].pages[0].sections.map((section) => section.label)),
  runs: {},
};
for (const name of ['initial', 'followup']) {
  const base = answers[name];
  out.runs[name] = {
    routine: await run(name, base),
    withDates: await run(name, { ...base, tt1: day(2019, 3, 5), tt2: day(2019, 4, 9) }),
    noReturnDate: await run(name, without(base, 'returnDate')),
    sameDayReturn: await run(name, { ...base, returnDate: day(2026, 12, 28) }),
    earlyReturn: await run(name, { ...base, returnDate: day(2026, 12, 27) }),
    pressureAtLimit: await run(name, { ...base, systolicBloodPressure: 250, diastolicBloodPressure: 150 }),
    pressureOverLimit: await run(name, { ...base, systolicBloodPressure: 251, diastolicBloodPressure: 151 }),
    futureDose: await run(name, { ...base, tt1: new Date(Date.now() + 3 * 86400000) }),
    known: await run(name, base, { history: [ttOnFile('anc-national', 1, '2026-10-05')] }),
    knownSameDate: await run(name, { ...base, tt1: day(2026, 10, 5) }, { history: [ttOnFile('anc-initial', 1, '2026-10-05')] }),
    knownOtherDate: await run(name, { ...base, tt1: day(2026, 10, 6) }, { history: [ttOnFile('anc-followup', 1, '2026-10-05')] }),
    unreadable: await run(name, { ...base, tt1: day(2026, 10, 5) }, { unreadable: true }),
    correcting: await run(name, { ...base, tt1: day(2026, 10, 6) }, {
      mode: 'edit', edited: 'editing', history: [ttOnFile(`anc-${name}`, 1, '2026-10-05', 'editing')],
    }),
    viewing: await run(name, base, { mode: 'view', history: [ttOnFile('anc-national', 1, '2026-10-05')] }),
  };
}
// A stack whose chart extension is older than the form: the text is missing, and nothing else changes.
delete state.expressionHelpers.recordedTetanusDoses;
out.runs.olderExtension = await run('followup', answers.followup);

process.stdout.write(JSON.stringify(out));
