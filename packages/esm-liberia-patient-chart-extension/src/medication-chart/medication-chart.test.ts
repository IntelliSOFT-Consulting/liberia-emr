import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import {
  difference,
  dosesOf,
  failure,
  lastDay,
  localMinute,
  opensChart,
  otherZone,
  problems,
  request,
  sections,
  serverTime,
  startEntry,
  wasRemoved,
  type Chart,
  type Dose,
  type Entry,
  type Medicine,
} from './medication-chart.ts';

const mg = { uuid: 'mg', display: 'mg' };
const oral = { uuid: 'oral', display: 'Oral' };
const medicine = (part: Partial<Medicine> = {}): Medicine => ({
  uuid: 'order', state: 'ACTIVE', canRecord: true, medicine: 'QA medicine', same: 'concept', kind: 'REGULAR', dose: 250, doseUnit: mg, route: oral, ...part,
});
const dose = (uuid: string, part: Partial<Dose> = {}): Dose => ({ uuid, time: '2027-01-01T08:00:00Z', same: 'concept', given: true, ...part });
const chart = (part: Partial<Chart> = {}): Chart => ({
  now: '2027-01-01T10:00:30Z', admitted: true, admittedSince: '2026-12-31T10:00:00Z', leftAt: null, mayRecord: true,
  medicines: [medicine()], doses: [], reasons: [{ uuid: 'refused', display: 'Refused' }, { uuid: 'other', display: 'Other' }],
  otherReason: 'other', routes: [oral, { uuid: 'iv', display: 'Intravenous' }], allergies: { status: 'LISTED', names: ['Penicillin (rash)'] }, ...part,
});
const now = new Date('2027-01-01T10:00:30Z');
const entry = (part: Partial<Entry> = {}): Entry => ({ ...startEntry(medicine(), now), outcome: 'given', ...part });

