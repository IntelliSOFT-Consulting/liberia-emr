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
    resolve(here, 'emergency-assessment.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string) => probe.ids[`concept.${name}`];
const saved = (run: { obs: Array<[string, string, unknown]> }) =>
  Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));

const ALWAYS = [
  'treat_first',
  'encounterDate',
  'emergency_signs',
  'treatment_log',
  'emergency_cause',
  'outcome_note',
  'ended_time',
  'emergency_outcome',
];
const INJURY = ['injury_mechanism', 'injury_place', 'injury_details'];
const EXPOSURE = ['agent_details', 'exposure_date', 'exposure_time'];
const extra = (visible: string[]) => visible.filter((id) => !ALWAYS.includes(id));

describe('Emergency Assessment in the pinned form engine', () => {
  it('can be saved with nothing but the date and time, which are filled in', () => {
    assert.deepEqual(probe.required, ['encounterDate']);
    assert.deepEqual(probe.blank.errors, {});
    assert.deepEqual(probe.blank.visible, ALWAYS);
    assert.deepEqual(probe.blank.obs, []);
  });

  // Without the calculate expression the engine sends no time, and the server records the time of saving.
  it('saves the time shown, keeps it on an edit, and takes a correction', () => {
    assert.equal(probe.blank.encounterDate, probe.opened);
    assert.equal(probe.finished.encounterDate, '2026-12-26T07:40:00.000Z');
    assert.equal(probe.correctedDate, '2026-12-26T07:10:00.000Z');
  });

  it('asks about an injury, a bite or poisoning only when chosen', () => {
    assert.deepEqual(extra(probe.injury), INJURY);
    assert.deepEqual(extra(probe.bite), ['bite_type', ...EXPOSURE]);
    assert.deepEqual(extra(probe.poisoning), ['poison_type', ...EXPOSURE]);
  });

  it('needs an outcome once the emergency has ended, and no future exposure', () => {
    assert.deepEqual(Object.keys(probe.endedWithoutOutcome), ['emergency_outcome']);
    assert.deepEqual(Object.keys(probe.futureExposure), ['exposure_date']);
  });

  it('saves every answer on its concept', () => {
    assert.deepEqual(probe.full.errors, {});
    const obs = saved(probe.full);
    assert.equal(probe.full.obs.filter(([id]: [string]) => id === 'emergency_signs').length, 2);
    assert.equal(probe.full.obs.filter(([id]: [string]) => id === 'emergency_cause').length, 3);
    assert.deepEqual(obs.treatment_log, [c('emergency.treatment-log'), '10:05 oxygen by mask, Nurse A.\n10:10 fluids, PA B.']);
    assert.deepEqual(obs.injury_mechanism, [c('emergency.injury-mechanism'), c('ciel.118350')]);
    assert.deepEqual(obs.exposure_date, [c('emergency.exposure-date'), '2026-12-25']);
    assert.deepEqual(obs.exposure_time, [c('emergency.exposure-time'), '21:30']);
    assert.deepEqual(obs.ended_time, [c('emergency.ended-time'), '11:15']);
    assert.deepEqual(obs.emergency_outcome, [c('emergency.outcome'), c('ciel.disposition-admit')]);
  });

  it('can be finished later without changing what was saved', () => {
    assert.equal(probe.finished.reopened.treatment_log, '10:05 oxygen by mask, Nurse A.');
    assert.deepEqual(probe.finished.errors, {});
    assert.deepEqual(probe.finished.obs.map(([id]: [string]) => id), ['ended_time', 'emergency_outcome']);
    assert.deepEqual(probe.reopenedFull.obs, []);
    assert.deepEqual(probe.reopenedFull.errors, {});
  });

  it('removes the injury answers when the injury is taken off', () => {
    assert.deepEqual(probe.notInjury, [
      ['stored-emergency_cause', 'voided'],
      ['stored-injury_details', 'voided'],
    ]);
  });

  // Why the treatment log is one text box. If the second assertion fails after an engine upgrade, the
  // engine no longer mixes rows, and a new form version can use a repeating entry (emergency.md).
  it('does not repeat a group, because the engine shows the dose of row 2 in row 1', () => {
    assert.ok(!probe.renderings.includes('repeating'));
    assert.deepEqual(probe.repeatingGroup, [
      ['Oxygen', 'Dose of row 2'],
      ['Diazepam', 'Dose of row 2'],
    ]);
  });
});

describe('Emergency Assessment content', () => {
  it('says what the outcome does not do', () => {
    assert.deepEqual(extra(probe.home.visible), []);
    assert.deepEqual(extra(probe.admitted.visible), ['admitted_next_step']);
    assert.deepEqual(extra(probe.referred.visible), ['referred_next_step']);
    assert.deepEqual(extra(probe.died.visible), ['died_next_step']);
    assert.match(probe.notes.admitted_next_step, /does not admit the patient/);
    assert.match(probe.notes.referred_next_step, /does not refer the patient/);
    assert.match(probe.notes.died_next_step, /does not mark the patient as deceased.*Mark patient deceased/);
  });

  // emrapi can read a disposition as a ward request, so the outcome has a question of its own.
  it('does not save an inpatient disposition or the triage signs question', () => {
    const asked = probe.concepts.map((token: string) => probe.ids[token.slice(6, -6)]);
    assert.ok(!asked.includes(c('ciel.disposition')));
    assert.ok(!asked.includes(c('red-emergency-signs-coded')));
  });

  // The engine finds a missing answer by its concept, so two questions must never share one.
  it('gives every question its own concept, by variable, with only the answers it has', () => {
    for (const concept of probe.concepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(new Set(probe.concepts).size, probe.concepts.length);
    assert.equal(probe.hardCodedUuid, false);
    assert.ok(Object.keys(probe.answers).length > 0);
    assert.deepEqual(probe.answers, probe.conceptAnswers);
    assert.equal(probe.datatypes[c('emergency.exposure-time')], 'Time');
    assert.equal(probe.datatypes[c('emergency.ended-time')], 'Time');
  });

  it('has no dose, threshold or advice', () => {
    assert.deepEqual(probe.calculated, ['encounterDate']);
    for (const line of probe.wording) assert.doesNotMatch(line, /\d/, line);
  });

  it('is on the forms menu and saves on its own encounter type', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Emergency').forms, [probe.form.name]);
    assert.deepEqual(probe.encounterTypes, [probe.form.encounter]);
  });
});
