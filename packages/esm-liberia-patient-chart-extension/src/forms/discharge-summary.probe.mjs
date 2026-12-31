import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import React from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const engine = '@openmrs/esm-form-engine-lib/dist';
const { getFieldControlWithFallback } = await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { getGlobalStore } = await import('@openmrs/esm-framework');
const { admissionChartContext, readChartContext } = await import('../discharge-chart/admission-chart-context.ts');
const { addLines, readsChart } = await import('../discharge-chart/admission-chart.ts');
const { loadAdmissionChart } = await import('../discharge-chart/load-admission-chart.ts');
const { default: View } = await import('../discharge-chart/admission-chart-view.component.tsx');
const { formatDate } = await import('@openmrs/esm-framework');
const { registerFormEngineControl, registerFormEngineExpressionHelper } = await import('./register-form-engine-helpers.ts');

const packages = join(root, 'content-packages');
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
const file = 'content-liberia-opd-ipd/configuration/backend_configuration/ampathforms/discharge_summary.json';
const schema = JSON.parse(
  readFileSync(join(packages, file), 'utf8').replace(/\$\{([^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`unresolved ${name}`);
    return vars.get(name);
  }),
);

const patient = { id: 'patient-1' };
const visit = { uuid: 'visit-1' };
const ids = ['admissionResults', 'admissionMedicines', 'homeMedicines'];

/** The fields as the engine has them when the form is on screen, in the given mode. */
function open(mode) {
  const form = DefaultFormSchemaTransformer.transform(structuredClone(schema));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  for (const field of fields) {
    if (typeof field.readonly === 'string') {
      field.readonly = evaluateExpression(field.readonly, { value: field, type: 'field' }, fields, {}, { patient, visit, mode });
    }
  }
  return fields;
}
const pick = (fields, id) => fields.find((field) => field.id === id);

// Before the chart app is pinned: no helper and no control.
const quiet = console.error;
console.error = () => {};
const oldFields = open('enter');
const before = {
  controls: await Promise.all(ids.map(async (id) => typeof (await getFieldControlWithFallback(pick(oldFields, id))))),
  save: save(oldFields, { dischargeType: vars.get('var.concept.ipd.discharge-home.uuid') }),
};
console.error = quiet;

registerFormEngineExpressionHelper('admissionChartContext', admissionChartContext);
const load = () => import('../discharge-chart/admission-chart.component.tsx');
registerFormEngineControl('liberia-admission-chart', load);
registerFormEngineControl('liberia-admission-chart', load);

/** Validates and prepares the encounter with the engine's own steps. `stored` is the encounter being edited. */
function save(fields, answers, stored = null) {
  for (const field of fields.filter((item) => item.type === 'obs')) {
    const obs = stored?.obs.find((item) => item.formFieldPath === `rfe-forms-${field.id}`);
    if (obs) field.meta.initialValue.omrsObject = obs;
    if (field.id in answers) ObsAdapter.transformFieldValue(field, answers[field.id], { patient });
  }
  const values = Object.fromEntries(fields.map((field) => [field.id, answers[field.id] ?? '']));
  fields.forEach((field) => { field.isRequired = field.required === true; });
  const valid = validateForm({
    formFields: fields,
    formFieldValidators: { form_field: FieldValidator },
    patient,
    sessionMode: stored ? 'edit' : 'enter',
    addInvalidField: () => {},
    updateFormField: () => {},
    methods: { getValues: () => values },
  });
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: 'form', encounterType: 'Inpatient Note' }, domainObjectValue: stored, formFields: fields, visit: null, deletedFields: [] },
    new Date(), 'role', 'provider', 'location',
  );
  return { valid, obs: encounter.obs };
}

