import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { NotPrintable } from '../print-letters/load-letter.ts';
import { loadNotification } from './load-notification.ts';
import type { VitalNotificationsConfig } from './notification-config.ts';
import type { NotifiedRecord, Sheet } from './notification.ts';
import { printNotification, RecordedOnly } from './print-notification.ts';

const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
const run = spawnSync(process.execPath, [
  '--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('notification.probe.mjs'),
], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);
const { shipped, ...html } = JSON.parse(run.stdout);

/** What a reader sees: without the style sheet and the tags, one space between the parts. */
const text: Record<string, string> = Object.fromEntries(Object.entries(html as Record<string, string>).map(([name, page]) => [
  name, page.replace(/<style>.*?<\/style>/s, '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' '),
]));
const has = (name: string, ...parts: string[]) => parts.forEach((part) => assert.ok(text[name].includes(part), `${name}: ${part}\n${text[name]}`));
const lacks = (name: string, ...parts: string[]) => parts.forEach((part) => assert.ok(!text[name].includes(part), `${name}: ${part}`));
const STAND_IN = 'Stand-in layout. This is not the official form of the Ministry of Health.';

describe('a printed birth notification', () => {
  it('is filled from the delivery record and the chart of the mother', () => {
    has('first',
      'Republic of Liberia Ministry of Health Birth notification', 'Notification number: BN-AAAAA-BBBBB-CCCCC-D',
      'Name Musu', 'Date of birth 29-12-2026', 'Time of birth 23:50', 'Birth outcome Live birth', 'Baby 1 of 2', 'Sex Female',
      'Birth weight (kg) 2.4', 'Length (cm) 47', 'Head circumference (cm) 33.5', 'Gestational age at birth (completed weeks) 36',
      'Place of birth Example Health Center', 'District and county Example District, Example County',
      'Attendant at birth Midwife or nurse-midwife', 'Health worker who made the record Boakai Togba Sumo', 'Delivery method Cesarean section',
      'Name Korto Flomo Kpannah', 'Health record MOH Health Record Number: LBR-0001234', 'National ID number 1234567890',
      'Date of birth 12-03-1994 (estimated)', 'Usual residence House 4, Example District, Example County', 'Telephone +231 000 000 000',
      'Father, where given Name Saye Kpannah', 'Printed by Garmai Yarkpawolo , 31-12-2026, 08:15');
    lacks('first', 'Dictionary name', 'SOURCE OF A PRINT', 'Reprint');
  });

  it('holds the answers of one twin only', () => {
    lacks('first', 'SECOND NAME', '00:05');
    has('second', 'Name SECOND NAME', 'Date of birth 30-12-2026', 'Time of birth 00:05', 'Sex Male', 'Baby 2 of 2', 'BN-EEEEE-FFFFF-GGGGG-H');
    lacks('second', 'Musu', '23:50');
  });

  it('says which answers are missing, and which an earlier version did not ask', () => {
    has('first', 'Congenital abnormality seen Not recorded');
    has('versionBefore', 'Head circumference (cm) Not asked on this version of the form',
      // The form did not ask the day, so the paper does not call the day of the record the day of birth.
      'Date of birth 30-12-2026 (date of the record)', 'Single', 'Delivery method Could not be loaded');
  });

  it('does not name this facility as the place of a birth that happened elsewhere', () => {
    has('late', 'Place of birth Home', 'District and county Example Town, Example County', 'Facility Example Health Center');
    lacks('late', 'Place of birth Example Health Center');
  });

  it('never calls a hidden value blank', () => {
    has('hidden', 'Some values of this record are hidden', 'Sex Hidden: sensitive', 'Birth weight (kg) Hidden: sensitive', 'Attendant at birth Not recorded');
    lacks('hidden', 'Sex Not recorded');
  });
});

describe('a record that changes while it is printed', () => {
  const row = { kind: 'BIRTH', encounter: 'e', record: 'b', date: 0, order: 1, of: 1, valid: true, number: null, prints: [] } as NotifiedRecord;
  /** The sheet is the list row and the weight that it was made from. */
  const server = (rows: Array<Partial<NotifiedRecord>>, weights: unknown[]) => {
    const calls: string[] = [];
    return {
      calls,
      list: async () => ({ available: true, results: [{ ...row, ...(rows.length > 1 ? rows.shift() : rows[0]) }] }),
      make: async (current: NotifiedRecord) => {
        calls.push('make');
        const weight = weights.length > 1 ? weights.shift() : weights[0];
        if (weight instanceof Error) throw weight;
        return { title: `${current.record} ${current.order} of ${current.of}, ${weight}` } as unknown as Sheet;
      },
      send: async (current: NotifiedRecord) => {
        calls.push(`send ${current.record}`);
        return { ...current, number: 'BN-1' };
      },
    };
  };

  it('is never called Single when the list and the record disagree', () => assert.equal(html.changed, 'The record changed while it was read'));

  it('is printed as it is after the print was recorded: the other twin, the new weight, the new id', async () => {
    const changed = server([{}, { of: 2, record: 'corrected', number: 'BN-1' }], [2.4, 2.1]);
    const { sheet, saved } = await printNotification(row, changed);
    assert.equal((sheet as unknown as { title: string }).title, 'corrected 1 of 2, 2.1');
    assert.equal(saved.number, 'BN-1');
    assert.deepEqual(changed.calls, ['make', 'send b', 'make']);
  });

  it('is read once more when the list and the record are of two moments', async () => {
    const moving = server([{}, { number: 'BN-1' }], [2.4, new Error('The record changed while it was read'), 2.2]);
    assert.match((await printNotification(row, moving)).sheet.title, /2\.2/);
  });

  it('is not printed when it is no longer a live birth, and says that the print was recorded', async (test) => {
    test.mock.method(console, 'error', () => undefined);
    await assert.rejects(printNotification(row, server([{}, { valid: false, number: 'BN-1' }], [2.4])), (error) => error instanceof RecordedOnly);
    const before = server([{ valid: false }], [2.4]);
    await assert.rejects(printNotification(row, before), (error) => error instanceof NotPrintable);
    assert.deepEqual(before.calls, []);
  });

  it('records nothing when the paper cannot be made', async () => {
    const offline = server([{}], [new Error('offline')]);
    await assert.rejects(printNotification(row, offline), /offline/);
    assert.deepEqual(offline.calls, ['make']);
  });
});

describe('a reprint', () => {
  it('is marked and counted, with the reason', () => {
    has('reprint', 'Reprint 2. The number is the same as before.', 'Reason: The paper was lost');
  });
});

describe('a printed death notification', () => {
  it('has the causes in the order of the certificate, and the cause in the chart', () => {
    const order = ['a. Condition that directly led to death Example condition A', 'Time from onset to death 2 hours',
      'b. Due to Example condition B', 'Time from onset to death 3 days', 'c. Due to Not recorded', 'd. Due to Not recorded',
      'Other significant conditions that contributed to death Example other condition',
      'Cause chosen when the client was marked as deceased Example cause in the chart', 'Manner of death Disease'];
    has('death', ...order);
    assert.deepEqual(order.map((part) => text.death.indexOf(part)).sort((a, b) => a - b), order.map((part) => text.death.indexOf(part)));
    has('death', 'Date of death 29-12-2026', 'Time of death 14:30', 'Age at death 32 yrs (estimated)', 'Certified by Name Example Certifier');
  });

  it('leaves out the parts for an external cause, a pregnancy and an infant when they have no answer', () => {
    lacks('death', 'Date of injury', 'Pregnant at', 'Hours survived', 'Check this before');
  });

  it('warns when the chart and the form disagree', () => {
    has('deathOtherDate', 'The chart has another date of death.');
    has('deathNotMarked', 'The client is not marked as deceased in the chart.', 'The facility could not be worked out');
  });

  it('warns when the client has another Death Notification', () => {
    has('deathTwice', 'Check this before the paper leaves:', 'another Death Notification with its own number');
    lacks('death', 'another Death Notification');
  });

  it('does not print the cause in the chart while sensitive values are hidden', () => {
    has('deathHiddenCause', 'marked as deceased Hidden: sensitive');
    lacks('deathHiddenCause', 'Example cause in the chart');
  });
});

describe('the layout', () => {
  it('says that it is a stand-in, on the sheet and in the margin of every page', () => {
    assert.deepEqual(shipped.official, [false, false]);
    for (const name of ['first', 'death']) {
      has(name, STAND_IN);
      assert.match(html[name], /@top-center \{ content: "Stand\\2d in layout/);
    }
  });

  it('follows the configuration, and keeps the number whatever the configuration says', () => {
    has('official', 'Changed heading Changed', 'One section Weight 2.4 Typed by hand', 'Notification number: BN-AAAAA-BBBBB-CCCCC-D');
    lacks('official', STAND_IN, 'Mother', 'Republic of Liberia');
  });

  it('prints marks in the layout and in the record as text', () => {
    assert.ok(html.official.includes('Changed &lt;b&gt;title&lt;/b&gt;'));
    assert.ok(html.death.includes('&lt;script&gt;alert(1)&lt;/script&gt;'));
    for (const page of Object.values(html)) assert.ok(!(page as string).includes('<script'));
  });

  it('names only questions of the forms and fields of the chart', () => {
    const [delivery, late] = shipped.birthForms;
    for (const from of shipped.birthFrom) assert.ok([...delivery, ...late, ...shipped.chartFields].includes(from), from);
    for (const from of shipped.deathFrom) assert.ok([...shipped.deathForm, ...shipped.chartFields].includes(from), from);
    assert.ok(shipped.deathForm.includes(shipped.dateOfDeathQuestion));
    assert.equal(shipped.emptyLines, 0);
  });

  it('prints every answer of the two notification forms but the notes', () => {
    const notes = /note$|^encounterDate$/;
    for (const id of shipped.deathForm) assert.ok(notes.test(id) || shipped.deathFrom.includes(id), id);
    for (const id of shipped.birthForms[1]) assert.ok(notes.test(id) || id === 'baby' || shipped.birthFrom.includes(id), id);
  });
});

describe('loading', () => {
  const record = { kind: 'BIRTH', encounter: 'e', record: 'b' } as NotifiedRecord;
  const config = { laborEncounterTypeUuid: 'labor', deliveryMethodConceptUuid: 'method' } as VitalNotificationsConfig;
  const labor = (visit: string, at: string, display: string, voided = false) =>
    ({ voided, encounterDatetime: at, visit: { uuid: visit }, obs: [{ concept: { uuid: 'method' }, value: { display } }] });
  const answers: Record<string, unknown> = {
    sensitivevalues: { enabled: false },
    'encounter/': { uuid: 'e', patient: { uuid: 'p' }, visit: { uuid: 'v' }, form: { uuid: 'f' }, obs: [] },
    'patient/': { uuid: 'p' },
    forms: { pages: [{}] },
    'encounter?': { results: [
      labor('v', '2026-12-29T09:00:00.000+0000', 'Later answer'),
      labor('v', '2026-12-29T10:00:00.000+0000', 'Deleted', true), labor('another visit', '2026-12-30T08:00:00.000+0000', 'Another birth'),
    ] },
  };
  const load = (changes: Record<string, unknown> = {}) => loadNotification(record, 'p', config, '/rest', async (url) => {
    const all: Record<string, unknown> = { ...answers, ...changes };
    const key = Object.keys(all).find((one) => url.includes(one)) ?? '';
    if (all[key] instanceof Error) throw all[key];
    return all[key] as never;
  });

  it('takes the delivery method of the same visit, and none when there are two', async () => {
    assert.equal((await load()).delivery, 'Later answer');
    const both = { results: [labor('v', '2026-12-29T08:00:00.000+0000', 'First'), labor('v', '2026-12-29T09:00:00.000+0000', 'Second')] };
    assert.equal((await load({ 'encounter?': both })).delivery, '');
  });

  it('says that the method was not read, and goes on', async (test) => {
    test.mock.method(console, 'error', () => undefined);
    assert.equal((await load({ 'encounter?': new Error('offline') })).delivery, null);
  });

  it('prints nothing without the form, for another client, or while sensitive values are shown', async (test) => {
    test.mock.method(console, 'error', () => undefined);
    await assert.rejects(load({ forms: new Error('offline') }), /form of the record/);
    await assert.rejects(load({ 'patient/': { uuid: 'other' } }), /another patient/);
    await assert.rejects(load({ sensitivevalues: { enabled: true, secondsLeft: 9 } }), (error) => error instanceof NotPrintable);
  });
});

describe('the card', () => {
  const card = readFileSync(path('vital-notifications.extension.tsx'), 'utf8');
  it('has no print button for a record that is no longer valid, and warns about two deaths and about close births', () => {
    assert.match(card, /\{record\.valid \? \(\s*<Button[\s\S]*?<\/Button>\s*\) : \(\s*<span>\{t\('notificationNotValid'/);
    assert.match(card, /\{severalDeaths && \(/);
    assert.match(card, /\{birthsCloseTogether && \(/);
  });

  it('asks for no privilege of its own, and sends nothing but the print to our own server', () => {
    const route = JSON.parse(readFileSync(path('../routes.json'), 'utf8')).extensions
      .find((one: { name: string }) => one.name === 'liberia-vital-notifications');
    assert.equal(route.slot, 'patient-chart-encounters-dashboard-slot');
    assert.equal(route.privileges, undefined);
    const source = readFileSync(path('vital-notifications.extension.tsx'), 'utf8');
    assert.equal(source.match(/method: /g)?.length, 1);
    assert.match(source, /openmrsFetch<NotifiedRecord>\(`\$\{restBaseUrl\}\/\$\{endpoint\}`/);
  });
});
