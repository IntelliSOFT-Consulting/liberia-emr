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
    resolve(here, 'ncd-visit.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids = probe.ids;
const c = (name: string) => ids[`concept.${name}`];
const errorsOf = (run: { errors: Record<string, string> }) => Object.keys(run.errors).sort();

const ALWAYS = [
  'encounterDate',
  'visit_kind',
  'ncd_conditions',
  'vitals_note',
  'tobacco_use',
  'alcohol_use',
  'diet',
  'physical_activity',
];
const HYPERTENSION = ['repeat_systolic', 'repeat_diastolic', 'hypertension_stage', 'hypertension_control'];
const DIABETES = ['diabetes_type', 'hba1c', 'foot_exam_date', 'diabetes_control'];
const PLAN = ['plan', 'next_visit_date'];
const LIFESTYLE = ['alcohol_use', 'diet', 'physical_activity', 'tobacco_use'];

describe('NCD Visit in the pinned form engine', () => {
  it('asks only about the conditions chosen', () => {
    assert.deepEqual(probe.blank.visible, [...ALWAYS, ...PLAN]);
    assert.deepEqual(probe.firstHypertension.visible, [...ALWAYS, ...HYPERTENSION, 'eye_exam_date', ...PLAN]);
    assert.deepEqual(probe.firstDiabetes.visible, [...ALWAYS, ...DIABETES, 'eye_exam_date', ...PLAN]);
    assert.deepEqual(probe.followUpBoth.visible, [...ALWAYS, ...HYPERTENSION, ...DIABETES, 'eye_exam_date', ...PLAN]);
  });

  it('asks for an examination finding once there is a date, and for details if it is abnormal', () => {
    assert.ok(probe.footDated.visible.includes('foot_exam_finding'));
    assert.ok(!probe.footDated.visible.includes('foot_exam_detail'));
    assert.deepEqual(errorsOf(probe.footDated), ['foot_exam_finding']);
    assert.ok(probe.eyeAbnormal.visible.includes('eye_exam_detail'));
    assert.deepEqual(probe.eyeAbnormal.errors, {});
  });

  it('does not offer gestational diabetes for a man', () => {
    const gestational = c('ciel.gestational-diabetes');
    assert.ok(probe.diabetes.diabetesTypes.includes(gestational));
    assert.equal(probe.male.length, 3);
    assert.ok(!probe.male.includes(gestational));
  });

  it('requires history at the first assessment and control at follow-up', () => {
    assert.deepEqual(errorsOf(probe.blank), ['ncd_conditions', 'visit_kind']);
    assert.deepEqual(errorsOf(probe.firstHypertension), LIFESTYLE);
    assert.deepEqual(errorsOf(probe.firstDiabetes), [...LIFESTYLE, 'diabetes_type'].sort());
    assert.deepEqual(errorsOf(probe.followUpBoth), ['diabetes_control', 'hypertension_control']);
    assert.deepEqual(probe.hypertension.errors, {});
    assert.deepEqual(probe.diabetes.errors, {});
  });

  it('refuses half a blood pressure, future examinations and a next visit in the past', () => {
    const { errors } = probe;
    assert.deepEqual(Object.keys(errors.systolicOnly), ['repeat_diastolic']);
    assert.deepEqual(Object.keys(errors.diastolicOnly), ['repeat_systolic']);
    assert.deepEqual(Object.keys(errors.reversed), ['repeat_diastolic']);
    assert.deepEqual(Object.keys(errors.futureFoot), ['foot_exam_date']);
    assert.deepEqual(Object.keys(errors.nextDatePast), ['next_visit_date']);
  });

  it('saves every answer on its concept, and repeats blood pressure on the Triage concepts', () => {
    assert.deepEqual(probe.complete.errors, {});
    const saved = Object.fromEntries(
      probe.complete.obs.map(([id, concept, value]: [string, string, unknown]) => [id, [concept, value]]),
    );
    assert.equal(probe.complete.obs.filter(([id]: [string]) => id === 'ncd_conditions').length, 2);
    assert.deepEqual(saved.repeat_systolic, [c('ciel.systolic-bp'), 158]);
    assert.deepEqual(saved.repeat_diastolic, [c('ciel.diastolic-bp'), 96]);
    assert.deepEqual(saved.hba1c, [c('ciel.hba1c'), 7.2]);
    assert.deepEqual(saved.hypertension_control, [c('ncd.hypertension-control'), c('ncd.not-controlled')]);
    assert.deepEqual(saved.diabetes_control, [c('ncd.diabetes-control'), c('ncd.controlled')]);
    assert.equal(saved.plan[0], c('treatment-plan'));
  });
});

describe('NCD Visit content', () => {
  it('names every concept by variable and offers only answers its concept has', () => {
    assert.ok(probe.rawConcepts.length > 0);
    for (const concept of probe.rawConcepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(probe.hardCodedUuid, false);
    for (const [concept, answers] of Object.entries(probe.conceptAnswers)) {
      assert.deepEqual(probe.answers[concept], answers, concept);
    }
  });

  // DT.NCD.1 to 5 are only proposed, and the visit intervals are not agreed.
  it('has no target, stage threshold, dose or interval', () => {
    assert.deepEqual(probe.calculated, []);
    assert.equal(probe.warnings, false);
    for (const rule of probe.rules) {
      assert.doesNotMatch(rule.replace(/HbA1c/g, ''), /\d/, rule);
    }
    // Entry limits: the ones Triage uses for blood pressure, and what a percentage can be.
    assert.deepEqual(probe.limits, [
      ['repeat_systolic', '0', '250'],
      ['repeat_diastolic', '0', '150'],
      ['hba1c', '0', '100'],
    ]);
    for (const name of ['veryHigh', 'highHba1c', 'nextDateFar']) assert.deepEqual(probe.errors[name], {}, name);
  });

  it('does not ask again for weight, height or blood sugar', () => {
    const asked = Object.values(probe.complete.obs).map(([, concept]: [string, string]) => concept);
    const all = probe.rawConcepts.map((token: string) => ids[token.slice(6, -6)]);
    for (const name of ['5089', '5090', '887', '1458']) {
      const uuid = name.padEnd(36, 'A');
      assert.ok(!all.includes(uuid) && !asked.includes(uuid), name);
    }
  });

  // An observation on this concept books an Outpatient Department appointment. There is no NCD service.
  it('does not save the next visit on the concept that books an appointment', () => {
    assert.equal(probe.bookingConcept, c('ciel.return-visit-date'));
    const next = probe.complete.obs.find(([id]: [string]) => id === 'next_visit_date');
    assert.equal(next[1], c('ncd.next-visit-date'));
    assert.notEqual(next[1], probe.bookingConcept);
  });

  it('is on the forms menu and saves on its own encounter type', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Non-communicable Diseases').forms, [probe.form.name]);
    assert.deepEqual(probe.encounterTypes, [probe.form.encounter]);
  });

  it('has a programme that starts in care and ends lost, transferred or died', () => {
    assert.deepEqual(probe.program, [ids['program.ncd']]);
    assert.deepEqual(probe.states, [
      [ids['workflowstate.ncd.in-care'], c('ncd.state-in-care'), 'true', 'false'],
      [ids['workflowstate.ncd.lost-to-follow-up'], c('national.lost-to-follow-up'), 'false', 'true'],
      [ids['workflowstate.ncd.transferred-out'], c('ncd.state-transferred-out'), 'false', 'true'],
      [ids['workflowstate.ncd.died'], c('ciel.deceased'), 'false', 'true'],
    ]);
  });
});