// --- The server -----------------------------------------------------------------------------------
const hour = 3600_000;
const now = Date.now();
const at = (hours) => new Date(now + hours * hour).toISOString();
const day = (hours) => formatDate(at(hours));
const ref = (display) => ({ uuid: display, display });
const type = { admission: vars.get('var.encountertypes.admission.uuid'), discharge: vars.get('var.encountertypes.discharge.uuid') };
const form = { admission: vars.get('var.form.inpatient-admission.uuid'), summary: vars.get('var.form.discharge-summary.uuid') };
const encounter = (hours, encounterType, formUuid = null) => ({
  uuid: `e${hours}`, encounterDatetime: at(hours), encounterType: { uuid: encounterType }, form: formUuid ? { uuid: formUuid } : null,
});
const result = (name, hours, value, extra = {}) => ({
  uuid: `${name}@${hours}`, obsDatetime: at(hours), voided: false, status: 'FINAL', interpretation: null,
  concept: { uuid: name, display: name, units: typeof value === 'number' ? 'g/dL' : null },
  value: typeof value === 'string' ? ref(value) : value, order: null, groupMembers: null, ...extra,
});
const test = (name, hours, extra = {}) => ({
  uuid: `order-${name}@${hours}`, action: 'NEW', dateActivated: at(hours), dateStopped: null, fulfillerStatus: null, concept: ref(name), ...extra,
});
const drug = (name, hours, extra = {}) => ({
  uuid: name, action: 'NEW', previousOrder: null, dateActivated: at(hours), scheduledDate: null, dateStopped: null, autoExpireDate: null,
  fulfillerStatus: null, concept: ref(name), drug: ref(name), dosingType: 'org.openmrs.SimpleDosingInstructions', dose: 1, doseUnits: ref('Tablet'),
  route: ref('Oral'), frequency: ref('Twice daily'), asNeeded: false, asNeededCondition: null, duration: null, durationUnits: null,
  dosingInstructions: null, quantity: null, quantityUnits: null, ...extra,
});

const ward = [encounter(-100, type.admission)];
let requests = [];

/** Answers each request from `server`, one page of `pageSize` at a time. */
function serve(server) {
  requests = [];
  const { pageSize = 100, encounters = ward, tests = [], obs = [], drugs = [], fail = {}, leaveOut = () => false, visitPatient = 'patient-1' } = server;
  globalThis.__openmrsFetch = async (url) => {
    requests.push(url);
    const { pathname, searchParams } = new URL(url, 'http://local');
    const [kind, uuid] = pathname.replace('/ws/rest/v1/', '').split('/');
    const isDrugs = searchParams.get('orderTypes')?.startsWith('131168f4');
    const name = kind === 'order' ? (isDrugs ? 'drugs' : 'tests') : kind;
    const start = Number(searchParams.get('startIndex') ?? 0);
    const status = fail[name] ?? (start ? fail.secondPage : undefined);
    if (status) throw Object.assign(new Error('refused or broken'), { response: { status } });
    if (kind === 'visit') {
      return { data: { uuid, startDatetime: at(-110), stopDatetime: null, patient: { uuid: visitPatient }, ...server.visit } };
    }
    if (kind === 'encounter' && uuid) return { data: server.summary };
    const all = { encounter: encounters, obs, tests, drugs }[name];
    const next = start + pageSize;
    searchParams.set('startIndex', String(next));
    return {
      data: {
        // The server counts before it leaves out what the user may not read.
        results: all.slice(start, next).filter((row) => !leaveOut(row)),
        ...(searchParams.get('totalCount') === 'true' ? { totalCount: all.length } : {}),
        links: next < all.length ? [{ rel: 'next', uri: `http://server/openmrs${pathname}?${searchParams}` }] : [],
      },
    };
  };
}

const sources = { results: 'admissionResults', medicines: 'admissionMedicines', homeMedicines: 'homeMedicines' };

/** Loads one list as the control does, and draws it. */
async function show(source, server, { mode = 'enter', readsModule = true, selected = [], value = '', encounterUuid = '' } = {}) {
  serve(server);
  const field = pick(open(mode), sources[source]);
  const context = readChartContext(field);
  console.error = () => {};
  const chart = await loadAdmissionChart(
    {
      ...field.questionOptions.chart,
      patientUuid: context.patientUuid,
      visitUuid: server.noVisit ? '' : context.visitUuid,
      isEdit: mode === 'edit',
      encounterUuid,
    },
    formatDate,
  );
  console.error = quiet;
  return { ...draw(field, chart, { readsModule, selected, value, mode }), rows: chart.list?.rows ?? null, later: chart.list?.later, past: chart.list?.past, state: chart.state, startSource: chart.stay?.startSource, requests: requests.length };
}

function draw(field, chart, { readsModule = true, selected = [], value = '', mode = 'enter', lastAdd = null } = {}) {
  globalThis.__rbsUi = [];
  const html = renderToStaticMarkup(
    React.createElement(View, {
      id: field.id, label: field.label, rows: 5, source: field.questionOptions.chart.source, value, isView: mode === 'view', isEdit: mode === 'edit',
      isDisabled: false, readsModule, chart, selected, lastAdd, onType() {}, onToggle() {}, onAdd() {}, onReload() {},
    }),
  );
  const ui = globalThis.__rbsUi;
  return {
    // Carbon is a stub that draws only its children, so titles and labels are read from its props.
    text: `${ui.map((item) => item.title ?? '').join(' ')} ${html.replace(/<[^>]+>/g, ' ')}`.replaceAll('&#x27;', "'").replace(/\s+/g, ' '),
    checkboxes: ui.filter((item) => item.name === 'Checkbox').map((item) => item.labelText),
    box: ui.find((item) => item.name === 'TextArea')?.value ?? null,
    addDisabled: ui.find((item) => item.name === 'Button')?.disabled ?? null,
  };
}

