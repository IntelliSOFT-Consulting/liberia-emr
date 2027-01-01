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
    resolve(here, 'postnatal-return-date.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string): string => probe.ids[`concept.${name}`];
const { antenatal } = probe.forms;

it('has a concept that books and a postnatal service to book', () => {
  assert.equal(probe.bookingConcept, c('ciel.return-visit-date'));
  const uuid = probe.ids['appointmentservicedefinitions.postnatal-care'];
  assert.deepEqual(probe.services.filter(([id]: [string]) => id === uuid), [[uuid, '', 'Postnatal Care']]);
});

for (const [name, key] of [['mother', 'pnc-visit'], ['newborn', 'newborn-pnc']]) {
  const form = probe.forms[name];
  const runs = probe.runs[name];

  describe(`return date on the ${name}'s postnatal form`, () => {
    it('is on a new version of the form', () => {
      assert.deepEqual([form.version, form.uuid, form.encounter], ['1.2', probe.ids[`form.${key}`], 'Postnatal Visit']);
    });

    it('is the last question, and the antenatal one except that it is optional', () => {
      assert.equal(form.order.at(-1), 'returnDate');
      const { questionInfo, ...question } = form.questions.returnDate;
      const { required, ...antenatalQuestion } = antenatal.questions.returnDate;
      assert.deepEqual(question, antenatalQuestion);
      assert.equal(required, true);
      assert.deepEqual(form.questions.encounterDate, antenatal.questions.encounterDate);
      assert.match(questionInfo, /books an appointment/);
      assert.match(questionInfo, /died or has been transferred/);
      // The sources give different schedules, so the form names none.
      assert.doesNotMatch(questionInfo, /\d/);
    });

    it('saves nothing when it is blank, so nothing is booked', () => {
      assert.deepEqual(runs.blank, { errors: {}, obs: [] });
    });

    it('saves the day chosen on the concept that books', () => {
      assert.deepEqual(runs.dated.errors, {});
      assert.deepEqual(runs.dated.obs.map((o: any) => [o.concept, o.value]), [[c('ciel.return-visit-date'), '2027-01-04']]);
    });

    it('may be the day of the visit, not before', () => {
      assert.deepEqual(runs.sameDay.errors, {});
      assert.deepEqual(runs.early.errors, { returnDate: 'Return date cannot be before the current visit date.' });
    });

    it('edits the saved date, and removes it when it is cleared', () => {
      assert.deepEqual(runs.moved.errors, {});
      assert.deepEqual(runs.moved.obs.map((o: any) => [o.uuid, o.value]), [['saved-obs', '2027-01-11']]);
      assert.deepEqual(runs.cleared, { errors: {}, obs: [{ uuid: 'saved-obs', voided: true }] });
    });
  });
}
