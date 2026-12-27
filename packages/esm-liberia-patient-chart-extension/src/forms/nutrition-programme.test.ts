import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const result = spawnSync(
  process.execPath,
  [
    '--experimental-strip-types',
    '--import',
    resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    resolve(here, 'nutrition-programme.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids = probe.ids;
const state = (name: string) => ids[`workflowstate.nutrition.${name}`];
const ARMS = ['outpatient', 'supplementary', 'inpatient'].map(state);
const EXITS = ['cured', 'defaulted', 'died', 'non-response', 'transferred'];
const NONE = '1107AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

describe('nutrition programme', () => {
  it('starts in a treatment arm and ends in an outcome', () => {
    assert.deepEqual(
      probe.states.map((s: { uuid: string; initial: string; terminal: string }) => [s.uuid, s.initial, s.terminal]),
      [...ARMS.map((uuid) => [uuid, 'true', 'false']), ...EXITS.map((name) => [state(name), 'false', 'true'])],
    );
    assert.ok(probe.states.every((s: { workflow: string }) => s.workflow === ids['workflow.nutrition-treatment']));
  });

  it('offers admission until it is recorded, then follow-up, to either sex', () => {
    const rule = probe.episodeRules.find((r: { program: string }) => r.program === ids['program.nutrition']);
    assert.deepEqual(rule.initialForms, [ids['form.nutrition-admission']]);
    assert.deepEqual(rule.followUpForms, [ids['form.nutrition-followup']]);
    for (const form of [...rule.initialForms, ...rule.followUpForms]) {
      assert.ok(!probe.femaleOnly.includes(form));
    }
  });

  it('asks only for states of the workflow and answers of the concept', () => {
    assert.deepEqual(probe.admission.male.questions.treatment_status.answers, ARMS);
    assert.deepEqual(probe.routine.questions.treatment_status.answers, [...ARMS, ...EXITS.map(state)]);
    for (const form of [probe.admission.male, probe.routine]) {
      for (const [id, question] of Object.entries<{ concept: string; answers: string[] }>(form.questions)) {
        if (id !== 'treatment_status') {
          assert.deepEqual(question.answers, probe.conceptAnswers[question.concept], id);
        }
      }
    }
  });
});

describe('Nutrition Admission', () => {
  for (const sex of ['male', 'female']) {
    it(`saves the measurements and sets the arm for a ${sex} child`, () => {
      const saved = probe.admission[sex];
      assert.deepEqual(saved.errors, {});
      assert.equal(saved.valid, true);
      assert.deepEqual(saved.programs, [{ uuid: 'enrolment-uuid', states: [state('outpatient')] }]);
      const concepts = saved.obs.map(([concept]: [string]) => concept);
      assert.deepEqual(concepts, [
        '5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
        '5090AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
        '1343AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
        ids['concept.nutrition.oedema-grade'],
        ids['concept.nutrition.admission-criterion'],
        ids['concept.nutrition.admission-criterion'],
        ids['concept.nutrition.appetite-test'],
        ids['concept.nutrition.medical-complications'],
        ids['concept.nutrition.rutf-sachets-given'],
        '5096AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA',
      ]);
    });
  }

  it('shows the z-score from the WHO tables, which differ by sex', () => {
    const { male, female } = probe.admission;
    assert.ok(male.whz < -3 && male.whz > -5, String(male.whz));
    assert.notEqual(male.whz, female.whz);
  });

  it('requires the assessment, not the height or the next visit', () => {
    assert.deepEqual(Object.keys(probe.admissionMissing.errors).sort(), [
      'admission_criterion',
      'appetite_test',
      'medical_complications',
      'muac',
      'oedema_grade',
      'rutf_sachets_given',
      'treatment_status',
      'weight',
    ]);
    assert.equal(probe.admissionNoHeight.valid, true);
    assert.equal(probe.admissionNoHeight.whz, null);
  });

  it('applies no admission threshold, and refuses a MUAC typed in millimetres', () => {
    assert.equal(probe.admissionLargeMuac.valid, true);
    assert.deepEqual(Object.keys(probe.admissionMillimetres.errors), ['muac']);
  });

  it('asks which complications were found, and refuses a next visit in the past', () => {
    assert.ok(!probe.admission.male.visible.includes('medical_complications_detail'));
    assert.deepEqual(Object.keys(probe.admissionComplicated.errors), ['medical_complications_detail']);
    assert.deepEqual(Object.keys(probe.admissionPastVisit.errors), ['next_visit']);
  });

  // Why enrolment comes first. The engine cannot create a first enrolment from a state question.
  it('cannot be saved for a child with no enrolment at all', () => {
    assert.equal(probe.neverEnrolled.programs, 'TypeError');
  });
});

describe('Nutrition Follow-up and Discharge', () => {
  it('opens on the current arm and leaves the programme alone when it is unchanged', () => {
    assert.equal(probe.routine.opened, state('outpatient'));
    assert.equal(probe.routine.valid, true);
    assert.deepEqual(probe.routine.programs, []);
  });

  it('moves the child to another arm', () => {
    assert.deepEqual(probe.moved.programs, [{ uuid: 'enrolment-uuid', states: [state('inpatient')] }]);
  });

  it('writes the outcome to the programme and never to an observation', () => {
    for (const name of EXITS) {
      const exit = probe.exits[name];
      assert.deepEqual(exit.programs, [{ uuid: 'enrolment-uuid', states: [state(name)] }], name);
      assert.deepEqual(exit.obs, probe.routine.obs, name);
      assert.equal(exit.visible.includes('died_note'), name === 'died', name);
    }
  });

  it('needs no measurements for a child who defaulted or died', () => {
    assert.deepEqual(probe.absent.defaulted, {});
    assert.deepEqual(probe.absent.died, {});
    for (const name of ['cured', 'non-response', 'transferred']) {
      assert.deepEqual(Object.keys(probe.absent[name]).sort(), ['muac', 'oedema_grade', 'rutf_sachets_given', 'weight'], name);
    }
  });

  it('cannot change the programme when an old visit is edited', () => {
    assert.ok(!probe.editAfterExit.visible.includes('treatment_status'));
    assert.ok(probe.editAfterExit.visible.includes('treatment_status_note'));
    assert.deepEqual(probe.editAfterExit.programs, []);
    // A visit that recorded a default or a death has no measurements and must still be editable.
    assert.deepEqual(probe.editDefaulter.errors, {});
  });

  it('saves the measurements', () => {
    assert.deepEqual(probe.routine.obs[0], ['5089AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA', 7.4]);
    assert.ok(probe.routine.obs.some(([, value]: [string, unknown]) => value === NONE));
  });
});
