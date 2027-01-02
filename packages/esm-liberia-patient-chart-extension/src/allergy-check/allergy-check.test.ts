import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { actionOf, checkUrl, inBasket, notes, type AllergyWarning, type MedicineCheck } from './allergy-check.ts';

const warning: AllergyWarning = { allergy: 'QA one', by: 'INGREDIENT', ingredient: 'QA one' };
const group: AllergyWarning = { allergy: 'QA group', by: 'GROUP', ingredient: 'QA two' };
const check = (part: Partial<MedicineCheck> = {}): MedicineCheck => ({ known: true, warnings: [warning], reason: null, ...part });
const state = { enabled: true, status: 'LISTED' as const, notCompared: [] as string[] };
const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));

describe('allergy check', () => {
  it('says that nothing matches only when everything was compared', () => {
    assert.deepEqual(notes(state, true, []), ['compared']);
    assert.deepEqual(notes(state, true, [warning]), []);
    assert.deepEqual(notes({ ...state, notCompared: ['typed'] }, true, []), ['notCompared']);
    assert.deepEqual(notes({ ...state, notCompared: ['typed'] }, false, [warning]), ['notCompared', 'unknownMedicine']);
    assert.deepEqual(notes({ ...state, status: 'NOT_RECORDED' }, true, []), ['notRecorded']);
    assert.deepEqual(notes({ ...state, status: 'NONE' }, false, []), []);
    assert.deepEqual(notes({ ...state, enabled: false }, true, []), ['off']);
  });

  it('asks for the reason in the basket, and never for a medicine that is stopped', () => {
    assert.equal(inBasket(check(), 'NEW'), 'reasonMissing');
    assert.equal(inBasket(check(), 'RENEW'), 'reasonMissing');
    assert.equal(inBasket(check({ reason: 'Discussed' }), 'NEW'), 'reasonGiven');
    assert.equal(inBasket(check(), 'DISCONTINUE'), 'nothing');
    assert.equal(inBasket(check({ warnings: [] }), 'NEW'), 'nothing');
    assert.equal(inBasket(undefined, 'NEW'), 'nothing');
  });

  it('finds what the basket does with a medicine of this client', () => {
    const items = { p: { medications: [{ action: 'DISCONTINUE', drug: { uuid: 'a' } }, { action: 'RENEW', drug: { uuid: 'b' } }], labs: [{ action: 'NEW' }] }, q: { medications: [{ action: 'NEW', drug: { uuid: 'a' } }] } };
    assert.equal(actionOf(items, 'p', 'a'), 'DISCONTINUE');
    assert.equal(actionOf(items, 'p', 'b'), 'RENEW');
    assert.equal(actionOf(items, 'p', 'c'), undefined);
    assert.equal(actionOf(undefined, 'p', 'a'), undefined);
    assert.equal(actionOf({ p: { m: [{ action: 'DISCONTINUE', drug: { uuid: 'a' } }, { action: 'NEW', drug: { uuid: 'a' } }] } }, 'p', 'a'), 'NEW');
  });

  it('builds the address', () => assert.equal(checkUrl('/ws/rest/v1', 'p', 'order', 'o'), '/ws/rest/v1/liberiaemr/allergycheck/p?order=o'));

  it('stands in the slots of the pinned apps', () => {
    const routes = JSON.parse(readFileSync(path('../routes.json'), 'utf8')) as { extensions: Array<{ name: string; slot: string }> };
    const slots = routes.extensions.filter(({ name }) => name.startsWith('liberia-allergy-')).map(({ slot }) => slot);
    assert.deepEqual(slots.sort(), ['allergy-list-pills-slot', 'drug-order-form-actions-slot', 'order-item-additional-info-slot', 'prescription-action-button-slot', 'visit-context-header-slot']);
  });
});

describe('allergy check on the pages', () => {
  const reason = { text: 'Took it before', allergies: ['QA group'], by: 'QA Clinician', when: '2027-01-02' };
  const run = spawnSync(process.execPath, ['--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('allergy-check.probe.mjs')],
    { encoding: 'utf8', input: JSON.stringify({ warning, group, reason }) });
  if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);
  const page = JSON.parse(run.stdout.trim().split('\n').pop() as string) as Record<string, string>;

  it('names the allergy and why it matches', () => {
    assert.ok(page.ingredient.includes('Recorded allergy: QA one. This medicine contains QA one.'));
    assert.ok(page.group.includes('QA two is in the same group.'));
  });

  it('never reads as "no allergy" when something was not compared', () => {
    for (const name of ['never', 'typed', 'unknown', 'off', 'notRead', 'matched', 'added']) {
      assert.ok(!/do not match|no allerg(y|ies) (was |were )?found|no known/i.test(page[name]), name);
    }
    assert.ok(page.typed.includes('typed name; Peanuts') && page.typed.includes('cannot be compared'));
    assert.ok(page.never.includes('Ask the client'));
    assert.ok(page.compared.includes('do not match this medicine by ingredient or by listed group'));
    assert.equal(page.none, '');
  });

  it('shows the reason with who gave it, and an allergy that the prescriber did not answer', () => {
    assert.ok(page.withReason.includes('Took it before') && page.withReason.includes('QA Clinician') && !page.withReason.includes('has not given a reason'));
    assert.ok(page.added.includes('has not given a reason for this allergy'));
    assert.ok(page.removed.includes('Took it before') && !page.removed.includes('Allergy warning'));
    assert.equal(page.nothing + page.hidden, '');
  });
});
