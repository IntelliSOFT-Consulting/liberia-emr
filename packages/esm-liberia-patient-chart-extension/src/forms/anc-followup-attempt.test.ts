import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const result = spawnSync(
  process.execPath,
  [
    '--experimental-strip-types',
    '--import',
    resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    resolve(here, 'anc-followup-attempt.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids = probe.ids;
const c = (name: string) => ids[`concept.${name}`];

const { runs } = probe;
const savedBy = (run: { obs: [string, string, unknown][] }) =>
  Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));
const errors = (name: string) => Object.keys(runs[name].errors).sort();

describe('Antenatal Follow-up Attempt in the pinned form engine', () => {
  it('requires the method, whether she was reached and the result, and nothing else', () => {
    assert.deepEqual(errors('blank'), ['method', 'reached', 'result']);
    for (const name of ['handedOver', 'tryAgain', 'notSure', 'transferred', 'lost', 'delivered', 'loss', 'died', 'homeVisit']) {
      assert.deepEqual(errors(name), [], name);
    }
  });

  it('saves without a visit, because a phone call is not an attendance', () => {
    assert.ok(!probe.booked.encounter.visit);
    assert.deepEqual(probe.booked.errors, {});
  });

  it('saves the new date on the concept that books the appointment', () => {
    const saved = savedBy(probe.booked);
    assert.deepEqual(saved.new_date, [probe.bookingConcept, '2027-01-04']);
    assert.deepEqual(saved.result, [c('mch.followup-result'), c('mch.followup-result-rebooked')]);
    assert.deepEqual(saved.method, [c('mch.followup-method'), c('mch.followup-method-phone')]);
    assert.deepEqual(saved.will_return, [c('mch.followup-will-return'), c('ciel.yes')]);
  });

  it('asks for a new date only when she is re-booked, and never one before the attempt', () => {
    assert.deepEqual(errors('rebookedWithoutDate'), ['new_date']);
    assert.deepEqual(errors('rebookedBeforeAttempt'), ['new_date']);
    assert.deepEqual(errors('rebookedOnTheDay'), []);
    for (const name of Object.keys(runs).filter((run) => !run.startsWith('rebooked'))) {
      assert.ok(!runs[name].visible.includes('new_date'), name);
    }
  });

  it('refuses a result that contradicts what she said', () => {
    for (const name of ['rebookedNotReached', 'rebookedRefused', 'rebookedNotSure', 'lostButReached']) {
      assert.deepEqual(errors(name), ['result'], name);
    }
  });

  it('asks for her answer only when she was reached, and for the CHW when one has the case', () => {
    assert.ok(!runs.tryAgain.visible.includes('will_return'));
    assert.ok(runs.notSure.visible.includes('will_return'));
    assert.ok(!runs.tryAgain.visible.includes('chw_name'));
    assert.ok(runs.homeVisit.visible.includes('chw_name'));
    assert.deepEqual(savedBy(runs.handedOver).chw_name, [c('mch.followup-chw'), 'Example CHW']);
  });

  it('says that the follow-up closes for the results that close it, and for no other', () => {
    for (const name of ['transferred', 'lost', 'delivered', 'loss', 'died']) {
      assert.ok(runs[name].visible.includes('closing_note'), name);
    }
    for (const name of ['handedOver', 'tryAgain', 'notSure', 'rebookedOnTheDay']) {
      assert.ok(!runs[name].visible.includes('closing_note'), name);
    }
  });

  it('removes the agreed date when the result is corrected', () => {
    const date = probe.corrected.encounter.obs.find((obs: { uuid?: string; voided?: boolean }) => obs.uuid === 'obs-rfe-forms-new_date');
    assert.equal(date?.voided, true);
    assert.deepEqual(probe.corrected.errors, {});
  });
});

describe('Antenatal Follow-up Attempt content', () => {
  it('names every concept by variable and offers exactly the answers its concept has', () => {
    for (const concept of probe.rawConcepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(probe.hardCodedUuid, false);
    assert.equal(probe.answers.length, 4);
    for (const [concept, answers] of probe.answers) assert.deepEqual(answers, probe.conceptAnswers[concept], concept);
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = { radio: 'Coded', text: 'Text', textarea: 'Text' };
    for (const [concept, rendering] of probe.renderings) {
      if (concept === probe.bookingConcept) continue; // CIEL, not in our CSV.
      assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  // The DAK leaves the grace window and the number of attempts to be agreed.
  it('has no limit on days or attempts and calculates nothing', () => {
    assert.deepEqual(probe.calculated, []);
    for (const rule of probe.rules) assert.doesNotMatch(rule, /\d/, rule);
  });

  it('has an encounter type of its own that only antenatal staff may view and edit', () => {
    const [, , name, , view, edit] = probe.encounterType;
    assert.equal(name, probe.form.encounter);
    assert.equal(view, probe.managesAnc);
    assert.equal(edit, probe.managesAnc);
  });

  // The chart's forms menu starts a visit first. The overdue list opens the form without one.
  it('is not on the forms menu of the chart', () => {
    assert.ok(!probe.menu.includes(probe.form.name));
  });
});
