import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const engine = '@openmrs/esm-form-engine-lib/dist';
const { DefaultFormSchemaTransformer } = await import(`${engine}/transformers/default-schema-transformer.js`);
const { EncounterDiagnosisAdapter } = await import(`${engine}/adapters/encounter-diagnosis-adapter.js`);
const { ObsAdapter } = await import(`${engine}/adapters/obs-adapter.js`);
const { cloneRepeatField } = await import(`${engine}/components/repeat/helpers.js`);
const { prepareEncounter, hydrateRepeatField } = await import(
  `${engine}/processors/encounter/encounter-processor-helper.js`
);
const { evaluateHide } = await import(`${engine}/utils/form-helper.js`);
const { evaluateExpression } = await import(`${engine}/utils/expression-runner.js`);
const { ConceptDataSource } = await import(`${engine}/datasources/concept-data-source.js`);

const adapters = { obs: ObsAdapter, obsGroup: ObsAdapter, diagnosis: EncounterDiagnosisAdapter };
const patient = { id: 'patient-uuid' };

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

function load(file) {
  const path = join(root, 'content-packages/content-liberia-opd-ipd/configuration/backend_configuration/ampathforms', file);
  const text = readFileSync(path, 'utf8').replace(/\$\{([^}]+)\}/g, (_token, name) => {
    if (!vars.has(name)) throw new Error(`${file}: unresolved ${name}`);
    return vars.get(name);
  });
  const raw = JSON.parse(text);
  const layout = raw.pages.map((page) => [page.label, page.sections.flatMap((s) => s.questions.map((q) => q.id))]);
  const form = DefaultFormSchemaTransformer.transform(structuredClone(raw));
  const fields = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
  const all = fields.flatMap((item) => [item, ...(item.questions ?? [])]);
  return { raw, layout, fields, all, field: (id) => all.find((item) => item.id === id) };
}

function encounterFrom(form, fields, stored = null, deletedFields = []) {
  ObsAdapter.tearDown();
  return prepareEncounter(
    {
      patient,
      formJson: { uuid: form.raw.uuid, encounterType: form.raw.encounter },
      domainObjectValue: stored,
      formFields: fields,
      visit: null,
      deletedFields,
    },
    new Date('2026-12-26T08:00:00.000Z'),
    'role-uuid',
    'provider-uuid',
    'location-uuid',
  );
}

const set = (field, value) => adapters[field.type].transformFieldValue(field, value, { patient });
const slim = (diagnoses) =>
  (diagnoses ?? []).map((d) => ({
    uuid: d.uuid,
    coded: d.diagnosis?.coded,
    rank: d.rank,
    certainty: d.certainty,
    path: d.formFieldPath,
    voided: d.voided,
  }));

// New encounter: one primary and two other diagnoses, fever and a positive RDT.
const entered = load('opd_consultation_form.json');
const other = entered.field('otherDiagnosis');
const secondOther = cloneRepeatField(other, null, 1);
set(entered.field('primaryDiagnosis'), 'malaria');
set(other, 'anaemia');
set(secondOther, 'pneumonia');
set(entered.field('fever'), vars.get('var.concept.ciel.yes.uuid'));
set(entered.field('malariaRdt'), vars.get('var.concept.ciel.703.uuid'));
const created = encounterFrom(entered, [...entered.fields, secondOther]);

const empty = load('opd_consultation_form.json');
const blank = encounterFrom(empty, empty.fields);

// Reopened encounter: every diagnosis returns to its own question; one changes and one is removed.
const stored = {
  uuid: 'encounter-uuid',
  encounterProviders: [{ provider: { uuid: 'provider-uuid' } }],
  obs: [],
  orders: [],
  diagnoses: created.diagnoses.map((d, i) => ({ ...d, uuid: `dx-${i}`, voided: false, diagnosis: { coded: { uuid: d.diagnosis.coded } } })),
};
EncounterDiagnosisAdapter.tearDown();
const reopened = load('opd_consultation_form.json');
const context = { domainObjectValue: stored, formFieldAdapters: adapters, patient };
const values = {};
for (const id of ['primaryDiagnosis', 'otherDiagnosis']) {
  values[id] = await EncounterDiagnosisAdapter.getInitialValue(reopened.field(id), stored, context);
}
const repeats = await hydrateRepeatField(reopened.field('otherDiagnosis'), stored, values, context);
set(reopened.field('primaryDiagnosis'), 'typhoid');
set(repeats[0], null);
const edited = encounterFrom(reopened, reopened.fields, stored, repeats);

// Search: what the browser asks for, and what it keeps from a mixed reply.
const diagnosisClass = vars.get('var.conceptclass.diagnosis.uuid');
const searches = [];
globalThis.__openmrsFetch = async (url) => {
  searches.push(url);
  return {
    data: {
      results: [
        { uuid: 'malaria', display: 'Malaria', conceptClass: { uuid: diagnosisClass } },
        { uuid: 'rdt', display: 'Rapid test for malaria', conceptClass: { uuid: 'test-class' } },
      ],
    },
  };
};
const datasource = (id) => entered.field(id).questionOptions.datasource;
const found = {};
for (const id of ['primaryDiagnosis', 'otherDiagnosis']) {
  found[id] = (await new ConceptDataSource().fetchData('malaria', datasource(id).config)).map((c) => c.uuid);
}

// Outcome: a death saves as an observation at the encounter, and only then does the next step show.
const outcome = load('opd_consultation_form.json');
const died = vars.get('var.concept.ciel.disposition-died.uuid');
const nextStepHidden = (value) => {
  const node = { value: outcome.field('diedNextStep'), type: 'field' };
  evaluateHide(node, outcome.all, { outcomeDisposition: value }, 'enter', patient, evaluateExpression, () => {});
  return node.value.isHidden;
};
const hidden = {
  blank: nextStepHidden(''),
  discharged: nextStepHidden(vars.get('var.concept.ciel.disposition-discharge.uuid')),
  died: nextStepHidden(died),
};
set(outcome.field('outcomeDisposition'), died);
const death = encounterFrom(outcome, outcome.fields);

const triage = load('triage_form.json');
const describe = (form, id) => ({
  concept: form.field(id).questionOptions.concept,
  answers: form.field(id).questionOptions.answers.map((a) => [a.label, a.concept]),
  required: form.field(id).required ?? false,
});

process.stdout.write(
  JSON.stringify({
    layout: entered.layout,
    rendering: ['primaryDiagnosis', 'otherDiagnosis'].map((id) => [
      entered.field(id).questionOptions.rendering,
      entered.field(id).questionOptions.isSearchable,
      datasource(id).name,
    ]),
    created: slim(created.diagnoses),
    createdObs: created.obs.map((o) => [o.concept, o.value]),
    blank: { diagnoses: blank.diagnoses, obs: blank.obs },
    outcome: {
      version: outcome.raw.version,
      answers: outcome.field('outcomeDisposition').questionOptions.answers.map((a) => [a.label, a.concept]),
      hidden,
      text: outcome.field('diedNextStep').value.join(' '),
      obs: death.obs.map((group) => [group.concept, group.groupMembers.map((o) => [o.concept, o.value])]),
      location: death.location,
    },
    reopened: { ...values },
    edited: slim(edited.diagnoses),
    found,
    searches,
    questions: { triage: [describe(triage, 'fever'), describe(triage, 'malariaRdt')], opd: [describe(entered, 'fever'), describe(entered, 'malariaRdt')] },
  }),
);
