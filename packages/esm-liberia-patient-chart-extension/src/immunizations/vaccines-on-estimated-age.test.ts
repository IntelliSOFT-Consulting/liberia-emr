import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  ESTIMATED_AGE_NOTE, ESTIMATE_NOT_ALLOWED, ESTIMATE_NOT_READ, isEstimateUsed, resolveEstimatedBirthDate,
} from './estimated-age.ts';
import { evaluateRoutineSchedule } from './routine-schedule.ts';
import type { NormalizedHistory } from './history.ts';

/**
 * LE-685: BCG, OPV0, Pediatric Pfizer, Vitamin A and the early-dose checks for a child whose birth date is
 * estimated, in the real form and pinned engine, with the setting on and off.
 */
interface Dose { saved: boolean; errors: Record<string, string>; warning: string; note: string; offered: boolean; isNoteSent: boolean }
interface VitaminA { saved: boolean; error: string; note: string; offered: string[]; returnDate: string; isNoteSent: boolean }
type Runs = Record<string, Dose & VitaminA & { isAnythingVoided: boolean }>;
interface Probe { shippedSetting: boolean; on: Runs; off: Runs; exactOn: Runs; exactOff: Runs; olderForm: Runs; olderExtension: Runs }

const here = dirname(fileURLToPath(import.meta.url));
function probe(timeZone: string): Probe {
  const result = spawnSync(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    '--import', resolve(here, 'form-engine-reopened-rows.mjs'),
    resolve(here, 'vaccines-on-estimated-age.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, TZ: timeZone } });
  if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
  return JSON.parse(result.stdout);
}
const out = probe('Africa/Monrovia');
const { on, off } = out;

const FIX = 'If the date is wrong, correct it in registration and open this form again.';
const notAllowed = (name: string) => `${name} cannot be given on an estimated birth date. Enter the birth date in registration, then open this form again.`;
const BCG_OVER = `BCG cannot be given. By the estimated birth date, this visit is not in the child's first 11 months. ${FIX}`;
const PFIZER_NOT_READ = 'Pediatric Pfizer dose 1 cannot be given because age or immunization history could not be checked.';
const OPV0 = 'OPV0 cannot be given on an estimated birth date. It is given from birth through day 7, and an estimate cannot show the day. Enter the exact birth date in registration, then open this form again.';
const VITAMIN_A_NOTE = "The age is estimated. Confirm it with the child's caregiver before you give Vitamin A.";
const VITAMIN_A_OUTSIDE = `Vitamin A cannot be given. By the estimated birth date, the child is not 6 to 59 months old. ${FIX}`;
const VITAMIN_A_NOT_READ = 'Vitamin A cannot be given because the estimated birth date could not be read. Open this form again.';
const EARLY = "This dose is not yet due for the child's age. Check the schedule before saving.";
const RETURN = { return_date: 'Return date is required for the next dose.' };

const saves = (run: Dose, note = ESTIMATED_AGE_NOTE) => {
  assert.deepEqual([run.saved, run.errors, run.note, run.offered], [true, {}, note, true]);
  assert.equal(run.isNoteSent, false);
};
const refuses = (run: Dose, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors, run.offered], [false, errors, true]);

describe('the setting', () => {
  it('is off in the national configuration', () => assert.equal(out.shippedSetting, false));
});

describe('vaccines on an estimated birth date, setting on', () => {
  it('BCG: to the day before 11 months on the visit date', () => {
    for (const name of ['bcgLastDay', 'bcgBabyToday', 'bcgEarlierVisit']) saves(on[name]);
    for (const name of ['bcgFirstDayOver', 'bcgDaysOver', 'bcgBeforeBirth']) refuses(on[name], { vaccine_name: BCG_OVER });
  });

  it('BCG: a saved visit can be corrected, and its date is checked again', () => {
    saves(on.bcgEdited);
    refuses(on.bcgEditedDate, { vaccine_name: BCG_OVER });
  });

  it('BCG: the duplicate check stays, and a date that cannot be read is refused', () => {
    refuses(on.bcgTwice, { route: 'This vaccine has already been recorded for this patient.' });
    refuses(on.bcgNotRead, { vaccine_name: 'BCG cannot be given because the estimated birth date could not be read. Open this form again.' });
  });

  it('OPV0: always refused, with the reason', () => refuses(on.opv0, { vaccine_name: OPV0 }));

  it('Pediatric Pfizer 1: from the 5th birthday to the day before the 12th on the visit date', () => {
    for (const name of ['pfizer1Fifth', 'pfizer1LastDay', 'pfizer1EarlierVisit']) saves(on[name]);
    const message = (age: string) => ({ route: `Pediatric Pfizer dose 1 cannot be given. By the estimated birth date, the child is ${age}. ${FIX}` });
    refuses(on.pfizer1Young, message('under 5 years'));
    refuses(on.pfizer1Twelfth, message('12 years or older'));
    refuses(on.pfizer1NotRead, { route: PFIZER_NOT_READ });
  });

  it('Pediatric Pfizer 2: 28 days after dose 1, also after the 12th birthday', () => {
    saves(on.pfizer2);
    refuses(on.pfizer2TooSoon, { route: 'Pediatric Pfizer dose 2 cannot be given until 28 days after dose 1.' });
  });

  it('a dose before its age gives the warning and needs a return date', () => {
    refuses(on.opv1Early, RETURN);
    assert.equal(on.opv1Early.warning, EARLY);
    assert.equal(on.opv1Early.note, ESTIMATED_AGE_NOTE);
    saves(on.opv1OnTime);
    assert.equal(on.opv1OnTime.warning, '');
  });

  it('a vaccine without an age rule has no note', () => saves(on.ipv, ''));
});

describe('Vitamin A on an estimated birth date, setting on', () => {
  const given = (run: VitaminA, strength: string, returnDate: string) =>
    assert.deepEqual([run.offered, run.saved, run.note, run.returnDate, run.isNoteSent], [[strength], true, VITAMIN_A_NOTE, returnDate, false]);

  it('offers the one strength of the age on the visit date', () => {
    given(on.blueFirstDay, 'blue', '2027-6-28');
    given(on.blueLastDay, 'blue', '2027-1-27');
    given(on.redFirstDay, 'red', '2027-6-28');
    given(on.redLastDay, 'red', '');
    given(on.blueEarlierVisit, 'blue', '2027-1-14');
  });

  it('refuses the other strength and every age outside 6 to 59 months', () => {
    for (const name of ['blueTooYoung', 'blueNowRed', 'redFifth']) {
      assert.equal(on[name].saved, false, name);
      assert.match(on[name].error, /^By the estimated birth date, this Vitamin A strength does not match the child's age\./);
    }
    for (const name of ['blueTooYoung', 'redFifth']) assert.deepEqual([on[name].offered, on[name].note], [[], VITAMIN_A_OUTSIDE]);
  });

  it('says so when the date cannot be read', () => {
    assert.deepEqual([on.vitaminANotRead.saved, on.vitaminANotRead.note, on.vitaminANotRead.error], [false, VITAMIN_A_NOT_READ, VITAMIN_A_NOT_READ]);
  });

  it('a saved visit can be corrected and keeps its answers', () => {
    assert.deepEqual(on.vitaminAEdited, { saved: true, error: '', note: VITAMIN_A_NOTE, isAnythingVoided: false });
  });
});

describe('setting off', () => {
  it('refuses as before, and gives the estimated birth date as the reason', () => {
    for (const name of Object.keys(off).filter((key) => key.startsWith('bcg') && key !== 'bcgTwice')) {
      refuses(off[name], { vaccine_name: notAllowed('BCG') });
    }
    refuses(off.opv0, { vaccine_name: OPV0 });
    for (const name of Object.keys(off).filter((key) => key.startsWith('pfizer'))) refuses(off[name], { route: notAllowed('Pediatric Pfizer') });
    for (const name of Object.keys(off).filter((key) => /^(blue|red|vitaminA)/.test(key))) {
      assert.deepEqual([off[name].saved, off[name].note, off[name].error], [false, notAllowed('Vitamin A'), notAllowed('Vitamin A')], name);
      assert.deepEqual(off[name].offered ?? [], [], name);
    }
  });

  it('saves the other vaccines without a warning or a return date, as before', () => {
    for (const name of ['opv1Early', 'opv1OnTime', 'ipv']) {
      saves(off[name], '');
      assert.equal(off[name].warning, '', name);
    }
  });
});

describe('exact birth dates', () => {
  it('give the same result with the setting on and off', () => assert.deepEqual(out.exactOn, out.exactOff));

  it('keep their checks and messages', () => {
    const exact = out.exactOn;
    for (const name of ['bcgLastDay', 'opv0', 'pfizer1LastDay']) saves(exact[name], '');
    for (const name of ['bcgFirstDayOver', 'bcgCorrected']) assert.deepEqual(exact[name].errors, { vaccine_name: 'BCG is given before 11 months of age.' });
    assert.deepEqual(exact.opv0Day8.errors, { vaccine_name: 'OPV0 is given from birth through day 7.' });
    assert.deepEqual(exact.pfizer1Young.errors, { route: 'Pediatric Pfizer dose 1 cannot be given before the 5th birthday.' });
    assert.deepEqual(exact.pfizer1Twelfth.errors, { route: 'Pediatric Pfizer dose 1 cannot be given on or after the 12th birthday.' });
    assert.deepEqual([exact.opv1Early.errors, exact.opv1Early.warning], [RETURN, EARLY]);
    assert.deepEqual([exact.blueLastDay.offered, exact.blueLastDay.saved, exact.blueLastDay.note], [['blue'], true, '']);
    assert.match(exact.blueNowRed.error, /^Vitamin A strength does not match this child's age\./);
    assert.deepEqual(exact.redFifth.offered, []);
  });
});

describe('versions that do not match, and time zones', () => {
  it('form 1.18 with this extension refuses as before', () => assert.deepEqual(out.olderForm.pfizer1.errors, { route: PFIZER_NOT_READ }));

  it('this form with an older extension works as before', () => {
    const old = out.olderExtension;
    assert.deepEqual([old.bcg.errors, old.bcg.offered], [{ vaccine_name: 'BCG is given before 11 months of age.' }, false]);
    assert.deepEqual([old.opv0.errors, old.opv0.offered], [{ vaccine_name: 'OPV0 is given from birth through day 7.' }, false]);
    assert.deepEqual(old.pfizer1.errors, { route: PFIZER_NOT_READ });
    saves(old.opv1, '');
    assert.deepEqual([old.blue.offered, old.blue.note], [[], '']);
    saves(old.exact, '');
  });

  for (const zone of ['Asia/Kolkata', 'America/New_York']) {
    it(`gives the same results in a browser in ${zone}`, () => assert.deepEqual(probe(zone), out));
  }
});

describe('resolveEstimatedBirthDate', () => {
  const resolveWith = (birthDate: unknown, isAllowed: boolean, stored: () => Promise<string>) =>
    resolveEstimatedBirthDate({ birthDate, isAllowed, readStoredBirthDate: stored });
  const unexpected = () => Promise.reject(new Error('must not be read'));

  it('reads registration only for an estimated date that may be used', async () => {
    assert.equal(await resolveWith('2026-01-29', true, unexpected), '');
    assert.equal(await resolveWith('2026-01', false, unexpected), ESTIMATE_NOT_ALLOWED);
    assert.equal(await resolveWith('2026-01', true, async () => '2026-01-29'), '2026-01-29');
  });

  it('never completes a date itself', async () => {
    for (const stored of ['', '2026-01', '2026-02-30']) assert.equal(await resolveWith('2026-01', true, async () => stored), ESTIMATE_NOT_READ);
    assert.equal(await resolveWith('2026-01', true, unexpected), ESTIMATE_NOT_READ);
    for (const value of ['', ESTIMATE_NOT_READ, ESTIMATE_NOT_ALLOWED, '2026-01', undefined]) assert.equal(isEstimateUsed(value), false);
  });
});

describe('the routine schedule on an estimated birth date', () => {
  const uuids = { BCG: 'bcg', OPV0: 'opv0', OPV1: 'opv1', OPV2: 'opv2' };
  const record = (vaccineConceptUuid: string, administeredDate: string) => ({ id: vaccineConceptUuid, vaccineConceptUuid, sequenceNumber: 1, administeredDate });
  const history = (...doses: ReturnType<typeof record>[]) => ({ doses, issues: [] }) as unknown as NormalizedHistory;
  const schedule = (chartDate: string, estimate: string, doses = history()) =>
    new Map(evaluateRoutineSchedule(chartDate, '2026-12-28', doses, uuids, estimate).map((row) => [row.dose.id, row]));

  it('uses the estimated date, except for OPV0', () => {
    const rows = schedule('2026-11', '2026-11-16', history(record('bcg', '2026-11-20')));
    const exact = schedule('2026-11-16', '', history(record('bcg', '2026-11-20')));
    for (const id of ['BCG', 'OPV1', 'OPV2']) assert.deepEqual(rows.get(id), exact.get(id), id);
    assert.deepEqual([rows.get('OPV1')?.status, rows.get('OPV1')?.scheduledDueDate], ['DUE', '2026-12-28']);
    assert.deepEqual([rows.get('OPV0')?.status, rows.get('OPV0')?.canAdminister], ['BIRTH_DATE_ESTIMATED', false]);
  });

  it('gives the reason when the estimate is not used, and still shows recorded doses', () => {
    for (const estimate of [ESTIMATE_NOT_ALLOWED, ESTIMATE_NOT_READ]) {
      const rows = schedule('2026-11', estimate, history(record('opv0', '2026-11-20')));
      assert.equal(rows.get('OPV0')?.status, 'ADMINISTERED');
      for (const id of ['BCG', 'OPV1', 'MCV1']) assert.deepEqual([rows.get(id)?.status, rows.get(id)?.scheduledDueDate], ['BIRTH_DATE_ESTIMATED', undefined]);
    }
  });
});
