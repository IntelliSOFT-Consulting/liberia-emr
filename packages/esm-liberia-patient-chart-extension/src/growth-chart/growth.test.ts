import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import {
  DAYS_PER_MONTH, buildPlot, growthRows, indexTables, isUnderFive, readMeasurements, ticks,
  type Child, type Indicator, type Measurement,
} from './growth.ts';
import { loadObservations, observationUrl } from './load-growth-data.ts';
import { loadGrowthTables } from './who-tables.ts';

const tables = indexTables(await loadGrowthTables());
const BIRTH = '2022-01-01';
const at = (day: number, time = 'T10:00:00Z') =>
  new Date(Date.parse(`${BIRTH}T00:00:00Z`) + day * 86_400_000).toISOString().slice(0, 10) + time;
let next = 0;
const item = (kind: Measurement['kind'], value: number, day: number, extra: Partial<Measurement> = {}): Measurement =>
  ({ id: `m${next++}`, kind, value, recorded: at(day), encounter: `Encounter/${day}`, oedema: false, ...extra });
const boy: Child = { sex: 'M', birthDate: BIRTH };
const girl: Child = { sex: 'F', birthDate: BIRTH };

function one(indicator: Indicator, child: Child, ...items: Measurement[]) {
  const rows = growthRows(indicator, items, child, tables);
  assert.equal(rows.length, 1);
  return rows[0];
}
const wfa = (child: Child, day: number, kg: number) => one('weightForAge', child, item('weight', kg, day));
const lhfa = (child: Child, day: number, cm: number) => one('lengthHeightForAge', child, item('height', cm, day));
const hcfa = (child: Child, day: number, cm: number) => one('headCircumferenceForAge', child, item('headCircumference', cm, day));
const wflh = (child: Child, day: number, kg: number, cm: number) =>
  one('weightForLengthHeight', child, item('weight', kg, day), item('height', cm, day));

describe("WHO anthro's own examples", () => {
  it('gives the z-scores printed in its README', () => {
    // sex, age in days, kg, cm, then length/height-for-age, weight-for-age, weight-for-height.
    const examples: Array<[Child, number, number, number, number, number, number]> = [
      [boy, 1001, 18, 120, 7.31, 2.2, -2.39],
      [girl, 1000, 15, 80, -3.5, 0.95, 4.13],
      [boy, 1010, 10, 100, 1.62, -2.76, -5.19],
      [boy, 1000, 15, 100, 1.7, 0.69, -0.29],
    ];
    for (const [child, day, kg, cm, zLen, zWei, zWfl] of examples) {
      assert.equal(lhfa(child, day, cm).z, zLen);
      assert.equal(wfa(child, day, kg).z, zWei);
      assert.equal(wflh(child, day, kg, cm).z, zWfl);
    }
    // Its flag columns: only the first length and the third weight-for-height are flagged.
    assert.deepEqual(examples.map(([child, day, , cm]) => lhfa(child, day, cm).status), ['check', 'plotted', 'plotted', 'plotted']);
    assert.deepEqual(examples.map(([child, day, kg, cm]) => wflh(child, day, kg, cm).status), ['plotted', 'plotted', 'check', 'plotted']);
  });

  it('gives the z-scores of its tests', () => {
    assert.equal(lhfa(boy, 44, 50).z, Number(((50 / 56.4833 - 1) / 0.03492).toFixed(2)));
    assert.equal(wfa(girl, 1522, 17).z, 0.24);
    assert.equal(wfa(girl, 1, 10.37).status, 'check');
    // 72.86 cm lying, less 0.7 cm, at 987 days.
    assert.equal(lhfa(boy, 987, 72.16).z, -6.09);
    assert.equal(lhfa(boy, 987, 72.16).status, 'check');
    // 24 months is 730.5 days, which WHO rounds up to 731: the height table.
    assert.equal(lhfa(girl, 731, 77.5).z, -2.55);
    assert.equal(lhfa(boy, 244, 60).z, -4.81);
    assert.ok(Math.abs((lhfa(boy, 274, 60.7).z as number) - -5.02) <= 0.02);
  });
});

