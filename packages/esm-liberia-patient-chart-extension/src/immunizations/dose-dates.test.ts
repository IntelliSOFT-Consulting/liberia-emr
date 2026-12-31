import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { vaccineRowChanged, vaccineRowOrDateChanged, vaccineSavedInVisit } from './saved-row.ts';

/** LE-672: the same dose recorded by mistake in more than one visit, in the real form and pinned engine. */
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  warnings: Record<string, string>;
  notes: string[];
  sent: Array<{ uuid: string; voided?: boolean; members?: string[] }>;
}
type Group = Record<string, Run>;

const here = dirname(fileURLToPath(import.meta.url));
const result = spawnSync(process.execPath, [
  '--experimental-strip-types',
  '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
  '--import', resolve(here, 'form-engine-reopened-rows.mjs'),
  resolve(here, 'dose-dates.probe.mjs'),
], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
const out = JSON.parse(result.stdout) as Record<string, Group> & { thrice: Record<string, Group> };

const GIVEN = 'This vaccine has already been recorded for this patient.';
const NOT_CHECKED = 'Immunization history could not be checked. This vaccine cannot be recorded until the history is available.';
const MISFIT = 'This vaccine does not fit the other records of this patient. Correct or remove the wrong record before you change this row.';
const PAST = 'Return date must be a future date.';
const OCT = 'visit-2026-10-20';
const NOV = 'visit-2026-11-17';

const saves = (run: Run, sent: Run['sent'] = []) => assert.deepEqual([run.saved, run.errors, run.sent], [true, {}, sent]);
const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);
const routeOf = (visit: string, row: '' | '_1') => [{ uuid: `${visit}-group${row}`, members: [`${visit}-route${row} route${row}=oral`] }];
const removed = (visit: string, row: '' | '_1') => [{
  uuid: `${visit}-group${row}`, members: ['vaccine', 'route', 'return'].map((name) => `${visit}-${name}${row} voided`),
}];

describe('the same dose in two visits', () => {
  const { twice } = out;

  it('lets each visit be corrected for its other vaccines', () => {
    saves(twice.firstUnchanged);
    saves(twice.firstOther, routeOf(OCT, '_1'));
    saves(twice.secondUnchanged);
    saves(twice.secondOther, routeOf(NOV, ''));
    assert.deepEqual([twice.added.saved, twice.added.sent.map((row) => row.uuid)], [true, ['new']]);
  });

  it('names the other date on the row, and on no other row', () => {
    assert.match(twice.firstUnchanged.notes[0], /^This dose is also recorded on 17 Nov 2026 \(Immunization form\)\./);
    assert.match(twice.firstUnchanged.notes[0], /The first row has no Remove: set its Vaccine Name to "Choose an option"/);
    assert.equal(twice.firstUnchanged.notes[1], '');
    assert.match(twice.secondUnchanged.notes[1], /20 Oct 2026/);
    assert.equal(twice.secondUnchanged.notes[0], '');
  });

  it('checks a changed row, a new row and a changed date in full', () => {
    refuses(twice.route, { route: MISFIT });
    refuses(twice.returnDate, { return_date: MISFIT });
    refuses(twice.date, { route: GIVEN });
    refuses(twice.swapped, { route_1: MISFIT, return_date_1: MISFIT });
    refuses(twice.removedAndAdded, { route_2: MISFIT, return_date_2: MISFIT });
  });

  it('accepts a change that is taken back, without losing an answer', () => {
    saves(twice.routeAndBack);
    saves(twice.dateAndBack);
    saves(twice.clearedAndRestored);
    saves(twice.clearedAndRestoredBadly);
  });

  it('removes the wrong record: Remove on a later row, no Vaccine Name on the first', () => {
    saves(twice.removed, [{ uuid: `${NOV}-group_1`, voided: true }]);
    for (const run of [twice.cleared, twice.onlyRowCleared, twice.dateThenCleared]) {
      saves(run, removed(OCT, ''));
      assert.equal(run.warnings.vaccine_name, 'This vaccine will be removed from the visit when you save.');
    }
    saves(twice.clearedLater, removed(NOV, '_1'));
    saves(twice.corrected, [{ uuid: `${OCT}-group`, members: [`${OCT}-vaccine vaccine_name=ipv`] }]);
  });

  it('holds one date after the removal, and the emptied first row can be used again', () => {
    const { after } = out;
    for (const run of Object.values(after)) assert.deepEqual([run.saved, run.notes.join('')], [true, '']);
    saves(after.removed, routeOf(OCT, ''));
    saves(after.emptied, routeOf(NOV, '_1'));
    saves(after.emptiedReopened, routeOf(OCT, '_1'));
    assert.deepEqual(after.emptiedReused.sent, [
      { uuid: `${OCT}-group`, members: ['new vaccine_name=ipv', 'new route=oral', 'new return_date=2099-01-05'] },
    ]);
  });

  it('is refused when the history cannot be read, holds hidden values, or holds an unreadable date', () => {
    refuses(twice.historyDown, { route: NOT_CHECKED, route_1: NOT_CHECKED });
    refuses(twice.hidden, { route: NOT_CHECKED, route_1: NOT_CHECKED });
    refuses(twice.unreadable, { route: NOT_CHECKED });
  });
});

