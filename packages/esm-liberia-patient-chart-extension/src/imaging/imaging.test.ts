import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { asks, needsWhy, opensImaging, resultBody, startResult, type ImagingPage, type ImagingRequest, type Result } from './imaging.ts';

const named = (uuid: string) => ({ uuid, display: `QA ${uuid}` });
const now = new Date('2027-01-01T10:00:30Z');
const request: ImagingRequest = {
  uuid: 'r', requestedAt: '2027-01-01T08:00:00Z', requestedBy: 'QA Clinician', status: 'REQUESTED', urgency: 'EMERGENCY', examination: named('wrist'),
  xray: true, side: named('left'), pregnancy: named('possible'), question: 'Is there a fracture?', result: null, earlier: [],
};
const done: Result = { uuid: 'd', outcome: 'DONE', time: '2027-01-01T09:00:00Z', filmPlace: 'Shelf 2' };
const report: Result = { ...done, uuid: 'v2', findings: 'Line in the radius', conclusion: 'Fracture', reporter: 'QA Reader', reportedAt: '2027-01-01T09:30:00Z' };
const page: ImagingPage = {
  now: now.toISOString(), mayRequest: true, mayReport: true, hasVisit: true, asksPregnancy: true,
  examinations: [{ ...named('wrist'), xray: true, sided: true }, { ...named('scan'), xray: false, sided: false }],
  side: [named('left')], urgency: [named('soon')], pregnancy: [named('possible')], requests: [request],
};

describe('imaging', () => {
  it('asks the side and the pregnancy question only where they belong', () => {
    assert.deepEqual(asks(page, 'wrist'), { side: true, pregnancy: true });
    assert.deepEqual(asks({ ...page, asksPregnancy: false }, 'wrist'), { side: true, pregnancy: false });
    for (const other of ['scan', '']) assert.deepEqual(asks(page, other), { side: false, pregnancy: false });
  });

  it('never fills in whether it was done, and starts a correction as recorded', () => {
    assert.equal(startResult(now).outcome, '');
    const entry = startResult(now, report);
    assert.equal(new Date(entry.time).toISOString(), '2027-01-01T09:00:00.000Z');
    assert.deepEqual([entry.outcome, entry.conclusion, entry.why], ['DONE', 'Fracture', '']);
  });

  it('asks why for a change, and not for the first report', () => {
    assert.equal(needsWhy(startResult(now)), false);
    assert.equal(needsWhy({ ...startResult(now, done), findings: 'x' }, done), false);
    assert.equal(needsWhy({ ...startResult(now, done), findings: 'x', time: '2027-01-01T01:01' }, done), true);
    assert.equal(needsWhy(startResult(now, done), done), true);
    assert.equal(needsWhy(startResult(now, report), report), true);
  });

  it('sends the report only when something of it was entered, and the result that the form opened with', () => {
    const entry = { ...startResult(now, done), outcome: 'DONE' as const };
    assert.deepEqual(resultBody({ ...entry, why: 'Other time' }, done), { outcome: 'DONE', seen: 'd', why: 'Other time', time: '2027-01-01T09:00:00.000Z', filmPlace: 'Shelf 2' });
    const whole = resultBody({ ...entry, conclusion: 'Clear' }, done);
    assert.equal('reportedAt' in whole && whole.reportedAt, '2027-01-01T10:00:00.000Z');
    assert.equal('findings' in whole && whole.findings, '');
    assert.equal('time' in resultBody({ ...entry, time: '' }) && (resultBody({ ...entry, time: '' }) as { time: string }).time, '');
    assert.deepEqual(resultBody({ ...startResult(now), outcome: 'NOT_DONE', reason: 'Broken' }), { outcome: 'NOT_DONE', seen: null, reason: 'Broken' });
  });

  it('is offered to the roles that read General Consultation, and to nobody else', () => {
    const rows = readFileSync(new URL('../../../../content-packages/content-common/configuration/backend_configuration/roles/roles-common.csv', import.meta.url), 'utf8').split('\n');
    const offered = rows.filter((row) => !/Privilege Level|Application:|Organizational:/.test(row)).filter((row) => {
      const held = row.split(',').slice(4).join(';').split(';').map((name) => name.trim());
      return opensImaging((privilege) => held.includes(privilege));
    }).map((row) => row.split(',')[2]);
    assert.deepEqual(offered.sort(), ['Clinician', 'Facility in-charge', 'Nurse', 'Physician Assistant', 'Systems Administrator']);
  });
});

describe('imaging page', () => {
  const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
  const first: Result = { ...report, uuid: 'v1', conclusion: 'No fracture', why: 'Read again', changedBy: 'QA Second', changedAt: now.toISOString() };
  const run = spawnSync(process.execPath, [
    '--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('imaging.probe.mjs'),
  ], { encoding: 'utf8', input: JSON.stringify({ page, request, done: { ...request, status: 'DONE', result: done }, reported: { ...request, status: 'REPORTED', result: report, earlier: [first] } }) });
  if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);
  const html = JSON.parse(run.stdout.trim().split('\n').pop() as string) as Record<string, string>;

  it('shows what was asked, and buttons only to who may use them', () => {
    for (const text of ['QA wrist · QA left', 'Emergency', 'Is there a fracture?', 'Possible pregnancy', 'QA possible', 'QA Clinician', 'Request imaging', 'Record examination', 'Cancel request']) {
      assert.ok(html.requested.includes(text), text);
    }
    assert.ok(html.reader.includes('QA wrist') && !html.reader.includes('<button'));
    assert.ok(html.noVisit.includes('Start a visit') && !html.noVisit.includes('>Request imaging<'));
    assert.ok(html.notAsked.includes('Not asked'));
  });

  it('says that a report is ready, with limits that were not stated, and keeps the first version', () => {
    for (const text of ['Report ready', 'Fracture', 'None stated', 'QA Reader', 'Shelf 2', 'Earlier versions', 'No fracture', 'Read again · QA Second']) {
      assert.ok(html.reported.includes(text), text);
    }
    assert.ok(!html.reported.includes('Cancel request'));
  });

  it('shows a hidden request without what it is, and without a button for it', () => {
    assert.ok(html.hidden.includes('Hidden: sensitive') && !html.hidden.includes('QA wrist') && !html.hidden.includes('Record examination'));
  });

  it('keeps the request and the answer about pregnancy in view while the examination is recorded', () => {
    for (const form of [html.record, html.write, html.correct]) assert.ok(form.includes('QA possible') && form.includes('Was the examination done?'));
    assert.ok(!html.record.includes('Findings') && html.write.includes('Findings'));
    assert.ok(html.correct.includes('Why is the record changed?') && html.cancel.includes('Why is the request cancelled?'));
  });

  it('asks about pregnancy for an X-ray of a client who is not recorded as male', () => {
    assert.ok(html.wrist.includes('Could the client be pregnant?') && html.wrist.includes('It does not stop the request'));
    for (const form of [html.man, html.scan]) assert.ok(!form.includes('Could the client be pregnant?'));
    assert.ok(html.man.includes('Side') && !html.scan.includes('>Side<'));
  });
});
