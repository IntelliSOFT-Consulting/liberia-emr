import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const FEVER = '6772bb93-42bc-4631-a1ca-c392e4bc1792';
const RDT = '1643AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const YES = '1065AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const NO = '1066AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const POSITIVE = '703AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const NEGATIVE = '664AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
const INDETERMINATE = '1138AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

const result = spawnSync(
  process.execPath,
  [
    '--experimental-strip-types',
    '--import',
    resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    resolve(here, 'opd-diagnosis.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);

describe('OPD diagnosis in the pinned form engine', () => {
  it('asks for the diagnosis after the examination and before the disposition', () => {
    assert.deepEqual(probe.layout.slice(-3).map(([label]: [string]) => label), [
      'Systemic Examination',
      'Tests and Diagnosis',
      'Plan and Disposition',
    ]);
    assert.deepEqual(probe.layout.at(-2)[1], ['malariaRdt', 'primaryDiagnosis', 'otherDiagnosis']);
    assert.deepEqual(probe.layout.at(-1)[1], ['nonPharmAdvice', 'followup_group', 'disposition_group', 'diedNextStep']);
  });

  it('saves one primary and several other diagnoses as encounter diagnoses', () => {
    assert.deepEqual(probe.created, [
      { coded: 'malaria', rank: 1, certainty: 'PROVISIONAL', path: 'rfe-forms-primaryDiagnosis' },
      { coded: 'anaemia', rank: 2, certainty: 'PROVISIONAL', path: 'rfe-forms-otherDiagnosis' },
      { coded: 'pneumonia', rank: 2, certainty: 'PROVISIONAL', path: 'rfe-forms-otherDiagnosis_1' },
    ]);
  });

  it('saves nothing when the new questions are left blank', () => {
    assert.deepEqual(probe.blank, { diagnoses: [], obs: [] });
  });

  it('puts each saved diagnosis back in its own question, then edits one and voids one', () => {
    assert.deepEqual(probe.reopened, {
      primaryDiagnosis: 'malaria',
      otherDiagnosis: 'anaemia',
      otherDiagnosis_1: 'pneumonia',
    });
    assert.deepEqual(probe.edited, [
      { uuid: 'dx-0', coded: 'typhoid', rank: 1, certainty: 'PROVISIONAL', path: 'rfe-forms-primaryDiagnosis' },
      { uuid: 'dx-2', voided: true },
    ]);
  });

  // REST ignores `class` when the search also sends `q`, so the engine must filter the reply itself.
  // It does that only when conceptClasses is an array.
  it('offers only concepts of class Diagnosis', () => {
    assert.deepEqual(probe.found, { primaryDiagnosis: ['malaria'], otherDiagnosis: ['malaria'] });
  });
});

describe('OPD death outcome (v2.4)', () => {
  const DIED = '159AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

  it('adds Died after the three outcomes of v2.3', () => {
    assert.equal(probe.outcome.version, '2.4');
    assert.deepEqual(probe.outcome.answers, [
      ['Discharged', '2537896a-7d27-4c71-8e93-4c265ffa5954'],
      ['Admitted', '77eafb3f-58d3-4397-a6dc-d2c06e9062f3'],
      ['Referred', 'dc98ea48-66e9-4b2a-8533-3833f8200d06'],
      ['Died', DIED],
    ]);
  });

  it('saves the death on the encounter, with its location', () => {
    assert.deepEqual(probe.outcome.obs, [
      ['ff5e39be-0b06-48aa-9c5e-2d834c32d9d7', [['ce085d74-323c-4c9a-9fdf-051de81dd020', DIED]]],
    ]);
    assert.equal(probe.outcome.location, 'location-uuid');
  });

  it('tells the provider to mark the patient deceased, only when the outcome is Died', () => {
    assert.deepEqual(probe.outcome.hidden, { blank: true, discharged: true, died: false });
    assert.match(probe.outcome.text, /does not mark the patient as deceased.*Mark patient deceased/);
  });
});

describe('fever and point-of-care malaria test', () => {
  for (const form of ['triage', 'opd']) {
    it(`are optional coded questions on ${form}`, () => {
      assert.deepEqual(probe.questions[form], [
        { concept: FEVER, answers: [['Yes', YES], ['No', NO]], required: false },
        {
          concept: RDT,
          answers: [['Positive', POSITIVE], ['Negative', NEGATIVE], ['Indeterminate', INDETERMINATE]],
          required: false,
        },
      ]);
    });
  }

  it('save as coded observations', () => {
    assert.deepEqual(probe.createdObs, [[FEVER, YES], [RDT, POSITIVE]]);
  });
});