const cbc = result('CBC', -20, null, {
  order: { uuid: 'order-CBC@-21' },
  groupMembers: [result('White cells', -20, 12, { interpretation: 'HIGH' }), result('Haemoglobin', -20, 8.2, { interpretation: 'CRITICALLY_LOW' })],
});
const manyDrugs = [
  drug('Active', -90, { quantity: 20, quantityUnits: ref('Tablet'), fulfillerStatus: 'COMPLETED' }),
  drug('Stopped', -90, { dateStopped: at(-24) }),
  drug('Ended', -90, { autoExpireDate: at(-10) }),
  drug('Later', -5, { scheduledDate: at(48) }),
  drug('Long term', -5000),
  drug('Before stay', -109, { dateStopped: at(-105) }),
  drug('Old', -5000, { dateStopped: at(-4000) }),
  drug('Raised', -40, { action: 'REVISE', previousOrder: { uuid: 'Lowered' } }),
  drug('Lowered', -80, { dateStopped: at(-40) }),
  drug('Cancel order', -30, { action: 'DISCONTINUE' }),
  drug('Free text', -30, { dosingType: 'org.openmrs.FreeTextDosingInstructions', dosingInstructions: 'One at night', dose: null }),
  drug('Refused by pharmacy', -30, { fulfillerStatus: 'DECLINED', asNeeded: true, asNeededCondition: 'pain', duration: 5, durationUnits: ref('Day(s)') }),
];
const results = {
  tests: [
    test('CBC', -21), test('Malaria', -105, { dateStopped: at(-104), fulfillerStatus: 'COMPLETED' }), test('Creatinine', -3),
    test('Urine', -30, { fulfillerStatus: 'DECLINED' }), test('Old test', -4000), test('Glucose', -50, { fulfillerStatus: 'COMPLETED' }),
  ],
  obs: [
    cbc, ...cbc.groupMembers, result('Malaria', -104, 'Positive', { order: { uuid: 'order-Malaria@-105' } }),
    result('CBC', -4000, 5), result('Preliminary', -10, 'Growth', { status: 'PRELIMINARY' }), result('Voided', -10, 'Wrong', { voided: true }),
  ],
};
const summary = { uuid: 'saved', encounterDatetime: at(-50), patient: { uuid: 'patient-1' }, form: { uuid: form.summary }, visit: { uuid: 'visit-1' } };
const edit = { mode: 'edit', encounterUuid: 'saved', value: 'Typed before' };

const stopped = await show('medicines', { drugs: manyDrugs });
const enter = open('enter');
const typed = 'Typed by the clinician';
const added = addLines(typed, [stopped.rows[0].text, stopped.rows[1].text]);
const savedObs = (id, value) => ({ uuid: `obs-${id}`, formFieldPath: `rfe-forms-${id}`, concept: { uuid: pick(enter, id).questionOptions.concept }, value });
const stored = () => ({
  uuid: 'saved', encounterProviders: [{ provider: { uuid: 'provider' } }],
  obs: [{ ...savedObs('dischargeType'), value: { uuid: vars.get('var.concept.ipd.discharge-home.uuid') } }, savedObs('admissionResults', 'Saved results')],
});