describe('z-score rules', () => {
  it('stretches weight-based scores beyond 3 SD, and not the others', () => {
    // Girl, day 0: L 0.3809, M 3.2322, S 0.14171.
    const sd = (z: number) => 3.2322 * (1 + 0.3809 * 0.14171 * z) ** (1 / 0.3809);
    assert.equal(wfa(girl, 0, sd(3) + (sd(3) - sd(2)) * 1.5).z, 4.5);
    assert.equal(wfa(girl, 0, sd(-3) - (sd(-2) - sd(-3)) * 1.5).z, -4.5);
    assert.equal(hcfa(boy, 0, 34.4618 * (1 + 0.03686 * 4.5)).z, 4.5);
  });

  it('flags outside the WHO limits only', () => {
    const lhfaAt = (z: number) => lhfa(boy, 0, 49.8842 * (1 + 0.03795 * z)).status;
    assert.deepEqual([lhfaAt(6), lhfaAt(6.02), lhfaAt(-6), lhfaAt(-6.02)], ['plotted', 'check', 'plotted', 'check']);
    const hcAt = (z: number) => hcfa(boy, 0, 34.4618 * (1 + 0.03686 * z)).status;
    assert.deepEqual([hcAt(5), hcAt(5.02), hcAt(-5), hcAt(-5.02)], ['plotted', 'check', 'plotted', 'check']);
    assert.deepEqual([wfa(boy, 0, 0).status, wfa(boy, 0, -2).status, wfa(boy, -1, 3).status], ['check', 'check', 'check']);
  });

  it('covers day 0 to 60 months', () => {
    assert.equal(wfa(boy, 0, 3.3464).z, 0);
    assert.equal(wfa(girl, 1826, 18.2179).z, 0);
    // WHO allows days up to 1856 but only below 60 months, so these have no score in anthro either.
    for (const day of [1827, 1856, 1857]) {
      assert.equal(wfa(boy, day, 18).status, 'outsideTable');
      assert.equal(wflh(boy, day, 18, 110).status, 'outsideTable');
    }
  });

  it('changes from length to height at 731 days', () => {
    // The same 86 cm is 0.7 cm further up the height table.
    assert.ok((lhfa(boy, 731, 86).z as number) > (lhfa(boy, 730, 86).z as number) + 0.15);
    assert.equal(wflh(boy, 730, 12, 86).measure, 'L');
    assert.equal(wflh(boy, 731, 12, 86).measure, 'H');
    assert.equal(hcfa(boy, 730, 48).status, 'plotted');
    assert.equal(hcfa(boy, 731, 48).status, 'after24Months');
  });

  it('keeps to the range of each length and height table', () => {
    const status = (day: number, cm: number, kg: number) => wflh(boy, day, kg, cm).status;
    assert.deepEqual([status(10, 44.9, 2.4), status(10, 45, 2.4), status(700, 110, 18), status(700, 110.1, 18)],
      ['outsideTable', 'plotted', 'plotted', 'outsideTable']);
    assert.deepEqual([status(800, 64.9, 7.4), status(800, 65, 7.4), status(800, 120, 22), status(800, 120.1, 22)],
      ['outsideTable', 'plotted', 'plotted', 'outsideTable']);
  });

  it('gives no weight-based score with bilateral pitting oedema', () => {
    const swollen = { oedema: true };
    const items = [item('weight', 9, 400, swollen), item('height', 75, 400, swollen)];
    assert.deepEqual(['weightForAge', 'weightForLengthHeight', 'lengthHeightForAge'].map((name) =>
      one(name as Indicator, boy, ...items).status), ['oedema', 'oedema', 'plotted']);
  });
});