describe('medication chart', () => {
  it('keeps regular, as-needed and once-only medicines apart, and those without a further dose last', () => {
    const list = [
      medicine({ uuid: '1', state: 'STOPPED' }), medicine({ uuid: '2', kind: 'ONCE' }), medicine({ uuid: '3', kind: 'AS_NEEDED' }),
      medicine({ uuid: '4' }), medicine({ uuid: '5', kind: 'IN_WORDS' }), medicine({ uuid: '6', state: 'NOT_STARTED' }),
      { uuid: '7', state: 'ACTIVE', canRecord: false, hidden: true } as Medicine, medicine({ uuid: '8', kind: 'ONCE', state: 'FINISHED' }),
    ];
    assert.deepEqual(
      sections(list).map(({ section, medicines }) => [section, medicines.map(({ uuid }) => uuid).join()]),
      [['REGULAR', '4,6'], ['AS_NEEDED', '3'], ['ONCE', '2'], ['IN_WORDS', '5'], ['HIDDEN', '7'], ['OVER', '1,8']],
    );
  });

  it('finds the records of a medicine in every prescription of it, newest first, without corrected or hidden ones', () => {
    const doses = [dose('a', { order: 'x' }), dose('b', { corrected: true }), dose('c', { same: 'other' }),
      { uuid: 'd', time: '', hidden: true }, dose('e')];
    assert.deepEqual(dosesOf(medicine(), doses).map(({ uuid }) => uuid), ['e', 'a']);
    assert.deepEqual(dosesOf({ uuid: 'h', state: 'ACTIVE', canRecord: false, hidden: true }, doses), []);
  });

  it('tells a removed record from a corrected one', () => {
    const doses = [dose('a', { corrected: true }), dose('b', { corrected: true }), dose('c', { replaces: 'a' })];
    assert.deepEqual(doses.map((row) => wasRemoved(row, doses)), [false, true, false]);
  });

  it('uses the clock of the server, in whole minutes that are never later than now', () => {
    const at = serverTime(chart(), 1_000, 61_000);
    assert.equal(at.toISOString(), '2027-01-01T10:01:30.000Z');
    assert.ok(Date.parse(localMinute(at)) <= at.getTime() && at.getTime() - Date.parse(localMinute(at)) < 60_000);
  });

  it('starts with the amount and route as prescribed, and never chooses given', () => {
    const start = startEntry(medicine(), now);
    assert.deepEqual([start.outcome, start.amount, start.route], ['', '250', 'oral']);
    const old = dose('a', { amount: 125, unit: mg, route: { uuid: 'iv', display: 'IV' } });
    assert.deepEqual([startEntry(medicine(), now, old).amount, startEntry(medicine(), now, old).route], ['125', 'iv']);
  });

  it('says what is missing', () => {
    const check = (part: Partial<Entry>, of = medicine(), correcting = false) => problems(entry(part), of, chart(), now, correcting);
    assert.deepEqual(check({}), []);
    assert.deepEqual(check({ outcome: '' }), ['outcome']);
    assert.deepEqual(check({ time: '' }), ['time']);
    assert.deepEqual(check({ time: localMinute(new Date(now.getTime() + 120_000)) }), ['future']);
    for (const amount of ['', '0', '-1', '1,5', '0x10', '1e3', 'two']) assert.deepEqual(check({ amount }), ['amount'], amount);
    assert.deepEqual(check({ amount: '2.5' }), []);
    assert.deepEqual(check({ route: '' }), ['route']);
    assert.deepEqual(check({}, medicine({ doseUnit: null })), ['amount']);
    assert.deepEqual(check({ outcome: 'notGiven' }), ['reason']);
    assert.deepEqual(check({ outcome: 'notGiven', reason: 'refused' }), []);
    assert.deepEqual(check({ outcome: 'notGiven', reason: 'other', reasonText: ' ' }), ['reasonText']);
    assert.deepEqual(check({}, medicine(), true), ['why']);
    assert.deepEqual(check({ outcome: 'remove', why: 'Wrong client', time: '' }, medicine(), true), []);
  });

  it('sends what was seen and confirmed, and no amount for a dose not given', () => {
    const sent = request(entry({ amount: '2.5' }), medicine(), ['a'], ['a'], chart()) as Record<string, unknown>;
    assert.deepEqual({ ...sent, time: null }, {
      order: 'order', time: null, given: true, seen: ['a'], confirmed: ['a'], route: 'oral', amount: 2.5,
    });
    assert.match(String(sent.time), /Z$/);
    const not = request(entry({ outcome: 'notGiven', reason: 'refused', reasonText: 'left over' }), medicine(), [], [], chart());
    assert.ok(!('amount' in not) && !('route' in not) && !('reasonText' in not));
    assert.deepEqual(request(entry({ outcome: 'remove', why: ' Wrong client ' }), medicine(), [], [], chart(), dose('a')), { why: 'Wrong client', remove: true });
  });

  it('says when the amount or route is not the one prescribed', () => {
    const check = (part: Partial<Entry>, of = medicine()) => difference(entry(part), of, chart().routes);
    assert.equal(check({}), null);
    assert.equal(check({ amount: '250.0' }), null);
    assert.deepEqual(check({ amount: '2500' }), { prescribed: '250 mg · Oral', entered: '2500 mg · Oral' });
    assert.deepEqual(check({ route: 'iv' }), { prescribed: '250 mg · Oral', entered: '250 mg · Intravenous' });
    assert.deepEqual(check({ route: 'iv', amountText: 'two' }, medicine({ doseUnit: null, dose: null })), { prescribed: 'Oral', entered: 'two · Intravenous' });
  });

  it('lists every dose of the last 24 hours, of any medicine, without corrected ones', () => {
    const at = (hours: number) => new Date(now.getTime() - hours * 3_600_000).toISOString();
    const doses = [dose('old', { time: at(25) }), dose('other', { time: at(23), same: 'x' }), dose('wrong', { time: at(3), corrected: true }),
      { uuid: 'hidden', time: at(2), hidden: true }, dose('new', { time: at(1) })];
    assert.deepEqual(lastDay(chart({ doses }), now).map(({ uuid }) => uuid), ['new', 'hidden', 'other']);
  });

  it('names the time zone of the server when this computer has another', () => {
    const here = -now.getTimezoneOffset();
    assert.equal(otherZone(chart({ utcOffset: here }), now), null);
    assert.equal(otherZone(chart(), now), null);
    assert.match(String(otherZone(chart({ utcOffset: here + 30 }), now)), /^UTC[+-]\d\d:\d\d$/);
    assert.equal(otherZone(chart({ utcOffset: -210 }), now), 'UTC-03:30');
  });

  it('never takes a missing answer for "not saved"', () => {
    assert.deepEqual(failure({ response: { status: 409 }, responseBody: { code: 'EARLIER', error: 'x', earlier: [dose('a')] } }), { result: 'earlier', earlier: [dose('a')] });
    assert.deepEqual(failure({ response: { status: 409 }, responseBody: { code: 'CLOSED', error: 'Stopped' } }), { result: 'refused', message: 'Stopped' });
    assert.deepEqual(failure({ response: { status: 403 }, responseBody: null }), { result: 'refused', message: '' });
    for (const error of [new TypeError('Failed to fetch'), { response: { status: 502 }, responseBody: '<html>' }, null]) {
      assert.deepEqual(failure(error), { result: 'unknown' });
    }
  });

  it('is offered to whoever reads the medicines of the chart, and to nobody else', () => {
    const rows = readFileSync(new URL('../../../../content-packages/content-common/configuration/backend_configuration/roles/roles-common.csv', import.meta.url), 'utf8').split('\n');
    const offered = rows.filter((row) => !/Privilege Level|Application:|Organizational:/.test(row)).filter((row) => {
      const held = (row.split(',').slice(4).join(',').replace(/"/g, '') || '').split(';').map((name) => name.trim().replace(/,$/, ''));
      return opensChart((privilege) => held.includes(privilege));
    }).map((row) => row.split(',')[2]);
    assert.deepEqual(offered.sort(), ['Clinician', 'Facility in-charge', 'Midwife', 'Nurse', 'Pharmacist', 'Physician Assistant']);
  });
});

describe('medication chart page', () => {
  const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
  const run = spawnSync(process.execPath, [
    '--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('medication-chart.probe.mjs'),
  ], { encoding: 'utf8', input: JSON.stringify({ chart: chart(), medicine: medicine(), dose: dose('a', { medicine: 'QA medicine', by: 'QA Nurse', amount: 250, unit: mg, order: 'order' }) }) });
  if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);
  const page = JSON.parse(run.stdout.trim().split('\n').pop() as string) as Record<string, string>;

  it('shows the prescription as ordered, with a button only where a dose can be recorded', () => {
    assert.ok(page.list.includes('250 mg · Oral'));
    assert.ok(page.list.includes('aria-label="Record dose: QA medicine"'));
    assert.ok(!page.reader.includes('Record dose: '));
    assert.ok(!page.stopped.includes('Record dose: ') && page.stopped.includes('no further dose'));
    for (const html of Object.values(page)) assert.ok(!/\b(late|overdue|due|missed)\b/i.test(html.replace(/<[^>]*>/g, ' ')));
  });

  it('warns of a matching allergy in the list and before a dose, and says when nothing was compared', () => {
    for (const html of [page.matches, page.matchesForm]) assert.ok(html.includes('Recorded allergy: QA group') && html.includes('has not given a reason'));
    assert.ok(page.matchesForm.indexOf('QA group') < page.matchesForm.indexOf('Was the dose given?') && page.matchesForm.includes('QA typed'));
    assert.ok(page.notCompared.includes('This does not mean that none matches') && !page.list.includes('Allergy warning'));
  });

  it('keeps the allergies in view while recording, and never calls an unread list "none"', () => {
    assert.ok(page.form.indexOf('Penicillin (rash)') > 0 && page.form.indexOf('Penicillin (rash)') < page.form.indexOf('Was the dose given?'));
    for (const html of [page.unread, page.unknown]) {
      assert.ok(html.includes('could not be read') && !html.includes('No known allergies'));
    }
    assert.ok(page.notRecorded.includes('It is not known whether') && !page.notRecorded.includes('No known allergies'));
    assert.ok(page.none.includes('No known allergies'));
  });

  it('shows the earlier record and asks to confirm before it can be saved', () => {
    assert.ok(page.earlier.includes('This medicine was recorded already') && page.earlier.includes('QA Nurse'));
    assert.match(page.earlier, /<button[^>]*disabled=""[^>]*>Save record/);
    assert.doesNotMatch(page.form, /<button[^>]*disabled=""[^>]*>Save record/);
  });

  it('keeps a corrected record in the history with who and why', () => {
    assert.ok(page.history.includes('Corrected') && page.history.includes('Wrong time · QA Midwife'));
    assert.equal(page.history.split('aria-label="Correct: ').length - 1, 1);
  });

  it('says why nothing can be recorded, shows a hidden medicine without its name, and warns about an old chart', () => {
    assert.ok(page.notAdmitted.includes('not admitted on the Wards page'));
    assert.ok(page.hidden.includes('Hidden: sensitive') && !page.hidden.includes('QA medicine'));
    assert.ok(page.old.includes('could not be read again') && page.list.includes('Read from the server at 2027-01-01T10:00'));
    assert.ok(!page.list.includes('could not be read again'));
  });

  it('keeps an open form when a reading is refused, and shows nothing else of the chart to who may not read it', () => {
    assert.ok(page.refusedForm.includes('You do not have access') && page.refusedForm.includes('Was the dose given?'));
    assert.ok(page.refusedList.includes('You do not have access') && !page.refusedList.includes('QA medicine'));
  });

  it('says that the prescription of an open form has changed, and hides its name when it is hidden now', () => {
    assert.ok(page.stoppedForm.includes('This prescription has changed') && page.stoppedForm.includes('Was the dose given?'));
    assert.ok(page.hiddenForm.includes('This prescription has changed') && page.hiddenForm.includes('Hidden: sensitive'));
    for (const word of ['QA medicine', '250', 'Oral', 'Save record']) assert.ok(!page.hiddenForm.includes(word), word);
    assert.ok(!page.form.includes('This prescription has changed'));
  });

  it('shows the other doses of the day under the form, and says only that nothing is recorded under this name', () => {
    assert.ok(page.others.includes('All doses of this stay in the last 24 hours') && page.others.includes('QA other medicine'));
    assert.ok(page.others.includes('No dose is recorded under this name in this stay.'));
  });

  it('marks a dose that was not given as prescribed, a prescription from before the admission, and another time zone', () => {
    assert.ok(page.marked.includes('Not as prescribed: 250 mg · Oral'));
    assert.ok(!page.list.includes('Not as prescribed') && !page.list.includes('before this admission') && !page.list.includes('time zone'));
    assert.match(page.before, /tag[^>]*>.*Prescribed before this admission/);
    assert.ok(page.before.includes('Care setting: outpatient'));
    assert.ok(page.zone.includes('UTC-03:30'));
  });
});
