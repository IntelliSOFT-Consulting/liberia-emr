import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { promisify } from 'node:util';

/**
 * LE-684: the days that every form sends and shows, in the pinned form engine, in browsers in Liberia, east
 * and west of it. The server keeps Liberia's time, which is UTC.
 */
interface VisitDate {
  /** By the moment the form was opened: the day shown, and the visit date sent when nobody changes it. */
  opened: Record<string, [string, string | null]>;
  /** The visit date sent after 5 December was picked. */
  picked: Record<string, string>;
  /** A visit saved at that moment: the day shown, then sent untouched, with the 10th picked, with the 7th picked. */
  reopened: Record<string, [string, string, string, string]>;
}
interface Probe {
  timeZone: string;
  visits: Record<string, VisitDate>;
  exact: Record<string, VisitDate>;
  answers: Record<string, { sent: boolean; shown: boolean; sentAgain: boolean } | null>;
  /** Answers with a time: what is sent, and the day, hour and minute shown again. */
  times: Record<string, { sent: string; shown: number[] }>;
  vaccines: Record<string, Record<string, string>>;
  /** Whether 10, 11 and 9 December are the day of a visit saved on the 10th at 22:30. */
  sameDay: boolean[];
}

const here = dirname(fileURLToPath(import.meta.url));

/** The library as published, or with the rules of the image's patches. */
async function probe(timeZone: string, patched: boolean): Promise<Probe> {
  const { stdout } = await promisify(execFile)(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    ...(patched ? ['--import', resolve(here, '../immunizations/form-engine-reopened-rows.mjs')] : []),
    resolve(here, 'form-dates.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024, env: { ...process.env, TZ: timeZone } });
  return JSON.parse(stdout);
}

const zones = ['Africa/Monrovia', 'Africa/Nairobi', 'America/New_York'];
const patched = await Promise.all(zones.map((zone) => probe(zone, true)));
const [monrovia, nairobi, newYork] = await Promise.all(zones.map((zone) => probe(zone, false)));

const NIGHT = '2026-12-10T00:10:00.000Z';
const NOON = '2026-12-10T12:00:00.000Z';
const EVENING = '2026-12-10T22:30:00.000Z';
const moments = [NIGHT, NOON, EVENING];
const on = (date: number, moment: string) => moment.replace('12-10', `12-${String(date).padStart(2, '0')}`);
const expected: VisitDate = {
  // Untouched, the server sets the time.
  opened: Object.fromEntries(moments.map((moment) => [moment, ['2026-12-10', null]])),
  picked: Object.fromEntries(moments.map((moment) => [moment, on(5, moment)])),
  reopened: Object.fromEntries(moments.map((moment) => [moment, ['2026-12-10', moment, moment, on(7, moment)]])),
};
const TOO_YOUNG = { route: 'HPV1 cannot be given. The patient is too young.' };
const TOO_SOON = { route: 'This Td dose is not due yet. The previous tetanus dose and the required interval have not been met.' };

for (const [index, out] of patched.entries()) {
  describe(`dates on the forms, browser in ${zones[index]}`, () => {
    it('sends and shows the day that was picked as the visit date, on every form', () => {
      assert.equal(out.timeZone, zones[index]);
      assert.ok(Object.keys(out.visits).length >= 18);
      for (const [form, visit] of Object.entries(out.visits)) assert.deepEqual(visit, expected, form);
    });

    it('sends and shows the day that was picked for every date answer, and does not send it again', () => {
      assert.ok(Object.keys(out.answers).length >= 54);
      for (const [question, answer] of Object.entries(out.answers)) {
        assert.deepEqual(answer, { sent: true, shown: true, sentAgain: false }, question);
      }
    });

    it('keeps a visit date with a time as the exact moment', () => {
      assert.deepEqual(Object.keys(out.exact).sort(), ['emergency_assessment_form.json encounterDate', 'private_consultation-national.json encounterDate']);
      for (const { reopened } of Object.values(out.exact)) {
        for (const moment of moments) assert.equal(reopened[moment][1], moment);
      }
    });

    it('sends and shows an answer with a time to the minute', () => {
      assert.deepEqual(Object.keys(out.times), ['private_consultation-national.json event_datetime']);
      const time = out.times['private_consultation-national.json event_datetime'];
      assert.equal(time.sent, '2026-12-09 21:30');
      // The engine shows a saved time again by the clock of the browser, which a facility keeps on Liberia's time.
      if (zones[index] === 'Africa/Monrovia') assert.deepEqual(time.shown, [9, 21, 30]);
    });

    it('checks HPV, Td and Pfizer on the day in Liberia', () => {
      const { pfizerDayBeforeBirthday, ...others } = out.vaccines;
      assert.deepEqual(others, { dayBeforeBirthday: TOO_YOUNG, birthday: {}, dayBeforeInterval: TOO_SOON, interval: {}, pfizerBirthday: {} });
      assert.deepEqual(Object.keys(pfizerDayBeforeBirthday), ['route']);
      assert.deepEqual(out.sameDay, [true, false, false]);
    });
  });
}

describe('the form engine as published', () => {
  it('already gives these results in Liberia', () => {
    for (const visit of Object.values(monrovia.visits)) assert.deepEqual(visit, expected);
  });

  it('shifts the visit date near midnight elsewhere, but no date answer', () => {
    const visit = nairobi.visits['opd_consultation_form.json encounterDate'];
    assert.equal(visit.picked[EVENING], on(4, EVENING));
    assert.equal(visit.reopened[EVENING][0], '2026-12-11');
    // Picking the day that is right moves the visit another day.
    assert.equal(visit.reopened[EVENING][2], on(9, EVENING));
    assert.equal(visit.picked[NOON], on(5, NOON));
    assert.ok(Object.values(nairobi.answers).every((answer) => answer?.sent && answer.shown));
    assert.equal(newYork.visits['opd_consultation_form.json encounterDate'].picked[NIGHT], on(6, NIGHT));
  });
});

describe('the server', () => {
  it('keeps the time zone that the patch of the form engine relies on', () => {
    for (const site of ['facility', 'central']) {
      const compose = readFileSync(resolve(here, `../../../../distribution/compose/${site}/docker-compose.yml`), 'utf8');
      assert.deepEqual(compose.match(/-Duser\.timezone=\S+/g), ['-Duser.timezone=Africa/Monrovia'], site);
    }
    // No offset, in winter and in summer.
    for (const month of ['01', '07']) {
      const hour = new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Monrovia', hour: '2-digit' }).format(new Date(`2026-${month}-10T00:00:00Z`));
      assert.equal(hour, '00');
    }
  });
});
