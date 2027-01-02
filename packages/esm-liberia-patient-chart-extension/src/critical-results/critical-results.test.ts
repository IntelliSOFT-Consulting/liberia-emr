import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { valueOf, type CriticalResult } from './critical-results.ts';

const waits: CriticalResult = {
  uuid: 'a', since: '2027-01-01T08:00:00Z', orderedBy: 'QA Clinician', overdue: false, mayConfirm: true,
  test: 'QA test', value: 6.5, units: 'g/dL', level: 'LOW', limit: 7, time: '2027-01-01T07:30:00Z',
};
const seen: CriticalResult = { ...waits, uuid: 'b', value: 5, mayConfirm: false, seenBy: 'QA In-charge', seenAt: '2027-01-01T09:00:00Z' };
const hidden: CriticalResult = { uuid: 'c', since: waits.since, orderedBy: 'QA Clinician', overdue: true, mayConfirm: true, hidden: true };

describe('critical laboratory results', () => {
  it('shows the unit with a number only', () => {
    assert.equal(valueOf(waits), '6.5 g/dL');
    assert.equal(valueOf({ ...waits, units: null }), '6.5');
    assert.equal(valueOf({ ...waits, value: 'Positive' }), 'Positive');
  });

  const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
  const run = spawnSync(process.execPath, [
    '--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('critical-results.probe.mjs'),
  ], { encoding: 'utf8', input: JSON.stringify({ waits, seen, hidden }) });
  if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);
  const html = JSON.parse(run.stdout.trim().split('\n').pop() as string) as Record<string, string>;

  it('adds nothing to the chart while it is off, and when nothing waits', () => {
    assert.equal(html.off, '');
    assert.equal(html.none, '');
  });

  it('shows the value, its limit, who ordered it, and a button for who may confirm', () => {
    for (const text of ['QA test: 6.5 g/dL', 'Critically low', 'Limit: 7 g/dL', 'Ordered by QA Clinician', 'Not confirmed yet', 'I have seen this result: QA test']) {
      assert.ok(html.waits.replaceAll('<!-- -->', '').includes(text), text);
    }
    assert.ok(!html.waits.includes('QA In-charge'));
    assert.ok(html.reader.includes('Not confirmed in time') && !html.reader.includes('<button'));
    assert.ok(html.high.includes('Critically high') && !html.high.includes('Limit'));
  });

  it('shows of a hidden result only that it waits', () => {
    assert.ok(html.hidden.includes('Hidden: sensitive') && html.hidden.includes('Not confirmed in time'));
    assert.ok(!html.hidden.includes('<button') && !html.hidden.includes('Critically'));
  });

  it('never looks like "nothing" when it could not be read', () => {
    assert.ok(html.failed.includes('could not be read'));
  });

  it('keeps who confirmed a result and when', () => {
    assert.ok(html.seen.includes('QA In-charge') && html.seen.includes('2027-01-01T09:00'));
    assert.ok(!html.seen.includes('6.5'));
  });
});
