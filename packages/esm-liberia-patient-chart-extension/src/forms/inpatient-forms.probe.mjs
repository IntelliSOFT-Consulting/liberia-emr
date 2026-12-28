import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const engine = '@openmrs/esm-form-engine-lib/dist';
// Loaded first: the validators and the registry import each other.
await import(`${engine}/registry/registry.js`);
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { EncounterDiagnosisAdapter } = await import(`${engine}/adapters/encounter-diagnosis-adapter.js`);
const { cloneRepeatField } = await import(`${engine}/components/repeat/helpers.js`);
const { prepareEncounter } = await import(`${engine}/processors/encounter/encounter-processor-helper.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { evalConditionalRequired } = await import(`${engine}/utils/form-helper.js`);
const { validateForm } = await import(`${engine}/provider/form-factory-helper.js`);
const { FieldValidator } = await import(`${engine}/validators/form-validator.js`);
const { DateValidator } = await import(`${engine}/validators/date-validator.js`);
const { ExpressionValidator } = await import(`${engine}/validators/js-expression-validator.js`);

const validators = { form_field: FieldValidator, date: DateValidator, js_expression: ExpressionValidator };
const adapters = { obs: ObsAdapter, diagnosis: EncounterDiagnosisAdapter };
const patient = { id: 'patient-uuid' };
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
const v = (key) => vars.get(`var.concept.${key}.uuid`);
const backend = join(packages, 'content-liberia-opd-ipd/configuration/backend_configuration');

function read(file) {
  return readFileSync(join(backend, file), 'utf8').replace(/\$\{([^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${file}: unresolved ${name}`);
    return vars.get(name);
  });
}

/** Fills a form as a user would, then runs the engine's own hide, required, validate and save steps. */
function fill(file, answers, stored = null) {
  const mode = stored ? 'edit' : 'enter';
  const raw = JSON.parse(read(`ampathforms/${file}`));
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const values = Object.fromEntries(fields.map((field) => [field.id, answers[field.id] ?? '']));
  const originals = new Map((stored?.obs ?? []).map((obs) => [obs.formFieldPath.replace('rfe-forms-', ''), obs]));
  for (const field of fields) {
    if (originals.has(field.id)) field.meta.initialValue.omrsObject = originals.get(field.id);
    if (adapters[field.type] && field.id in answers) {
      adapters[field.type].transformFieldValue(field, answers[field.id], { patient });
    }
  }
  for (const id of Object.keys(answers).filter((key) => /_\d+$/.test(key))) {
    const [base, index] = id.split('_');
    const clone = cloneRepeatField(fields.find((field) => field.id === base), null, Number(index));
    EncounterDiagnosisAdapter.transformFieldValue(clone, answers[id], { patient });
    fields.push(clone);
  }
  for (const field of fields) {
    const hide = field.hide?.hideWhenExpression;
    field.isHidden = hide ? evaluateExpression(hide, { value: field, type: 'field' }, fields, values, { patient, mode }) : false;
    field.isRequired = typeof field.required === 'object' ? evalConditionalRequired(field, fields, values) : field.required === true;
  }
  const invalid = [];
  const valid = validateForm({
    formFields: fields,
    formFieldValidators: validators,
    patient,
    sessionMode: mode,
    addInvalidField: (field) => invalid.push([field.id, field.meta.submission.errors[0].message]),
    updateFormField: () => {},
    methods: { getValues: () => values },
  });
  ObsAdapter.tearDown();
  const encounter = prepareEncounter(
    { patient, formJson: { uuid: 'form', encounterType: raw.encounter }, domainObjectValue: stored, formFields: fields, visit: null, deletedFields: [] },
    new Date('2026-12-26T08:00:00.000Z'),
    'role-uuid',
    'provider-uuid',
    'location-uuid',
  );
  return {
    valid,
    invalid,
    encounterType: encounter.encounterType,
    visible: fields.filter((field) => !field.isHidden).map((field) => field.id),
    obs: encounter.obs.map((o) => (o.voided ? { uuid: o.uuid, voided: true } : [o.formFieldPath.replace('rfe-forms-', ''), o.concept, o.value])),
    diagnoses: encounter.diagnoses.map((d) => [d.diagnosis.coded, d.rank, d.certainty]),
  };
}

