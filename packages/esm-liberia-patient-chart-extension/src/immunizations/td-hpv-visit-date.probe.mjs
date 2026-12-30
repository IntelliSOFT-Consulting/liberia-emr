import { readFileSync } from 'node:fs';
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
const { getMutableSessionProps, prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { handleFieldLogic, validateFieldValue } = await import(`${engine}/components/renderer/field/fieldLogic.js`);
const { cloneRepeatField } = await import(`${engine}/components/repeat/helpers.js`);
const { evaluateAsyncExpression, evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);

const helpers = {
  ...(await import('./already-captured-gate.ts')),
  ...(await import('./hpv-gate.ts')),
  ...(await import('./hpv.ts')),
  ...(await import('./pediatric-pfizer-gate.ts')),
  ...(await import('./pediatric-pfizer.ts')),
  ...(await import('./routine-dose-gate.ts')),
  ...(await import('./same-submission-vaccine.ts')),
  ...(await import('./td-administration-gate.ts')),
  ...(await import('./td-pregnancy.ts')),
  ...(await import('../forms/vitamin-a-supplementation.ts')),
  loadVitaminAAdministrations: () => Promise.resolve('[]'),
};
const workspace = getGlobalStore('workspace2', { openedWindows: [] }).getState();
helpers.vitaminAEditingEncounterUuid = () => helpers.vitaminAEncounterUuidFromWorkspace(workspace);

// What the form engine really hands to the two gates.
let seen = [];
const kind = (value) => (value instanceof Date ? 'Date' : value === null ? 'null' : typeof value);
for (const [name, dateAt] of [['tdAdministrationGate', 2], ['hpvAdministrationGate', 3]]) {
  const gate = helpers[name];
  helpers[name] = (...args) => {
    seen.push([name, kind(args[dateAt]), kind(args[dateAt - 1])]);
    return gate(...args);
  };
}
const store = getGlobalStore('forms-engine-store', { expressionHelpers: {} }).getState();
store.expressionHelpers = { ...store.expressionHelpers, ...helpers };

const vars = new Map();
for (const pkg of ['content-common', 'content-liberia-national']) {
  for (const line of readFileSync(join(packages, pkg, 'configuration/variables.properties'), 'utf8').split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
const read = (path) =>
  JSON.parse(readFileSync(join(packages, 'content-liberia-national/configuration', path), 'utf8')
    .replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
      if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
      return vars.get(name);
    }));
const concept = (name) => vars.get(`var.concept.${name}.uuid`);
globalThis.__esmConfig = read('frontend_configuration/config-national.json')['@liberiaemr/esm-liberia-patient-chart-extension'];
const raw = read('backend_configuration/ampathforms/immunization-national.json');

const VACCINE = {
  td1: concept('national.td'), td2: concept('national.td2'),
  hpv1: concept('national.hpv1'), hpv2: concept('national.hpv2'), jj: concept('national.j-j'),
};
const route = concept('national.intradermal');
const day = (year, month, date, hour = 0, minute = 0) => new Date(year, month - 1, date, hour, minute);
const laterReturn = day(2099, 1, 5);
const settle = () => new Promise((done) => setTimeout(done, 15));

const coded = (uuid, question, answer) => ({ uuid, concept: { uuid: question }, value: { uuid: answer } });
const pregnancy = (date) => ({
  uuid: `anc-${date}`,
  patient: { uuid: 'patient-uuid' },
  form: { uuid: vars.get('var.form.anc-national.uuid') },
  encounterDatetime: `${date}T10:00:00.000+0000`,
  obs: [coded(`trimester-${date}`, concept('ciel.pregnancy-status'), concept('national.2nd-trimester'))],
});
const given = (vaccine, date, uuid = `given-${date}`) => ({
  uuid,
  patient: { uuid: 'patient-uuid' },
  form: { uuid: raw.uuid },
  encounterDatetime: `${date}T10:00:00.000+0000`,
  encounterProviders: [],
  orders: [],
  diagnoses: [],
  obs: [{
    uuid: `${uuid}-group`,
    concept: { uuid: concept('national.vaccine-administration') },
    formFieldPath: 'rfe-forms-vaccine_administration',
    groupMembers: [
      { ...coded(`${uuid}-vaccine`, concept('national.vaccine-name'), VACCINE[vaccine]), formFieldPath: 'rfe-forms-vaccine_name' },
      { ...coded(`${uuid}-route`, concept('national.route'), route), formFieldPath: 'rfe-forms-route' },
      {
        uuid: `${uuid}-return`,
        concept: { uuid: concept('national.return-date-for-the-next-vaccination') },
        value: '2099-01-05T00:00:00.000+0000',
        formFieldPath: 'rfe-forms-return_date',
      },
    ],
  }, {
    uuid: `${uuid}-caregiver`, concept: { uuid: concept('national.parent-caregiver') }, value: 'Test caregiver', formFieldPath: 'rfe-forms-parent_caregiver',
  }, {
    uuid: `${uuid}-phone`, concept: { uuid: concept('national.caregiver-phone-number') }, value: '0770000000', formFieldPath: 'rfe-forms-caregiver_phone_number',
  }],
});

const formFieldAdapters = {};
const formFieldValidators = {};
for (const type of ['obs', 'obsGroup', 'control', 'encounterDatetime']) formFieldAdapters[type] = await getRegisteredFieldValueAdapter(type);
for (const type of ['form_field', 'date', 'js_expression', 'default_value']) formFieldValidators[type] = await getRegisteredValidator(type);

/** Opens the real form, gives one vaccine as a user does, and saves. Only the drawing on screen is left out. */
async function run({ patient, vaccine, history = [], opened = day(2026, 10, 26, 9, 30), pick, secondRow = false, editing }) {
  seen = [];
  ObsAdapter.tearDown();
  const mode = editing ? 'edit' : 'enter';
  workspace.openedWindows = [{
    openedWorkspaces: [{ workspaceName: 'patient-form-entry-workspace', props: { encounterUuid: editing?.uuid ?? '' } }],
  }];
  globalThis.__openmrsFetch = (url) => Promise.resolve({
    data: url.includes('/Immunization') ? { resourceType: 'Bundle', type: 'searchset', total: 0 } : { results: history },
  });

  const processor = new EncounterFormProcessor(raw);
  const formJson = processor.prepareFormSchema(DefaultFormSchemaTransformer.transform(structuredClone(raw)));
  const formFields = formJson.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)
    .flatMap((field) => [
      field,
      ...(field.type === 'obsGroup' ? field.questions.map((child) => ({ ...child, meta: { ...child.meta, groupId: field.id } })) : []),
    ]);
  const who = { id: 'patient-uuid', ...patient };
  const values = {};
  const context = {
    patient: who, sessionMode: mode, visit: null, formJson, formFields, formFieldAdapters, formFieldValidators, processor,
    sessionDate: opened, domainObjectValue: editing ? structuredClone(editing) : null, deletedFields: [],
    location: { uuid: 'location-uuid' }, currentProvider: { uuid: 'provider-uuid' }, customDependencies: {},
    methods: { getValues: () => ({ ...values }), setValue: (id, value) => { values[id] = value; }, trigger: () => {} },
    updateFormField: () => {}, setForm: () => {}, addInvalidField: () => {},
  };
  const field = (id) => formFields.find((item) => item.id === id);
  const hide = () => formFields.forEach((item) => {
    item.isRequired = item.required === true;
    item.isHidden = Boolean(item.hide && evaluateExpression(
      item.hide.hideWhenExpression, { value: item, type: 'field' }, formFields, values, { patient: who, mode },
    ));
  });
  // As FormFieldRenderer does when the user changes a field.
  const enter = async (id, value) => {
    values[id] = value;
    const { errors } = validateFieldValue(field(id), value, formFieldValidators, {
      formFields, values: { ...values }, expressionContext: { patient: who, mode },
    });
    if (!errors.length) formFieldAdapters[field(id).type].transformFieldValue(field(id), value, context);
    handleFieldLogic(field(id), context);
    const group = field(field(id).meta.groupId);
    if (group) group.questions = group.questions.map((child) => (child.id === id ? field(id) : child));
    await settle();
  };
  // As the Repeat component does for "Add Another Vaccine".
  const addRow = async () => {
    const clone = cloneRepeatField(field('vaccine_administration'), null, 1);
    const added = [clone, ...clone.questions];
    for (const item of added) {
      const expression = item.questionOptions.calculate?.calculateExpression;
      if (expression) {
        evaluateAsyncExpression(expression, { value: item, type: 'field' }, [...formFields, ...added], { ...values }, { mode, patient: who })
          .then((result) => { if (result) values[item.id] = result; });
      }
    }
    formFields.push(...added);
    await settle();
  };

  Object.assign(values, await processor.getInitialValues(context));
  hide();
  const atOpen = kind(values.tdEncounterDate);
  if (!editing) {
    if (patient.age <= 18) {
      await enter('parent_caregiver', 'Test caregiver');
      await enter('caregiver_phone_number', '0770000000');
    }
    const rows = secondRow ? [['', 'jj'], ['_1', vaccine]] : [['', vaccine]];
    for (const [suffix, name] of rows) {
      if (suffix) await addRow();
      await enter(`vaccine_name${suffix}`, VACCINE[name]);
      await enter(`route${suffix}`, route);
      await enter(`return_date${suffix}`, laterReturn);
    }
  }
  if (pick !== undefined) {
    await enter('tdEncounterDate', pick);
    // A route refused under the first date is entered again under the new one.
    if (!editing) await enter(`route${secondRow ? '_1' : ''}`, route);
  }
  hide();
  const errors = {};
  const saved = validateForm({
    ...context,
    addInvalidField: (item) => { errors[item.id] = item.meta.submission.errors[0].message; },
  });
  const session = getMutableSessionProps(context);
  const encounter = prepareEncounter(context, session.encounterDate, 'role-uuid', 'provider-uuid', 'location-uuid');
  const suffix = secondRow ? '_1' : '';
  return {
    saved,
    errors,
    atOpen,
    afterwards: kind(values.tdEncounterDate),
    seen: [...new Set(seen.map((call) => call.join(' ')))].sort(),
    td: values[`td_gate${suffix}`] ?? null,
    hpv: values[`hpv_gate${suffix}`] ?? null,
    hpv2Offer: values.hpv2_offer ?? null,
    vaccines: saved
      ? encounter.obs.filter((obs) => obs.groupMembers).map((obs) => obs.groupMembers.filter((m) => m.value === VACCINE[vaccine]).length)
      : [],
    encounterDatetime: JSON.parse(JSON.stringify(encounter.encounterDatetime ?? null)),
  };
}

