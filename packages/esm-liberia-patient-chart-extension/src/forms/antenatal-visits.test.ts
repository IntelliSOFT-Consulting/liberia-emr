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
    resolve(here, 'antenatal-visits.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string): string => probe.ids[`concept.${name}`];
const { initial, followup, national } = probe.definitions;

describe('ANC forms', () => {
  it('uses new versions of the two MCH forms and withdraws the national one', () => {
    assert.deepEqual([initial.version, initial.uuid], ['1.6', probe.ids['form.anc-initial']]);
    assert.deepEqual([followup.version, followup.uuid], ['1.5', probe.ids['form.anc-followup']]);
    assert.ok(initial.published && followup.published);
    // Same version, so saved records keep their form. Not retired: Initializer cannot create a retired form.
    assert.deepEqual([national.version, national.published, national.retired], ['1.2', false, false]);
  });

  it('puts the tetanus section in the same place on both forms', () => {
    for (const labels of probe.sections) {
      const at = labels.indexOf('Tetanus Toxoid (TT/Td)');
      assert.deepEqual([labels[at - 1], labels[at + 1]], ['Preventive Interventions', 'Management Notes']);
    }
  });

  it('asks the same tetanus questions, checked as on the national form', () => {
    for (const n of [1, 2, 3, 4, 5]) {
      assert.deepEqual(initial.questions[`tt${n}`], followup.questions[`tt${n}`]);
      assert.deepEqual(initial.questions[`tt${n}_gate`], followup.questions[`tt${n}_gate`]);
      const question = followup.questions[`tt${n}`];
      assert.equal(question.questionOptions.concept, c(`national.date-of-tt${n}`));
      assert.equal(question.questionOptions.concept, national.questions[`tt${n}`].questionOptions.concept);
      assert.deepEqual(question.validators.slice(1), national.questions[`tt${n}`].validators);
      assert.equal(
        followup.questions[`tt${n}_gate`].questionOptions.calculate.calculateExpression,
        national.questions[`tt${n}_gate`].questionOptions.calculate.calculateExpression,
      );
    }
  });

  it('asks for the return date the same way on both forms', () => {
    assert.deepEqual(followup.questions.returnDate, initial.questions.returnDate);
    assert.deepEqual(followup.questions.encounterDate, initial.questions.encounterDate);
  });
});

describe('a contact saved on Initial and on Follow-up', () => {
  it('writes blood pressure, gestational age, fundal height, heart rate and return date to the same concepts', () => {
    for (const name of ['initial', 'followup']) {
      const { errors, obs } = probe.runs[name].routine;
      assert.deepEqual(errors, {}, name);
      assert.deepEqual(obs.systolicBloodPressure, [c('ciel.5085'), 118]);
      assert.deepEqual(obs.diastolicBloodPressure, [c('ciel.5086'), 76]);
      assert.deepEqual(obs.gestationalAge, [c('ciel.gestational-age'), 24]);
      assert.deepEqual(obs.fundalHeight, [c('ciel.fundal-height'), 23]);
      assert.deepEqual(obs.fetalHeartTone, [c('ciel.fetal-heart-rate'), 140]);
      assert.equal(obs.returnDate[0], c('ciel.return-visit-date'));
      assert.ok(!Object.keys(obs).some((id) => /^tt/.test(id)), 'an empty tetanus section saves nothing');
    }
  });
});

for (const name of ['initial', 'followup']) {
  const runs = probe.runs[name];
  describe(`ANC ${name}`, () => {
    it('saves doses given before the EMR, without the helper fields', () => {
      const { errors, obs } = runs.withDates;
      assert.deepEqual(errors, {});
      assert.equal(obs.tt1[0], c('national.date-of-tt1'));
      assert.match(obs.tt1[1], /^2019-03-05/);
      assert.match(obs.tt2[1], /^2019-04-09/);
      assert.deepEqual(Object.keys(obs).filter((id) => /^tt/.test(id)).sort(), ['tt1', 'tt2']);
    });

    it('shows a dose already on file, and nothing when there is none', () => {
      assert.deepEqual([runs.known.recorded, runs.known.showsRecorded], ['TT1: 5 Oct 2026', true]);
      assert.equal(runs.routine.showsRecorded, false);
      assert.equal(runs.viewing.showsRecorded, false);
      assert.equal(runs.knownSameDate.recorded, 'TT1: 5 Oct 2026');
    });

    it('refuses another date for the same dose, a future date, and any date when history cannot be read', () => {
      assert.deepEqual(runs.knownOtherDate.errors, { tt1: 'Date of TT1 does not match a Td dose already recorded for this patient.' });
      assert.deepEqual(runs.futureDose.errors, { tt1: 'Future dates not allowed' });
      assert.deepEqual(runs.unreadable.errors, { tt1: 'Date of TT1 cannot be saved because tetanus/Td history could not be checked.' });
      assert.match(runs.unreadable.recorded, /could not be checked/);
      assert.deepEqual(runs.knownSameDate.errors, {});
    });

    it('lets a wrong date be corrected on the visit that recorded it', () => {
      assert.deepEqual(runs.correcting.errors, {});
      assert.equal(runs.correcting.showsRecorded, false);
    });

    it('needs a return date on or after the visit', () => {
      assert.deepEqual(runs.noReturnDate.errors, { returnDate: 'Field is mandatory' });
      assert.deepEqual(runs.earlyReturn.errors, { returnDate: 'Return date cannot be before the current visit date.' });
      assert.deepEqual(runs.sameDayReturn.errors, {});
    });

    it('stops at the highest pressures the server accepts', () => {
      assert.deepEqual(runs.pressureAtLimit.errors, {});
      assert.deepEqual(Object.keys(runs.pressureOverLimit.errors).sort(), ['diastolicBloodPressure', 'systolicBloodPressure']);
    });
  });
}

it('still saves on a chart extension without the recorded-doses text', () => {
  assert.deepEqual(probe.runs.olderExtension.errors, {});
  assert.equal(probe.runs.olderExtension.showsRecorded, false);
});
