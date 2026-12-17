'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const { earliestAnchor, patchEarliest, patchSources, patchStartDate } = require('./patch-order-server-time.cjs');

const payload =
  'S?S>new Date?{scheduledDate:(0,i.toOmrsIsoString)(S),urgency:"ON_SCHEDULED_DATE"}:{dateActivated:(0,i.toOmrsIsoString)(S)}:{}';
const day = 24 * 60 * 60 * 1000;

const earliest = new Function(`${patchEarliest(earliestAnchor)};return t`)();
const startDate = new Function('i', 'S', `return ${patchStartDate(payload)}`).bind(null, {
  toOmrsIsoString: (date) => date.toISOString(),
});

test('an order that starts today sends no date, so a fast device clock cannot block it', () => {
  assert.deepEqual(startDate(new Date()), {});
  assert.deepEqual(startDate(null), {});
  assert.equal(earliest([]), undefined);
  assert.equal(earliest([{}, { scheduledDate: new Date() }]), undefined);
});

test('a start date on another day is kept', () => {
  const past = new Date(Date.now() - 3 * day);
  const older = new Date(Date.now() - 5 * day);
  const future = new Date(Date.now() + 3 * day);
  assert.deepEqual(startDate(past), { dateActivated: past.toISOString() });
  assert.deepEqual(startDate(future), { scheduledDate: future.toISOString(), urgency: 'ON_SCHEDULED_DATE' });
  assert.equal(earliest([{ scheduledDate: past }, { startDate: older.toISOString() }, {}]).getTime(), older.getTime());
  assert.equal(earliest([{ scheduledDate: future }]), undefined);
});

test('a second run and a drifted bundle fail closed', () => {
  const app = { from: 'app', earliest: 1, startDate: 1 };
  const once = patchSources(new Map([['a.js', earliestAnchor + payload]]), app).get('a.js');
  assert.throws(() => patchSources(new Map([['a.js', once]]), app), /already patched/);
  assert.throws(() => patchSources(new Map([['a.js', 'nothing']]), app), /found 0 and 0/);
  assert.throws(() => patchSources(new Map([['a.js', earliestAnchor + payload + payload]]), app), /found 1 and 2/);
});