const woman = { birthDate: '1996-05-01', gender: 'female', sex: 'F', age: 30 };
const girl = { birthDate: '2016-03-10', gender: 'female', sex: 'F', age: 10 };
// Her 9th birthday is 27 October 2026.
const almostNine = { birthDate: '2017-10-27', gender: 'female', sex: 'F', age: 9 };
const pregnant = pregnancy('2026-10-05');
const td = (options) => run({ patient: woman, vaccine: 'td1', history: [pregnant], ...options });
const hpv = (options) => run({ patient: girl, vaccine: 'hpv1', ...options });
const editTd = given('td1', '2026-10-20', 'editing');
const editHpv = given('hpv1', '2026-10-20', 'editing');

const out = {
  timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
  td: {
    atOpen: await td({}),
    dateChanged: await td({ pick: day(2026, 10, 22) }),
    lateEvening: await td({ opened: day(2026, 10, 26, 23, 30) }),
    secondRow: await td({ secondRow: true }),
    secondRowDateChanged: await td({ secondRow: true, pick: day(2026, 10, 22) }),
    pregnancyRecordedThatDay: await td({ history: [pregnancy('2026-10-22')], pick: day(2026, 10, 22) }),
    pregnancyNotRecorded: await td({ history: [] }),
    pregnancyRecordedAfterwards: await td({ pick: day(2026, 10, 4) }),
    alreadyGiven: await td({ history: [pregnant, given('td1', '2026-10-08')] }),
    secondDoseTooSoon: await td({ vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 21) }),
    secondDoseOnTheDay: await td({ vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 22) }),
    secondRowTooSoon: await td({ secondRow: true, vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 21) }),
    dateCleared: await td({ pick: null }),
    dateUnreadable: await td({ pick: new Date(NaN) }),
    edited: await td({ history: [pregnant, editTd], editing: editTd }),
    editedDateChanged: await td({ history: [pregnant, editTd], editing: editTd, pick: day(2026, 10, 19) }),
    editedToBeforePregnancy: await td({ history: [pregnant, editTd], editing: editTd, pick: day(2026, 10, 4) }),
    yearOnlyBirthDate: await td({ patient: { ...woman, birthDate: '1996' } }),
  },
  hpv: {
    atOpen: await hpv({}),
    dateChanged: await hpv({ pick: day(2026, 10, 22) }),
    lateEvening: await hpv({ opened: day(2026, 10, 26, 23, 30) }),
    secondRow: await hpv({ secondRow: true }),
    secondRowDateChanged: await hpv({ secondRow: true, pick: day(2026, 10, 22) }),
    tooYoung: await hpv({ patient: almostNine, pick: day(2026, 10, 26) }),
    tooYoungLateEvening: await hpv({ patient: almostNine, opened: day(2026, 10, 26, 23, 30) }),
    ninthBirthday: await hpv({ patient: almostNine, pick: day(2026, 10, 27) }),
    secondRowTooYoung: await hpv({ patient: almostNine, secondRow: true, pick: day(2026, 10, 26) }),
    notFemale: await hpv({ patient: { ...girl, gender: 'male', sex: 'M' } }),
    alreadyGiven: await hpv({ history: [given('hpv1', '2026-06-01')] }),
    secondDoseTooSoon: await hpv({ vaccine: 'hpv2', history: [given('hpv1', '2026-04-22')], pick: day(2026, 10, 21) }),
    secondDoseOnTheDay: await hpv({ vaccine: 'hpv2', history: [given('hpv1', '2026-04-22')], pick: day(2026, 10, 22) }),
    dateCleared: await hpv({ pick: null }),
    dateUnreadable: await hpv({ pick: new Date(NaN) }),
    edited: await hpv({ history: [editHpv], editing: editHpv }),
    editedDateChanged: await hpv({ history: [editHpv], editing: editHpv, pick: day(2026, 10, 19) }),
    editedToTooYoung: await hpv({ patient: almostNine, history: [given('hpv1', '2026-10-28', 'editing')], editing: given('hpv1', '2026-10-28', 'editing'), pick: day(2026, 10, 26) }),
  },
};
process.stdout.write(JSON.stringify(out));