// The roles as they are shipped.
const roles = Object.fromEntries(
  readFileSync(join(packages, 'content-common/configuration/backend_configuration/roles/roles-common.csv'), 'utf8')
    .split(/\r?\n/)
    .map((line) => line.split(/,(?=(?:[^"]*"[^"]*")*[^"]*$)/))
    .map((row) => [row[2], (row[4] ?? '').replaceAll('"', '').split(';').map((name) => name.trim())]),
);
const reads = (role) => Object.keys(sources).map((source) => readsChart(source, (privilege) => roles[role].includes(privilege)));

globalThis.__session = { user: { privileges: ['Manage Laboratory'] } };
const Control = await getFieldControlWithFallback(pick(enter, 'admissionResults'));
globalThis.__rbsUi = [];
const drawnByEngine = renderToStaticMarkup(
  React.createElement(Control, { field: pick(enter, 'admissionResults'), value: typed, errors: [], warnings: [], setFieldValue: () => { throw new Error('changed the text'); } }),
);

process.stdout.write(
  JSON.stringify({
    version: schema.version,
    dates: Object.fromEntries([-110, -109, -105, -104, -100, -90, -80, -50, -40, -30, -24, -20, -10, -5, -3, 0, 48].map((hours) => [hours, day(hours)])),
    before,
    controlsRegistered: getGlobalStore('forms-engine-store').getState().controls.length,
    contexts: ['enter', 'edit', 'view', 'embedded-view'].map((mode) => {
      const field = pick(open(mode), 'homeMedicines');
      return [mode, field.readonly, readChartContext(field)];
    }),
    engine: { drawn: drawnByEngine.length > 0, box: globalThis.__rbsUi.find((item) => item.name === 'TextArea')?.value },
    results: await show('results', results),
    resultsPaged: await show('results', { ...results, pageSize: 2 }),
    noResults: await show('results', {}),
    noMedicines: await show('medicines', {}),
    noHomeMedicines: await show('homeMedicines', { drugs: [drug('Stopped', -90, { dateStopped: at(-24) })] }),
    medicines: stopped,
    homeMedicines: await show('homeMedicines', { drugs: manyDrugs }),
    failedResults: await show('results', { ...results, fail: { obs: 500 } }, { value: typed }),
    failedMedicines: await show('medicines', { drugs: manyDrugs, fail: { drugs: 500 } }),
    failedSecondPage: await show('medicines', { drugs: manyDrugs, pageSize: 5, fail: { secondPage: 500 } }),
    failedEncounters: await show('results', { ...results, fail: { encounter: 500 } }),
    refusedResults: await show('results', { ...results, fail: { tests: 403 } }),
    refusedMedicines: await show('medicines', { fail: { drugs: 403 } }),
    filteredResults: await show('results', {}, { readsModule: false }),
    filteredMedicines: await show('medicines', {}, { readsModule: false }),
    reads: Object.fromEntries(
      ['Physician Assistant', 'Nurse', 'Lab Technician', 'Pharmacist', 'Facility in-charge', 'Systems Administrator'].map((role) => [role, reads(role)]),
    ),
    leftOutResults: await show('results', { ...results, leaveOut: (row) => 'action' in row }),
    leftOutMedicines: await show('medicines', { drugs: manyDrugs, leaveOut: (row) => 'action' in row }),
    leftOutSome: await show('medicines', { drugs: manyDrugs, pageSize: 5, leaveOut: (row) => row.uuid === 'Stopped' }),
    orderLeftOut: await show('results', { ...results, obs: results.obs.map(({ order: _order, ...obs }) => obs) }),
    partlyFiltered: await show('results', results, { readsModule: false }),
    fromForm: await show('medicines', { drugs: manyDrugs, encounters: [encounter(-95, 'note', form.admission)] }),
    fromVisit: await show('medicines', { drugs: manyDrugs, encounters: [] }),
    noVisit: await show('results', { noVisit: true }),
    otherPatient: await show('results', { ...results, visitPatient: 'patient-2' }),
    readmitted: await show('medicines', {
      drugs: [drug('First stay', -108, { dateStopped: at(-104) }), drug('This stay', -90)],
      encounters: [encounter(-109, type.admission), encounter(-103, type.discharge), encounter(-100, type.admission)],
    }),
    leftWard: await show('results', { ...results, encounters: [...ward, encounter(-15, type.discharge)] }),
    edit: await show('medicines', { drugs: manyDrugs, summary }, edit),
    editUnknown: await show('results', { ...results, summary }, { ...edit, encounterUuid: '' }),
    editOtherForm: await show('results', { ...results, summary: { ...summary, form: { uuid: 'other' } } }, edit),
    view: draw(pick(enter, 'admissionResults'), { state: 'loading' }, { mode: 'view', value: 'Line 1\nLine 2' }),
    typed,
    added,
    addedAgain: addLines(added.text, [stopped.rows[0].text]),
    addedToEmpty: addLines('', ['One.', 'One.', 'Two.']),
    save: save(open('enter'), { dischargeType: vars.get('var.concept.ipd.discharge-home.uuid'), admissionMedicines: added.text }),
    concept: pick(enter, 'admissionMedicines').questionOptions.concept,
    editUntouched: save(open('edit'), {}, stored()),
    editAdded: save(open('edit'), { admissionResults: addLines('Saved results', ['New line.']).text }, stored()),
    editCleared: save(open('edit'), { admissionResults: '' }, stored()),
  }),
);
