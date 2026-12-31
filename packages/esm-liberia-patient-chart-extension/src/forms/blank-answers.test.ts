import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

/** LE-676: an emptied number is no answer, in the real forms and the number field of the pinned form engine. */
type Sent = Record<string, unknown>;
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  sent: Sent;
  values: Record<string, unknown>;
}
type Probe = Record<'number', Record<string, Run>>;

const here = dirname(fileURLToPath(import.meta.url));

/** The library as published, or with the rules of the image's patches. */
function probe(patched: boolean): Probe {
  const result = spawnSync(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    ...(patched ? ['--import', resolve(here, '../immunizations/form-engine-reopened-rows.mjs')] : []),
    resolve(here, 'blank-answers.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
  return JSON.parse(result.stdout);
}

const published = probe(false);
const out = probe(true);
const saves = (run: Run, sent: Sent) => assert.deepEqual([run.saved, run.errors, run.sent], [true, {}, sent]);
const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);

describe('a number that is typed and cleared on the Triage form', () => {
  const { number } = out;

  it('is saved as 0 in the engine as published', () => {
    assert.equal(published.number.emptied.saved, true);
    assert.equal(published.number.emptied.sent.weight, 0);
    assert.equal(published.number.editedMandatory.sent.weight, 0);
  });

  it('blocks the save when it is mandatory', () => {
    assert.equal(number.complete.saved, true);
    assert.equal(number.complete.sent.weight, 12);
    refuses(number.emptied, { weight: 'Field is mandatory' });
    assert.equal('weight' in number.emptied.sent, false);
    refuses(number.editedMandatory, { weight: 'Field is mandatory' });
  });

  it('is not saved when it is optional, and a saved one is voided', () => {
    assert.equal(number.optional.saved, true);
    assert.equal('muac' in number.optional.sent, false);
    saves(number.edited, { muac: 'voided' });
  });

  it('leaves no calculated score or BMI', () => {
    assert.equal(number.complete.values.whz, -0.59);
    assert.equal(number.emptied.values.whz, null);
    assert.equal(number.editedMandatory.values.bmi, null);
    assert.equal(number.editedMandatory.sent.bmi, 'voided');
  });

  it('is still 0 when 0 is typed', () => {
    assert.equal(number.optional.sent.pain_score, 0);
    saves(number.editedToZero, { pain_score: 0 });
  });
});