const [ADMISSION, ROUND, SUMMARY] = ['inpatient_admission_form.json', 'ward_round_note.json', 'discharge_summary.json'];
const type = {
  home: v('ipd.discharge-home'),
  ama: v('ipd.discharge-ama'),
  transferred: v('ipd.discharge-transferred'),
  absconded: v('ipd.discharge-absconded'),
  died: v('ciel.disposition-died'),
};
const day = 24 * 60 * 60 * 1000;
const tomorrow = new Date(Date.now() + day);
const today = new Date(new Date().setHours(0, 0, 0, 0));

const homeWithCare = fill(SUMMARY, {
  dischargeType: type.home,
  conditionAtDischarge: v('ipd.condition-improved'),
  homeCareInstructions: 'Rest',
  followupDate: tomorrow,
});

process.stdout.write(
  JSON.stringify({
    text: [ADMISSION, ROUND, SUMMARY].map((file) => read(`ampathforms/${file}`)),
    mappings: read('metadatatermmappings/metadatatermmappings-opd-ipd.csv').trim().split('\n').slice(1).map((row) => row.split(',').slice(2)),
    types: Object.fromEntries(['admission', 'transfer', 'discharge', 'inpatient-note'].map((key) => [key, vars.get(`var.encountertypes.${key}.uuid`)])),
    encounterTypeRows: readFileSync(join(packages, 'content-common/configuration/backend_configuration/encountertypes/encountertypes-common.csv'), 'utf8'),
    disposition: v('ciel.disposition'),
    concepts: Object.fromEntries(['ipd.admission-reason', 'ipd.fluid-intake', 'ipd.fluid-output', 'ipd.fluid-period', 'ipd.nursing-note', 'ipd.discharge-type'].map((key) => [key, v(key)])),
    type,
    admission: {
      blank: fill(ADMISSION, {}),
      saved: fill(ADMISSION, { admissionReason: 'Severe malaria', admittingDiagnosis: 'malaria', otherAdmittingDiagnosis: 'anaemia', otherAdmittingDiagnosis_1: 'pneumonia' }),
    },
    round: {
      blank: fill(ROUND, {}),
      nurse: fill(ROUND, { nursingNote: 'Slept well' }),
      clinician: fill(ROUND, { assessment: 'Improving' }),
      noPeriod: fill(ROUND, { fluidIntake: 0 }),
      fluids: fill(ROUND, { fluidIntake: 1500, fluidOutput: 900, fluidPeriod: 24 }),
      badFluids: fill(ROUND, { fluidIntake: -5, fluidOutput: 10.5, fluidPeriod: 25 }),
    },
    summary: {
      blank: fill(SUMMARY, {}),
      ...Object.fromEntries(Object.entries(type).map(([key, dischargeType]) => [key, fill(SUMMARY, { dischargeType })])),
      transferredTo: fill(SUMMARY, { dischargeType: type.transferred, transferDestination: 'Referral hospital' }),
      diagnoses: fill(SUMMARY, { dischargeType: type.home, finalDiagnosis: 'malaria', otherFinalDiagnosis: 'anaemia' }),
      followupToday: fill(SUMMARY, { dischargeType: type.home, followupDate: today }),
      followupPast: fill(SUMMARY, { dischargeType: type.home, followupDate: new Date(Date.now() - 2 * day) }),
      homeWithCare,
      followupPastReopened: fill(
        SUMMARY,
        { dischargeType: type.home, followupDate: new Date(Date.now() - 2 * day) },
        { uuid: 'encounter-uuid', encounterProviders: [{ provider: { uuid: 'provider-uuid' } }], obs: [] },
      ),
      correctedToDied: fill(
        SUMMARY,
        { dischargeType: type.died },
        {
          uuid: 'encounter-uuid',
          encounterType: 'Inpatient Note',
          encounterProviders: [{ provider: { uuid: 'provider-uuid' } }],
          obs: homeWithCare.obs.map(([id, concept, value], i) => ({
            uuid: `obs-${i}`,
            formFieldPath: `rfe-forms-${id}`,
            concept: { uuid: concept },
            value: id === 'dischargeType' || id === 'conditionAtDischarge' ? { uuid: value } : value,
          })),
        },
      ),
    },
  }),
);
