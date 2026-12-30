import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
const run = spawnSync(process.execPath, [
  '--experimental-strip-types', '--import', path('growth-render-loader.mjs'), path('growth-render.probe.mjs'),
], { encoding: 'utf8', maxBuffer: 64 * 1024 * 1024 });
if (run.status !== 0) {
  throw new Error(run.stderr || `probe exited ${run.status}`);
}
type Mounted = { html: string; asked: string[] };
// Carbon writes its own notices to stdout first.
const page = JSON.parse(run.stdout.trim().split('\n').pop() as string) as Record<string, string> & Record<'shown' | 'none' | 'loading' | 'failed' | 'personFailed' | 'denied' | 'adult' | 'justFive', Mounted>;
const count = (html: string, text: string) => html.split(text).length - 1;

describe('growth chart', () => {
  it('draws the five lines with a label each, and only the points that are sound', () => {
    for (const label of ['+3', '+2', '0', '−2', '−3']) assert.ok(page.chart.includes(`>${label}</text>`), label);
    assert.equal(count(page.chart, '<circle'), 3);
    assert.ok(page.chart.includes('Measurements not drawn: 2. See the table view.'));
  });

  it('says what the chart cannot know, and judges nothing', () => {
    assert.ok(page.chart.includes('0.7 cm correction is not made'));
    assert.ok(page.chart.includes('not corrected for a child born early'));
    for (const word of ['stunt', 'wast', 'underweight', 'malnutrition', 'normal', 'danger']) {
      assert.ok(!page.chart.toLowerCase().includes(word) && !page.table.toLowerCase().includes(word), word);
    }
  });

  it('lists every measurement in the table with its z-score or the reason there is none', () => {
    assert.equal(count(page.table, '<tr'), 6);
    assert.equal(count(page.table, 'Check this value'), 1);
    assert.equal(count(page.table, 'bilateral pitting oedema recorded'), 1);
    assert.ok(page.table.includes('Birth weight, recorded'));
    assert.match(page.table, /24 months<\/td><td[^>]*>10\.5<\/td><td[^>]*>−1\.\d\d</);
  });

  it('offers the length and the height chart when the child has both', () => {
    assert.ok(page.both.includes('Length, under 24 months') && page.both.includes('Height, from 24 months'));
    assert.ok(page.both.includes('>Height (cm)<'));
  });

  it('says when a measurement was never recorded, and drops the tab that has no concept', () => {
    assert.ok(page.noHead.includes('No head circumference recorded.'));
    assert.ok(!page.noHeadConcept.includes('Head circumference-for-age'));
  });

  it('explains a missing sex or an estimated date of birth instead of plotting', () => {
    assert.ok(page.noSex.includes('Sex is not recorded as male or female'));
    assert.ok(page.estimated.includes('The date of birth is an estimate'));
    for (const html of [page.noSex, page.estimated]) {
      assert.equal(count(html, '<circle'), 0);
      assert.ok(html.includes('>94</td>'));
    }
    assert.ok(count(page.estimatedByHeight, '<circle') > 0);
  });
});

describe('growth chart extension', () => {
  it('shows the chart, that nothing is recorded, or that it is loading', () => {
    assert.ok(page.shown.html.includes('<circle'));
    assert.ok(page.none.html.includes('There are no growth measurements'));
    assert.ok(page.loading.html.includes('skeleton'));
  });

  it('says that loading failed, and does not call a refusal a failure', () => {
    for (const { html } of [page.failed, page.personFailed]) assert.ok(html.includes('The growth chart could not be loaded'));
    assert.ok(page.denied.html.includes('You do not have access to this data.'));
    assert.ok(!page.denied.html.includes('could not be loaded'));
  });

  it('is hidden from the fifth birthday, and asks nothing about an older patient', () => {
    assert.deepEqual(page.adult, { html: '', asked: [] });
    assert.equal(page.justFive.html, '');
    assert.deepEqual(page.justFive.asked, ['/ws/rest/v1/patient/p']);
  });
});
