import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { isBirthDateEstimated } from './hpv.ts';

/** LE-681: HPV for a girl whose birth date is estimated, in the real form and pinned engine. */
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  gate: string | null;
  note: string;
  isNoteSent: boolean;
  offered: boolean;
}
type Group = Record<string, Run>;

const here = dirname(fileURLToPath(import.meta.url));
const result = spawnSync(process.execPath, [
  '--experimental-strip-types',
  '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
  '--import', resolve(here, 'form-engine-reopened-rows.mjs'),
  resolve(here, 'estimated-birth-date.probe.mjs'),
], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
const out = JSON.parse(result.stdout) as {
  allowed: Group; refused: Group; olderForm: Group;
  offered: { estimated: number[]; exact: number[] };
  others: Group & { vitaminA: unknown };
  olderExtension: Group & { offered: unknown };
};

const NOTE = 'The age is estimated. Confirm it with the girl or her caregiver before you give HPV.';
const CORRECT = 'If the date is wrong, correct it in registration and open this form again.';
const YOUNG = `HPV cannot be given. By the estimated birth date, the patient is under 9 years. ${CORRECT}`;
const OLD = `HPV cannot be given. By the estimated birth date, the patient is 14 years or older. ${CORRECT}`;
const REFUSED = 'HPV cannot be given on an estimated birth date. Enter the birth date in registration, then open this form again.';
const NOT_READ = 'HPV cannot be given because immunization history could not be resolved.';

const saves = (run: Run, note: string) => {
  assert.deepEqual([run.saved, run.errors, run.note], [true, {}, note]);
  assert.equal(run.isNoteSent, false);
};
const refuses = (run: Run, message: string) => assert.deepEqual([run.saved, run.errors], [false, { route: message }]);

describe('HPV on an estimated birth date', () => {
  const { allowed } = out;

  it('is saved from 9 to 13 years, with a note that is not stored', () => {
    for (const name of ['ten', 'yearAndMonth', 'nine', 'thirteen', 'hpv2', 'edited']) {
      saves(allowed[name], NOTE);
      assert.equal(allowed[name].offered, true, name);
    }
  });

  it('uses the date in registration, not the first day of the year', () => {
    refuses(allowed.eight, YOUNG);
    refuses(allowed.fourteen, OLD);
    refuses(allowed.hpv2TooOld, OLD);
    for (const name of ['eight', 'fourteen', 'hpv2TooOld']) assert.equal(allowed[name].offered, true, name);
  });

  it('keeps the other checks', () => {
    refuses(allowed.boy, 'HPV1 cannot be given. The patient is not eligible by sex.');
    refuses(allowed.duplicate, 'HPV1 is already given.');
    refuses(allowed.hpv2TooSoon, 'HPV2 is not yet due.');
    refuses(allowed.historyDown, NOT_READ);
    refuses(allowed.noStoredDate, NOT_READ);
  });

  it('shows no note for an exact birth date or another vaccine', () => {
    saves(allowed.exact, '');
    saves(allowed.otherVaccine, '');
  });

  it('offers HPV1 up to 18 years, so that the reason for a refusal can be read', () => {
    assert.deepEqual(out.offered, { estimated: [3, 8, 9, 14, 18], exact: [9, 13] });
  });

  it('is refused, with its reason, when the setting is false', () => {
    for (const name of ['ten', 'yearAndMonth', 'eight', 'fourteen', 'hpv2', 'edited']) refuses(out.refused[name], REFUSED);
    saves(out.refused.exact, '');
  });
});

describe('versions that do not match', () => {
  it('works as before with form 1.17 and this extension', () => {
    refuses(out.olderForm.ten, NOT_READ);
    assert.equal(out.olderForm.exact.saved, true);
  });

  it('works as before with this form and an older extension', () => {
    const { ten, exact, tooOld, hpv2, offered } = out.olderExtension;
    refuses(ten, NOT_READ);
    refuses(tooOld, 'HPV1 cannot be given. The patient is too old.');
    saves(exact, '');
    saves(hpv2, '');
    assert.deepEqual(offered, [9, 13]);
  });
});

describe('other checks on an estimated birth date, not changed by LE-681', () => {
  it('Td and vaccines without an age check are saved', () => {
    assert.equal(out.others.td1.saved, true);
    assert.equal(out.others.opv1.saved, true);
  });

  it('BCG, Pediatric Pfizer and Vitamin A are refused', () => {
    assert.deepEqual(out.others.bcg.errors, { vaccine_name: 'BCG is given before 11 months of age.' });
    assert.deepEqual(out.others.pfizer1.errors, {
      route: 'Pediatric Pfizer dose 1 cannot be given because age or immunization history could not be checked.',
    });
    assert.equal(out.others.vitaminA, '');
  });
});

describe('isBirthDateEstimated', () => {
  it('is true only for a year, or a year and month', () => {
    for (const value of ['2016', '2016-08']) assert.equal(isBirthDateEstimated(value), true, value);
    for (const value of ['2016-08-28', '2016-08-28T00:00:00Z', '', undefined, null, new Date()]) {
      assert.equal(isBirthDateEstimated(value), false, String(value));
    }
  });
});