describe('the same dose in three visits, or twice on one day', () => {
  it('lets each visit be corrected, and names every other date', () => {
    for (const [date, row] of [['2026-10-20', '_1'], ['2026-11-17', ''], ['2026-12-15', '']] as const) {
      const visit = out.thrice[date] as unknown as Group;
      saves(visit.unchanged);
      saves(visit.other, routeOf(`visit-${date}`, row));
    }
    const { unchanged } = out.thrice['2026-10-20'] as unknown as Group;
    assert.match(unchanged.notes[0], /17 Nov 2026 \(Immunization form\) and 15 Dec 2026/);
  });

  it('refuses one more', () => {
    refuses(out.thrice.newDuplicate as unknown as Run, { route_1: NOT_CHECKED });
  });

  it('same day: names the date and lets the visit be corrected', () => {
    saves(out.sameDay.other, routeOf(OCT, '_1'));
    assert.match(out.sameDay.unchanged.notes[0], /also recorded on 20 Oct 2026/);
  });
});

describe('a new duplicate', () => {
  it('is refused, as a new row or by a change of vaccine', () => {
    refuses(out.refused.newDuplicate, { route_1: GIVEN });
    refuses(out.refused.changedToDuplicate, { route: GIVEN });
  });
});

describe('Td, HPV and Pediatric Pfizer', () => {
  const { td, hpv, pfizer } = out;

  it('lets the other vaccine be corrected in each visit', () => {
    saves(td.first, routeOf(OCT, ''));
    saves(td.second, routeOf(NOV, '_1'));
    saves(td.thrice);
    saves(hpv.first, routeOf(OCT, '_1'));
    saves(hpv.second, routeOf(NOV, ''));
    saves(pfizer.first, routeOf(OCT, '_1'));
    saves(pfizer.second);
  });

  it('names a tetanus date of an antenatal form', () => {
    saves(td.antenatal, routeOf(OCT, ''));
    assert.match(td.antenatal.notes[1], /also recorded on 20 Sept? 2026 \(antenatal form\)/);
  });

  it('still refuses a new duplicate, a dose too early, a changed row or date, and unread history', () => {
    refuses(td.newDuplicate, { route_1: 'This Td dose is already recorded.' });
    refuses(td.tooSoon, { route_1: 'This Td dose is not due yet. The previous tetanus dose and the required interval have not been met.' });
    refuses(td.tdRoute, { route_1: MISFIT });
    refuses(hpv.date, { route: GIVEN, route_1: 'HPV1 is already given.' });
    refuses(hpv.historyDown, { route: NOT_CHECKED, route_1: 'HPV cannot be given because immunization history could not be resolved.' });
  });
});

