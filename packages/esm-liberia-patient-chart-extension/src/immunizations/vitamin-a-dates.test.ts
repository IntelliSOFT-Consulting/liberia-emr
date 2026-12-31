import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

/** LE-682: the same Vitamin A dose saved by mistake in two visits, in the real form and pinned engine. */
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  sent: string[];
}

const here = dirname(fileURLToPath(import.meta.url));
function probe(timeZone: string): Record<'blue' | 'red' | 'past', Record<string, Run>> {
  const result = spawnSync(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    '--import', resolve(here, 'form-engine-reopened-rows.mjs'),
    resolve(here, 'vitamin-a-dates.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, TZ: timeZone } });
  if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
  return JSON.parse(result.stdout);
}

const DATE = 'This Vitamin A dose cannot be recorded on this date.';
const refusal = (message: string) => ({ supp_activities: message, vitamin_a_date_received: DATE });
const REPEAT = refusal('Vitamin A Blue can be given only once from the 6-month birthday until the 12-month birthday.');
const TOO_SOON = refusal('Vitamin A cannot be given until 30 days after the previous dose.');
const NOT_READ = refusal('Vitamin A history could not be confirmed, so this dose cannot be saved.');
const PAST = { return_date: 'Return date must be a future date.' };

const saves = (run: Run, sent?: string[]) => {
  assert.deepEqual([run.saved, run.errors], [true, {}]);
  if (sent) assert.deepEqual(run.sent, sent);
};
const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);
const corrected = (date: string) => [`visit-${date}-caregiver Corrected `];

for (const timeZone of ['Africa/Monrovia', 'Africa/Nairobi']) {
  const { blue, red, past } = probe(timeZone);

  describe(`Vitamin A saved in two visits, browser in ${timeZone}`, () => {
    it('lets either visit be opened and corrected, and does not touch the dose', () => {
      saves(blue.first, []);
      saves(blue.second, []);
      saves(blue.firstOther, corrected('2026-10-20'));
      saves(blue.secondOther, corrected('2026-11-24'));
      saves(blue.third, corrected('2026-12-15'));
      saves(red.first, corrected('2026-10-20'));
      saves(red.second, corrected('2026-10-28'));
      saves(red.sameDateFirst, corrected('2026-10-20'));
      saves(red.sameDateSecond, corrected('2026-10-28'));
      saves(red.oldForm);
      saves(blue.givenAndBack);
    });

    it('lets the wrong dose be removed', () => {
      saves(blue.removed, ['context', 'received', 'return', 'route', 'strength'].map((name) => `visit-2026-11-24-${name} voided`));
    });

    it('refuses a new duplicate, and a change that makes one', () => {
      refuses(blue.newDose, REPEAT);
      refuses(blue.changedToThird, REPEAT);
      refuses(blue.givenChanged, REPEAT);
      refuses(blue.visitDateChanged, REPEAT);
    });

    it('keeps the 30 days, the age and the check of the history', () => {
      refuses(red.tooSoonNew, TOO_SOON);
      refuses(red.stillTooSoon, TOO_SOON);
      saves(red.onTheDayNew);
      refuses(blue.historyDown, NOT_READ);
      assert.match(blue.ageStillChecked.errors.supp_activities, /does not match this child's age/);
      assert.equal(blue.ageStillChecked.saved, false);
    });

    it('accepts a stored return date that has passed, until it or the visit date is changed', () => {
      saves(past.first, corrected('2026-10-20'));
      saves(past.second, corrected('2026-11-24'));
      refuses(past.returnDate, PAST);
      refuses(past.visitDate, PAST);
    });
  });
}
