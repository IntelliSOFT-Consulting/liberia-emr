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
const { handleFieldLogic, refuseValue, validateFieldValue } = await import(`${engine}/components/renderer/field/fieldLogic.js`);
const { cloneRepeatField } = await import(`${engine}/components/repeat/helpers.js`);
const { evaluateAsyncExpression, evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);

const helpers = {
  ...(await import('./already-captured-gate.ts')),
  ...(await import('./estimated-age.ts')),
  ...(await import('./estimated-age-gate.ts')),
  ...(await import('./hpv-gate.ts')),
  ...(await import('./hpv.ts')),
  ...(await import('./pediatric-pfizer-gate.ts')),
  ...(await import('./pediatric-pfizer.ts')),
  ...(await import('./routine-dose-gate.ts')),
  ...(await import('./saved-row.ts')),
  ...(await import('./same-submission-vaccine.ts')),
  ...(await import('./td-administration-gate.ts')),
  ...(await import('./td-pregnancy.ts')),
  ...(await import('../forms/vitamin-a-supplementation.ts')),
  ...(await import('../forms/who-whz.ts')),
  loadVitaminAAdministrations: () => Promise.resolve('[]'),
};
const workspace = getGlobalStore('workspace2', { openedWindows: [] }).getState();
helpers.vitaminAEditingEncounterUuid = () => helpers.vitaminAEncounterUuidFromWorkspace(workspace);

export const kind = (value) => (value instanceof Date ? 'Date' : value === null ? 'null' : typeof value);
// What the form engine really hands to the two gates.
const seen = [];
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
for (const pkg of ['content-common', 'content-liberia-national', 'content-liberia-opd-ipd', 'content-liberia-mch', 'content-liberia-lab']) {
  for (const line of readFileSync(join(packages, pkg, 'configuration/variables.properties'), 'utf8').split('\n')) {
    const at = line.indexOf('=');
    if (!line.startsWith('#') && at > 0) vars.set(line.slice(0, at).trim(), line.slice(at + 1).trim());
  }
}
export const read = (path, pkg = 'content-liberia-national') =>
  JSON.parse(readFileSync(join(packages, pkg, 'configuration', path), 'utf8')
    .replace(/\$\{(var\.[^}]+)\}/g, (_token, name) => {
      if (!vars.has(name)) throw new Error(`${path}: unresolved ${name}`);
      return vars.get(name);
    }));
export const concept = (name) => vars.get(`var.concept.${name}.uuid`);
globalThis.__esmConfig = read('frontend_configuration/config-national.json')['@liberiaemr/esm-liberia-patient-chart-extension'];
export const raw = read('backend_configuration/ampathforms/immunization-national.json');

export const day = (year, month, date, hour = 0, minute = 0) => new Date(year, month - 1, date, hour, minute);
const settle = () => new Promise((done) => setTimeout(done, 15));

export const coded = (uuid, question, answer) => ({ uuid, concept: { uuid: question }, value: { uuid: answer } });
export const pregnancy = (date) => ({
  uuid: `anc-${date}`,
  patient: { uuid: 'patient-uuid' },
  form: { uuid: vars.get('var.form.anc-national.uuid') },
  encounterDatetime: `${date}T10:00:00.000+0000`,
  obs: [coded(`trimester-${date}`, concept('ciel.pregnancy-status'), concept('national.2nd-trimester'))],
});
/**
 * A saved visit. Each row is a dose with its vaccine, route and return date, stored as the form engine
 * stores it. The caregiver is asked for up to the age of 18.
 */
export const savedVisit = (uuid, date, rows, caregiver = true) => ({
  uuid,
  patient: { uuid: 'patient-uuid' },
  form: { uuid: raw.uuid },
  encounterDatetime: `${date}T10:00:00.000+0000`,
  encounterProviders: [],
  orders: [],
  diagnoses: [],
  obs: [...rows.map(({ vaccine, route, returnDate = '2099-01-05' }, index) => {
    const row = index ? `_${index}` : '';
    return {
      uuid: `${uuid}-group${row}`,
      concept: { uuid: concept('national.vaccine-administration') },
      formFieldPath: `rfe-forms-vaccine_administration${row}`,
      groupMembers: [
        { ...coded(`${uuid}-vaccine${row}`, concept('national.vaccine-name'), vaccine), formFieldPath: `rfe-forms-vaccine_name${row}` },
        { ...coded(`${uuid}-route${row}`, concept('national.route'), route), formFieldPath: `rfe-forms-route${row}` },
        {
          uuid: `${uuid}-return${row}`,
          concept: { uuid: concept('national.return-date-for-the-next-vaccination') },
          value: `${returnDate}T00:00:00.000+0000`,
          formFieldPath: `rfe-forms-return_date${row}`,
        },
      ],
    };
  }), ...(caregiver ? [{
    uuid: `${uuid}-caregiver`, concept: { uuid: concept('national.parent-caregiver') }, value: 'Test caregiver', formFieldPath: 'rfe-forms-parent_caregiver',
  }, {
    uuid: `${uuid}-phone`, concept: { uuid: concept('national.caregiver-phone-number') }, value: '0770000000', formFieldPath: 'rfe-forms-caregiver_phone_number',
  }] : [])],
});