describe('a stored return date that has passed', () => {
  const { pastReturn } = out;

  it('does not stop a correction of the visit', () => {
    saves(pastReturn.unchanged);
    saves(pastReturn.other, routeOf(OCT, '_1'));
    saves(pastReturn.route, routeOf(OCT, ''));
    saves(pastReturn.restored);
  });

  it('is refused when it, the vaccine or the visit date is changed', () => {
    refuses(pastReturn.returnDate, { return_date: PAST });
    refuses(pastReturn.vaccine, { return_date: PAST });
    refuses(pastReturn.date, { return_date: PAST, return_date_1: PAST });
  });
});

describe('what counts as unchanged', () => {
  const stored = (id: string, value?: unknown) => ({ id, meta: { initialValue: { omrsObject: value === undefined ? null : { value } } } });
  const fields = [
    stored('vaccine_name_1', { uuid: 'opv1' }), stored('route_1', { uuid: 'oral' }), stored('return_date_1', '2026-11-17 00:00'),
    { id: 'visitDate', meta: {} },
  ];
  const values = { vaccine_name_1: 'opv1', route_1: 'oral', return_date_1: new Date(2026, 10, 17) };

  it('compares the stored vaccine and the field itself, and treats what it cannot read as changed', () => {
    for (const id of Object.keys(values)) assert.equal(vaccineRowChanged(id, values, fields), false, id);
    assert.equal(vaccineRowChanged('route_1', { ...values, vaccine_name_1: 'opv2' }, fields), true);
    assert.equal(vaccineRowChanged('return_date_1', { ...values, return_date_1: null }, fields), true);
    assert.equal(vaccineRowChanged('route', values, fields), true);
    assert.equal(vaccineRowChanged('route_1', values, undefined), true);
    assert.equal(vaccineRowChanged('other', values, fields), true);
  });

  it('compares the route and return date of a stored row that never had a vaccine', () => {
    const without = [stored('vaccine_name'), stored('route', { uuid: 'oral' }), stored('return_date')];
    assert.equal(vaccineRowChanged('route', { route: 'oral' }, without), false);
    assert.equal(vaccineRowChanged('route', { route: 'other' }, without), true);
    assert.equal(vaccineRowChanged('route', { route: 'oral', vaccine_name: 'opv1' }, without), true);
    assert.equal(vaccineRowChanged('return_date', { route: 'oral' }, without), true);
  });

  it('counts an entered visit date, or a form without one, as a change', () => {
    assert.equal(vaccineRowOrDateChanged('route_1', values, fields, 'visitDate'), false);
    assert.equal(vaccineRowOrDateChanged('route_1', values, fields, 'missing'), true);
    const entered = [...fields.slice(0, 3), { id: 'visitDate', meta: { submission: { newValue: new Date() } } }];
    assert.equal(vaccineRowOrDateChanged('route_1', values, entered, 'visitDate'), true);
  });

  it('needs the visit, its date and the vaccine to match', () => {
    const encounter = {
      uuid: 'visit', encounterDatetime: '2026-10-20T10:00:00.000+0000',
      obs: [{ concept: { uuid: 'group' }, groupMembers: [{ concept: { uuid: 'question' }, value: { uuid: 'opv1' } }] }],
    };
    const input = {
      encounters: [encounter], editingEncounterUuid: 'visit', vaccineQuestionUuid: 'question', vaccineConceptUuid: 'opv1',
      evaluationDate: new Date(2026, 9, 20) as unknown,
    };
    assert.equal(vaccineSavedInVisit(input), true);
    for (const change of [
      { editingEncounterUuid: '' }, { editingEncounterUuid: 'other' }, { vaccineConceptUuid: 'opv2' }, { evaluationDate: new Date(2026, 9, 21) },
      { evaluationDate: undefined }, { encounters: [{ ...encounter, voided: true }] }, { encounters: [{ ...encounter, encounterDatetime: undefined }] },
    ]) assert.equal(vaccineSavedInVisit({ ...input, ...change }), false, JSON.stringify(change));
  });
});

describe('with a chart extension older than the form', () => {
  it('saves a correction, and still refuses a return date in the past', () => {
    saves(out.older.other, routeOf(OCT, '_1'));
    assert.equal(out.older.other.notes[0], '');
    refuses(out.older.past, { return_date: PAST, return_date_1: PAST });
  });
});
