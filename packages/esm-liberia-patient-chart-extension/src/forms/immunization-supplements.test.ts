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
    resolve(here, 'immunization-supplements.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const { yes, no, mnp, llin, quantity } = probe;

describe('Immunization form: micronutrient powder and nets', () => {
  it('uses only what the form engine provides, so any chart extension version can open it', () => {
    assert.deepEqual(probe.failedExpressions, []);
  });

  it('asks answers that the concepts allow, and reuses the ANC net question', () => {
    assert.deepEqual(probe.answers, {
      mnp_given: [mnp, [yes, no]],
      llin_given: [llin, [yes, no]],
      llin_quantity: [quantity, []],
    });
    assert.deepEqual(probe.concepts[mnp], { type: 'Coded', answers: [yes, no], low: '' });
    assert.deepEqual(probe.concepts[quantity], { type: 'Numeric', answers: [], low: '1' });
  });

  it('can be left blank and then saves nothing', () => {
    assert.equal(probe.blank.valid, true);
    assert.deepEqual(probe.blank.visible, ['mnp_given', 'llin_given']);
    assert.deepEqual(probe.blank.obs, []);
  });

  it('saves the powder, the net and the number of nets', () => {
    assert.equal(probe.given.valid, true);
    assert.deepEqual(probe.given.obs, [[mnp, yes], [llin, yes], [quantity, 2]]);
  });

  it('saves No without asking for a number', () => {
    assert.equal(probe.refused.valid, true);
    assert.deepEqual(probe.refused.visible, ['mnp_given', 'llin_given']);
    assert.deepEqual(probe.refused.obs, [[mnp, no], [llin, no]]);
  });

  it('needs a whole number of at least one when a net was given', () => {
    assert.deepEqual(probe.noQuantity.errors, { llin_quantity: 'Enter the number of nets given.' });
    for (const answer of [probe.zero, probe.half]) {
      assert.equal(answer.valid, false);
      assert.deepEqual(Object.keys(answer.errors), ['llin_quantity']);
    }
  });

  it('voids the saved number when the answer is corrected to No', () => {
    assert.equal(probe.corrected.valid, true);
    assert.ok(probe.corrected.obs.some((obs: string[]) => obs[0] === 'voided' && obs[1] === 'saved-llin_quantity'));
  });

  it('is hidden for adults, like the rest of the page', () => {
    assert.deepEqual(probe.adult.visible, []);
    assert.equal(probe.adult.valid, true);
  });
});