describe('when sex or age is not known', () => {
  const items = [item('weight', 9, 400), item('height', 75, 400), item('birthWeight', 3, 5)];

  it('gives no score without a sex', () => {
    const child: Child = { sex: null, birthDate: BIRTH };
    for (const name of ['weightForAge', 'lengthHeightForAge', 'weightForLengthHeight'] as const) {
      const rows = growthRows(name, items, child, tables);
      assert.ok(rows.length && rows.every((row) => row.z === null && row.status === 'noSex'));
      assert.equal(buildPlot(name, rows, child, tables), null);
    }
  });

  it('plots nothing by age when the date of birth is an estimate, but keeps weight-for-length/height', () => {
    const child: Child = { sex: 'M', birthDate: null };
    const byAge = growthRows('weightForAge', items, child, tables);
    assert.ok(byAge.every((row) => row.ageDays === null && row.z === null && row.status === 'noAge'));
    assert.equal(buildPlot('weightForAge', byAge, child, tables), null);
    assert.equal(wflh(child, 400, 9, 86.9).measure, 'L');
    assert.equal(wflh(child, 400, 9, 87).measure, 'H');
    assert.equal(wflh(child, 400, 9, 75).z, wflh(boy, 400, 9, 75).z);
  });
});

describe('measurements', () => {
  it('shows every measurement of a day, and pairs weight and height from one encounter only', () => {
    const items = [
      item('weight', 9, 400, { recorded: at(400, 'T08:00:00Z'), encounter: 'Encounter/triage' }),
      item('height', 75, 400, { recorded: at(400, 'T08:00:00Z'), encounter: 'Encounter/triage' }),
      item('weight', 9.2, 400, { recorded: at(400, 'T14:00:00Z'), encounter: 'Encounter/opd' }),
      item('weight', 9.1, 400, { recorded: at(400, 'T08:05:00Z'), encounter: 'Encounter/triage' }),
    ];
    assert.deepEqual(growthRows('weightForAge', items, boy, tables).map((row) => row.value), [9, 9.1, 9.2]);
    const pair = one('weightForLengthHeight', boy, ...items);
    assert.deepEqual([pair.value, pair.height], [9.1, 75]);
  });

  it('puts a birth weight at age 0, once for each value', () => {
    const rows = growthRows('weightForAge',
      [item('weight', 2.9, 0), item('birthWeight', 3.1, 6), item('birthWeight', 3.1, 9), item('birthWeight', 3.4, 10)], boy, tables);
    assert.deepEqual(rows.map((row) => [row.value, row.ageDays, row.atBirth]), [[3.1, 0, true], [3.4, 0, true], [2.9, 0, false]]);
  });

  it('counts the day in Liberia', () => {
    const late = item('weight', 9, 0, { recorded: '2022-01-31T23:30:00-05:00' });
    assert.equal(one('weightForAge', boy, late).ageDays, 31);
  });

  const config = {
    weightConceptUuid: 'w', heightConceptUuid: 'h', birthWeightConceptUuid: 'b', headCircumferenceConceptUuid: '',
    oedemaConceptUuid: 'oe', noOedemaConceptUuid: 'none',
  };
  const obs = (id: string, code: string, encounter: string, value: object, status = 'final') => ({
    resourceType: 'Observation', id, status, code: { coding: [{ code }] }, effectiveDateTime: at(3),
    encounter: { reference: encounter }, ...value,
  });
  const kg = (value: number) => ({ valueQuantity: { value } });
  const coded = (code: string) => ({ valueCodeableConcept: { coding: [{ code }] } });

  it('reads FHIR observations, and oedema from the same encounter', () => {
    const read = readMeasurements([
      obs('1', 'w', 'E1', kg(3)), obs('2', 'oe', 'E1', coded('mild')),
      obs('3', 'w', 'E2', kg(4)), obs('4', 'oe', 'E2', coded('none')),
      obs('5', 'w', 'E3', kg(5), 'entered-in-error'), obs('6', '', 'E3', kg(5)), obs('7', 'h', 'E3', {}),
    ], config);
    assert.deepEqual(read.map(({ id, kind, oedema }) => [id, kind, oedema]), [['1', 'weight', true], ['3', 'weight', false]]);
  });

  it('loads every page from this server, or fails', async () => {
    const page = (id: string, url?: string) => ({
      resourceType: 'Bundle', entry: [{ resource: { resourceType: 'Observation', id } }], link: url ? [{ relation: 'next', url }] : [],
    });
    const asked: string[] = [];
    const first = observationUrl('/ws/fhir2/R4', 'p 1', ['w', '', 'h', 'w']);
    assert.match(first, /subject:Patient=p%201&code=w,h&/);
    const found = await loadObservations(first, async (url) => {
      asked.push(url);
      return asked.length === 1 ? page('1', 'http://inside:8080/openmrs/ws/fhir2/R4?_getpages=x') : page('2');
    });
    assert.equal(found.length, 2);
    assert.equal(asked[1], '/ws/fhir2/R4?_getpages=x');
    await assert.rejects(loadObservations(first, async () => page('1', 'http://elsewhere/other')));
    await assert.rejects(loadObservations(first, async () => page('1', 'http://x/ws/fhir2/R4?_getpages=x')));
    await assert.rejects(loadObservations(first, async () => ({ resourceType: 'OperationOutcome' })));
  });
});

