import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

interface Run {
  saved: boolean;
  errors: Record<string, string>;
  checks: string[][];
  labels: string[];
  sent: Array<{ uuid: string; voided?: boolean; members?: string[] }>;
}
interface Probe {
  visits: Record<string, Record<string, Run>>;
  refused: Record<string, Run>;
  corrected: Record<string, Run>;
}

const here = dirname(fileURLToPath(import.meta.url));

/** The real Immunization form in the pinned form engine library, as published or with the rules of the image's patch. */
function probe(patched: boolean): Probe {
  const result = spawnSync(
    process.execPath,
    [
      '--experimental-strip-types',
      '--import',
      resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
      ...(patched ? ['--import', resolve(here, 'form-engine-reopened-rows.mjs')] : []),
      resolve(here, 'reopened-visit.probe.mjs'),
    ],
    { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
  );
  if (result.status !== 0) {
    throw new Error(result.stderr || `probe exited ${result.status}`);
  }
  return JSON.parse(result.stdout);
}

const NOT_CHECKED = 'Immunization history could not be checked. This vaccine cannot be recorded until the history is available.';
const TD_NOT_CHECKED = 'Td cannot be given because pregnancy status or tetanus history could not be checked.';
const HPV_NOT_CHECKED = 'HPV cannot be given because immunization history could not be resolved.';
const TD_PREGNANCY = 'Confirm the current pregnancy before giving Td. Pregnancy status is not recorded.';
const GIVEN = 'This vaccine has already been recorded for this patient.';
const TWICE = 'This vaccine is already entered on this form.';

/** The rows of each saved visit, and what each row says when the history cannot be read. */
const VISITS: Record<string, Array<string | undefined>> = {
  twoRoutine: [NOT_CHECKED, NOT_CHECKED],
  threeRoutine: [NOT_CHECKED, NOT_CHECKED, NOT_CHECKED],
  tdSecond: [NOT_CHECKED, TD_NOT_CHECKED],
  tdFirst: [TD_NOT_CHECKED, NOT_CHECKED],
  hpvSecond: [NOT_CHECKED, HPV_NOT_CHECKED],
  // Dose 1 of Pediatric Pfizer warns when the history cannot be read. It is not refused.
  pfizerAndHpv: [HPV_NOT_CHECKED, undefined],
  tdAndHpv: [TD_NOT_CHECKED, HPV_NOT_CHECKED],
  threeMixed: [NOT_CHECKED, TD_NOT_CHECKED, HPV_NOT_CHECKED],
};
const suffix = (index: number) => (index ? `_${index}` : '');
const ALLOWED = ['allowed', 'due'];

describe('a saved visit with several vaccines, in the library as published', () => {
  const { visits } = probe(false);

  it('cannot be saved, because the later rows are never checked', () => {
    for (const [name, rows] of Object.entries(VISITS)) {
      const { unchanged } = visits[name];
      assert.equal(unchanged.saved, false, name);
      assert.deepEqual(unchanged.checks.slice(1), rows.slice(1).map(() => ['empty', 'empty', 'empty', 'empty']), name);
      assert.deepEqual(Object.keys(unchanged.errors), rows.slice(1).map((_, index) => `route_${index + 1}`), name);
    }
  });
});

describe('a saved visit with several vaccines, with the patch of the frontend image (LE-663)', () => {
  const { visits, refused, corrected } = probe(true);
  const saves = (run: Run, name: string) => assert.deepEqual([run.saved, run.errors], [true, {}], name);
  const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);

  for (const [name, rows] of Object.entries(VISITS)) {
    const last = suffix(rows.length - 1);

    it(`${name}: every row is checked, and an unchanged visit is saved without new records`, () => {
      const { unchanged, dateChanged } = visits[name];
      assert.equal(unchanged.checks.length, rows.length);
      assert.ok(unchanged.checks.flat().every((check) => ALLOWED.includes(check)), JSON.stringify(unchanged.checks));
      saves(unchanged, 'unchanged');
      assert.deepEqual(unchanged.sent, []);
      saves(dateChanged, 'date changed');
      assert.deepEqual(dateChanged.sent, []);
    });

    it(`${name}: a change in the last row changes that row's record only`, () => {
      const { routeChanged } = visits[name];
      saves(routeChanged, 'route changed');
      assert.deepEqual(routeChanged.sent, [
        { uuid: `editing-group${last}`, members: [`editing-route${last} route${last}=oral`] },
      ]);
    });

    it(`${name}: a row can be removed or added`, () => {
      const { rowRemoved, rowAdded } = visits[name];
      saves(rowRemoved, 'removed');
      assert.deepEqual(rowRemoved.sent, [{ uuid: `editing-group${last}`, voided: true }]);
      saves(rowAdded, 'added');
      assert.deepEqual(rowAdded.sent.map((row) => [row.uuid, row.members?.length]), [['new', 3]]);
    });

    it(`${name}: is refused when the history cannot be read`, () => {
      refuses(visits[name].historyDown, Object.fromEntries(
        rows.flatMap((message, index) => (message ? [[`route${suffix(index)}`, message]] : [])),
      ));
    });
  }

  it('shows the status of a later row', () => {
    assert.equal(visits.threeMixed.unchanged.labels[2], 'Due');
  });

  it('refuses a later row for the reason that applies', () => {
    refuses(refused.tdBeforePregnancy, { route_1: TD_PREGNANCY });
    refuses(refused.tdNoPregnancy, { route_1: TD_PREGNANCY });
    refuses(refused.hpvTooYoung, { route_1: 'HPV1 cannot be given. The patient is too young.' });
    refuses(refused.hpvNotFemale, { route_1: 'HPV1 cannot be given. The patient is not eligible by sex.' });
    refuses(refused.changedToHpv2, { route_1: 'HPV2 is not yet due.' });
  });

  it('refuses a dose that another visit holds', () => {
    refuses(refused.routineGivenBefore, { route_1: GIVEN });
    refuses(refused.changedToGiven, { route_1: GIVEN });
    // Two dates for one dose are a conflict in the history, which stops the other row as well.
    refuses(refused.tdGivenBefore, { route: NOT_CHECKED, route_1: 'This Td dose is already recorded.' });
    refuses(refused.hpvGivenBefore, { route: NOT_CHECKED, route_1: 'HPV1 is already given.' });
  });

  it('refuses the same vaccine in two rows', () => {
    refuses(refused.changedToOtherRow, { vaccine_name: TWICE, vaccine_name_1: TWICE });
  });

  it('saves a corrected vaccine, on its own record', () => {
    saves(corrected.vaccineChanged, 'vaccine changed');
    assert.deepEqual(corrected.vaccineChanged.sent, [
      { uuid: 'editing-group_1', members: ['editing-vaccine_1 vaccine_name_1=bcg', 'editing-route_1 route_1=oral'] },
    ]);
  });

  it('does not check a row that was removed', () => {
    saves(corrected.tooYoungRowRemoved, 'too young row removed');
    assert.deepEqual(corrected.tooYoungRowRemoved.sent, [{ uuid: 'editing-group_1', voided: true }]);
    saves(corrected.replaced, 'replaced');
    assert.deepEqual(corrected.replaced.sent, [
      { uuid: 'new', members: ['new vaccine_name_2=pfizer1', 'new route_2=intradermal', 'new return_date_2=2099-01-05'] },
      { uuid: 'editing-group_1', voided: true },
    ]);
  });
});