const formFieldAdapters = {};
const formFieldValidators = {};
for (const type of ['obs', 'obsGroup', 'control', 'encounterDatetime', 'encounterProvider', 'encounterLocation', 'diagnosis']) formFieldAdapters[type] = await getRegisteredFieldValueAdapter(type);
for (const type of ['form_field', 'date', 'js_expression', 'default_value']) formFieldValidators[type] = await getRegisteredValidator(type);

/**
 * Opens the real Immunization form, or another `schema`, for a new visit or a saved one, and hands back
 * what a user can do with it. Only the drawing on screen is left out.
 */
export async function openForm({ patient, history = [], historyDown = false, opened, editing, schema = raw }) {
  seen.length = 0;
  ObsAdapter.tearDown();
  const mode = editing ? 'edit' : 'enter';
  workspace.openedWindows = [{
    openedWorkspaces: [{ workspaceName: 'patient-form-entry-workspace', props: { encounterUuid: editing?.uuid ?? '' } }],
  }];
  // `patient.birthDate` is what FHIR gives. `storedBirthDate` is the full date in registration.
  globalThis.__openmrsFetch = (url) => (historyDown ? Promise.reject(new Error('offline')) : Promise.resolve({
    data: url.includes('/patient/') ? { person: { birthdate: patient.storedBirthDate ?? null } } : url.includes('/Immunization') ? { resourceType: 'Bundle', type: 'searchset', total: 0 } : { results: history },
  }));

  const processor = new EncounterFormProcessor(schema);
  const formJson = processor.prepareFormSchema(DefaultFormSchemaTransformer.transform(structuredClone(schema)));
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
    updateFormField: (item) => inGroup(item), setForm: () => {}, addInvalidField: () => {}, removeInvalidField: () => {},
  };
  const field = (id) => formFields.find((item) => item.id === id);
  // As updateFormField does: the save reads a row's answers from its group.
  const inGroup = (item) => {
    const group = field(item.meta.groupId);
    if (group) group.questions = group.questions.map((child) => (child.id === item.id ? item : child));
  };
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
    if (field(id).meta.submission) field(id).meta.submission.refused = false;
    if (!errors.length) formFieldAdapters[field(id).type].transformFieldValue(field(id), value, context);
    // Only with the rules of the image's patch (LE-675). The library as published drops the value.
    else refuseValue?.(field(id), value, context);
    handleFieldLogic(field(id), context);
    inGroup(field(id));
    await settle();
  };
  // As the Repeat component does for "Add Another Vaccine".
  const addRow = async (number = 1) => {
    const clone = cloneRepeatField(field('vaccine_administration'), null, number);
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
  // As the Repeat component does for "Remove" on a saved row.
  const removeRow = (number) => {
    const row = field(`vaccine_administration_${number}`);
    formFieldAdapters[row.type].transformFieldValue(row, null, context);
    row.meta.repeat = { ...row.meta.repeat, wasDeleted: true };
    for (const child of row.questions) {
      child.meta.repeat = { ...row.meta.repeat, wasDeleted: true };
      formFieldAdapters[child.type].transformFieldValue(child, null, context);
    }
    context.deletedFields.push(row);
    formFields.splice(formFields.indexOf(row), 1);
  };

  Object.assign(values, await processor.getInitialValues(context));
  hide();
  if (editing) {
    // As FormFieldRenderer does for each calculated field that opens with a value.
    for (const item of formFields) {
      const value = values[item.id];
      const blank = value === undefined || value === null || value === '';
      if (item.questionOptions.calculate?.calculateExpression && !blank && !item.meta.submission?.newValue) {
        formFieldAdapters[item.type].transformFieldValue(item, value, context);
      }
    }
  }

  const save = () => {
    hide();
    const errors = {};
    const saved = validateForm({
      ...context,
      addInvalidField: (item) => { errors[item.id] = item.meta.submission.errors[0].message; },
    });
    const warnings = {};
    for (const item of formFields.filter((one) => one.validators && !one.isHidden)) {
      const [warning] = validateFieldValue(item, values[item.id], formFieldValidators, {
        formFields, values: { ...values }, expressionContext: { patient: who, mode },
      }).warnings;
      if (warning) warnings[item.id] = warning.message;
    }
    const session = getMutableSessionProps(context);
    return {
      saved,
      errors,
      warnings,
      encounter: prepareEncounter(context, session.encounterDate, 'role-uuid', 'provider-uuid', 'location-uuid'),
    };
  };

  return { values, seen, field, enter, addRow, removeRow, save };
}