describe('the drawing', () => {
  it('has five lines, leaves out values to check, and spans what is needed', () => {
    const rows = growthRows('weightForAge', [item('weight', 7, 150), item('weight', 94, 160)], boy, tables);
    const plot = buildPlot('weightForAge', rows, boy, tables);
    assert.ok(plot);
    assert.deepEqual(plot.lines.map((line) => line.z), [3, 2, 0, -2, -3]);
    assert.deepEqual(plot.points.map((point) => point.y), [7]);
    assert.deepEqual(plot.xDomain, [0, 6]);
    assert.deepEqual(plot.lines[2].parts[0][0], [0, 3.3464]);
    const older = growthRows('weightForAge', [item('weight', 17, 1820)], boy, tables);
    assert.deepEqual(buildPlot('weightForAge', older, boy, tables)?.xDomain, [0, 60]);
  });

  it('breaks the length/height lines at 24 months', () => {
    const plot = buildPlot('lengthHeightForAge', growthRows('lengthHeightForAge', [item('height', 90, 900)], boy, tables), boy, tables);
    const [length, height] = plot?.lines[2].parts ?? [];
    assert.equal(length[length.length - 1][0], 730 / DAYS_PER_MONTH);
    assert.equal(height[0][0], 731 / DAYS_PER_MONTH);
    assert.ok(length[length.length - 1][1] - height[0][1] > 0.6);
  });

  it('draws the length and height tables apart, inside their range', () => {
    const rows = growthRows('weightForLengthHeight',
      [item('weight', 2.6, 5), item('height', 46, 5), item('weight', 22, 1800), item('height', 119, 1800)], boy, tables);
    assert.deepEqual(buildPlot('weightForLengthHeight', rows, boy, tables, 'L')?.xDomain, [45, 75]);
    assert.deepEqual(buildPlot('weightForLengthHeight', rows, boy, tables, 'H')?.xDomain, [90, 120]);
  });

  it('has round axis values', () => {
    assert.deepEqual(ticks([1.4, 21], 8), [5, 10, 15, 20]);
  });
});

describe('who it is for', () => {
  it('stops on the fifth birthday', () => {
    assert.equal(isUnderFive('2021-12-30', '2026-12-29'), true);
    assert.equal(isUnderFive('2021-12-30', '2026-12-30'), false);
    assert.equal(isUnderFive('2024-02-29', '2029-02-28'), true);
    assert.equal(isUnderFive('2024-02-29', '2029-03-01'), false);
  });
});
