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
    resolve(here, 'cancer-screening.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const RESULTS = ['via_result', 'pap_smear_result', 'hpv_test_result'];
const shownResults = (key: string) => probe.visible[key].filter((id: string) => RESULTS.includes(id));

describe('Cervical and Breast Cancer Screening in the pinned form engine', () => {
  it('asks for a result only for the methods selected', () => {
    assert.deepEqual(shownResults('blank'), []);
    assert.deepEqual(shownResults('notDone'), []);
    assert.deepEqual(shownResults('via'), ['via_result']);
    assert.deepEqual(shownResults('papAndHpv'), ['pap_smear_result', 'hpv_test_result']);
  });

  it('does not require a Pap smear or HPV result, an HIV status or a next date', () => {
    assert.deepEqual(probe.required, [
      'encounterDate',
      'reason_for_screening',
      'pregnant_now',
      'cervical_screening_method',
      'via_result',
      'clinical_breast_exam_result',
      'follow_up_action',
    ]);
  });

  it('refuses contradictory selections and a next date before the screening date', () => {
    const { errors } = probe;
    for (const key of ['viaOnly', 'notDoneOnly', 'noneOnly', 'nextDateFuture']) {
      assert.deepEqual(errors[key], [], key);
    }
    for (const key of ['viaAndNotDone', 'noneAndReferral', 'nextDatePast']) {
      assert.equal(errors[key].length, 1, key);
    }
  });

  it('saves coded observations, one per method', () => {
    const { via, hpv, suspicious, normal, referred, first, no } = probe.expected;
    assert.deepEqual(probe.saved, [
      ['reason_for_screening', first],
      ['pregnant_now', no],
      ['cervical_screening_method', via],
      ['cervical_screening_method', hpv],
      ['via_result', suspicious],
      ['clinical_breast_exam_result', normal],
      ['follow_up_action', referred],
    ]);
  });

  it('has no age rule: the national screening age is not settled', () => {
    assert.equal(probe.usesAge, false);
  });

  // The Td vaccination gate reads any non-trimester value of CIEL 5272 as "no confirmed pregnancy".
  it('does not write the pregnancy status the Td vaccination gate reads', () => {
    assert.equal(probe.concepts.includes(probe.pregnancyStatus), false);
  });
});
