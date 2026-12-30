import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { clinicalDate, formDateText } from './clinical-date.ts';

interface Run {
  saved: boolean;
  errors: Record<string, string>;
  atOpen: string;
  afterwards: string;
  seen: string[];
  hpv2Offer: string;
  vaccines: number[];
}

const here = dirname(fileURLToPath(import.meta.url));

/** The real Immunization form in the pinned form engine, in a browser set to this time zone. */
function probe(timeZone: string): { timeZone: string; td: Record<string, Run>; hpv: Record<string, Run> } {
  const result = spawnSync(
    process.execPath,
    [
      '--experimental-strip-types',
      '--import',
      resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
      resolve(here, 'td-hpv-visit-date.probe.mjs'),
    ],
    { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, TZ: timeZone } },
  );
  if (result.status !== 0) {
    throw new Error(result.stderr || `probe exited ${result.status}`);
  }
  return JSON.parse(result.stdout);
}

const MANDATORY = 'Field is mandatory';
const TD_NOT_CHECKED = 'Td cannot be given because pregnancy status or tetanus history could not be checked.';
const TD_PREGNANCY = 'Confirm the current pregnancy before giving Td. Pregnancy status is not recorded.';
const TD_TOO_SOON = 'This Td dose is not due yet. The previous tetanus dose and the required interval have not been met.';
const HPV_NOT_CHECKED = 'HPV cannot be given because immunization history could not be resolved.';
const HPV_TOO_YOUNG = 'HPV1 cannot be given. The patient is too young.';

function saves(run: Run, name: string) {
  assert.deepEqual([run.saved, run.errors], [true, {}], name);
}
function refuses(run: Run, message: string, question = 'route') {
  assert.deepEqual([run.saved, run.errors], [false, { [question]: message }]);
}

// Clinics; the project team; and a browser behind Monrovia, where a late evening is already the next day there.
for (const timeZone of ['Africa/Monrovia', 'Africa/Nairobi', 'America/New_York']) {
  const { timeZone: actual, td, hpv } = probe(timeZone);

  describe(`Td and HPV on the Immunization form, browser in ${timeZone}`, () => {
    it('gets the visit date from the form engine as a Date and the birth date as text', () => {
      assert.equal(actual, timeZone);
      for (const run of [td.atOpen, td.dateChanged, td.secondRow, td.edited, hpv.atOpen, hpv.dateChanged, hpv.secondRow, hpv.edited]) {
        assert.deepEqual([run.atOpen, run.afterwards], ['Date', 'Date']);
        assert.deepEqual(run.seen, ['hpvAdministrationGate Date string', 'tdAdministrationGate Date string']);
      }
    });

    it('saves Td1 for a woman with a recorded pregnancy', () => {
      for (const name of ['atOpen', 'dateChanged', 'lateEvening', 'pregnancyRecordedThatDay', 'secondDoseOnTheDay', 'yearOnlyBirthDate']) {
        saves(td[name], name);
        assert.deepEqual(td[name].vaccines, [1], name);
      }
      for (const name of ['secondRow', 'secondRowDateChanged']) {
        saves(td[name], name);
        assert.deepEqual(td[name].vaccines, [0, 1], name);
      }
    });

    it('refuses Td for the reason that applies', () => {
      refuses(td.pregnancyNotRecorded, TD_PREGNANCY);
      refuses(td.pregnancyRecordedAfterwards, TD_PREGNANCY);
      refuses(td.alreadyGiven, 'This Td dose is already recorded.');
      refuses(td.secondDoseTooSoon, TD_TOO_SOON);
      refuses(td.secondRowTooSoon, TD_TOO_SOON, 'route_1');
    });

    it('saves HPV for a girl of the right age', () => {
      for (const name of ['atOpen', 'dateChanged', 'lateEvening', 'ninthBirthday', 'secondDoseOnTheDay']) {
        saves(hpv[name], name);
        assert.deepEqual(hpv[name].vaccines, [1], name);
      }
      for (const name of ['secondRow', 'secondRowDateChanged']) {
        saves(hpv[name], name);
        assert.deepEqual(hpv[name].vaccines, [0, 1], name);
      }
    });

    it('refuses HPV for the reason that applies', () => {
      refuses(hpv.tooYoung, HPV_TOO_YOUNG);
      refuses(hpv.tooYoungLateEvening, HPV_TOO_YOUNG);
      refuses(hpv.secondRowTooYoung, HPV_TOO_YOUNG, 'route_1');
      refuses(hpv.notFemale, 'HPV1 cannot be given. The patient is not eligible by sex.');
      refuses(hpv.alreadyGiven, 'HPV1 is already given.');
      refuses(hpv.secondDoseTooSoon, 'HPV2 is not yet due.');
    });

    it('offers HPV2 in the vaccine list only when it is due', () => {
      assert.equal(hpv.secondDoseOnTheDay.hpv2Offer, 'due');
      assert.equal(hpv.secondDoseTooSoon.hpv2Offer, 'waiting-for-interval');
      assert.equal(hpv.atOpen.hpv2Offer, 'waiting-for-prerequisite');
    });

    it('saves a corrected record, and still checks its new date', () => {
      saves(td.edited, 'td');
      saves(td.editedDateChanged, 'td, new date');
      refuses(td.editedToBeforePregnancy, TD_PREGNANCY);
      saves(hpv.edited, 'hpv');
      saves(hpv.editedDateChanged, 'hpv, new date');
      refuses(hpv.editedToTooYoung, HPV_TOO_YOUNG);
    });

    it('refuses both when the date is empty or cannot be read', () => {
      assert.deepEqual(td.dateCleared.errors, { tdEncounterDate: MANDATORY, route: TD_NOT_CHECKED });
      assert.deepEqual(hpv.dateCleared.errors, { tdEncounterDate: MANDATORY, route: HPV_NOT_CHECKED });
      assert.equal(td.dateUnreadable.errors.route, TD_NOT_CHECKED);
      assert.equal(hpv.dateUnreadable.errors.route, HPV_NOT_CHECKED);
    });
  });
}

describe('formDateText', () => {
  it('reads a Date as the day shown in the browser', () => {
    assert.equal(formDateText(new Date(2026, 9, 26)), '2026-10-26');
    assert.equal(formDateText(new Date(2026, 9, 26, 23, 59)), '2026-10-26');
    assert.equal(formDateText(new Date(2026, 0, 5)), '2026-01-05');
  });

  it('leaves text to the reader of clinical dates', () => {
    assert.equal(formDateText('2026-10-26'), '2026-10-26');
    // A timestamp in text is a saved record: its day is the day in Monrovia, as before.
    assert.equal(clinicalDate(formDateText('2026-10-26T23:30:00.000-0400')), '2026-10-27');
    assert.throws(() => clinicalDate(formDateText('2026-10-26T23:30:00')));
  });

  it('gives nothing readable for any other value', () => {
    for (const value of [new Date(NaN), null, undefined, '', 0, 1766707200000, {}, ['2026-10-26']]) {
      assert.equal(formDateText(value), '');
      assert.throws(() => clinicalDate(formDateText(value)));
    }
  });
});
