import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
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
    '--import',
    resolve(here, 'form-engine-reopened-rows.mjs'),
    resolve(here, 'infant-feeding.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const { exclusive, partial, none } = probe;

describe('Immunization form: infant feeding', () => {
  it('asks what Newborn PNC asks, with the same concept and answers', () => {
    const newborn = JSON.parse(readFileSync(resolve(
      here, '../../../../content-packages/content-liberia-mch/configuration/backend_configuration/ampathforms/newborn-pnc.json',
    ), 'utf8'));
    const same = newborn.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)
      .find((item) => item.id === 'infantFeeding').questionOptions;
    const { rendering, concept, answers } = probe.field.questionOptions;
    assert.deepEqual([rendering, answers.map((a) => a.label)], [same.rendering, same.answers.map((a) => a.label)]);
    assert.equal(same.concept, '${var.concept.mch.infant-feeding.uuid}');
    assert.equal(concept, probe.question);
    assert.deepEqual(answers.map((a) => a.concept), [exclusive, partial, none]);
  });

  it('needs no chart extension helper, stays out of the vaccine rows and is read by no other question', () => {
    assert.equal(probe.field.hide.hideWhenExpression, "dayjs(tdEncounterDate).diff(patient.birthDate, 'month') >= 6");
    assert.equal(probe.outsideRows, true);
    assert.equal(probe.readBy, 1);
  });

  it('is optional, and saves the answer given', () => {
    assert.equal(probe.field.required, undefined);
    assert.deepEqual([probe.blank.errors.infant_feeding, probe.blank.feeding], [undefined, []]);
    assert.deepEqual(probe.answers.map((run) => run.feeding), [[exclusive], [partial], [none]]);
  });

  it('is asked from birth until the day before the child is 6 months old', () => {
    assert.deepEqual(probe.dayOfBirth.feeding, [exclusive]);
    assert.deepEqual(probe.dayBeforeSixMonths.feeding, [exclusive]);
    assert.deepEqual(probe.sixMonths.feeding, []);
  });

  it('follows the visit date when it is changed', () => {
    assert.deepEqual(probe.dateMovedPast.feeding, []);
    assert.deepEqual(probe.dateMovedBack.feeding, [partial]);
  });

  it('leaves the vaccine rows as they are without it', () => {
    assert.deepEqual(probe.twoVaccines.errors, {});
    assert.equal(probe.twoVaccines.rest.filter((obs) => obs.members).length, 2);
    assert.deepEqual(probe.twoVaccinesAndFeeding.rest, probe.twoVaccines.rest);
    assert.deepEqual(probe.twoVaccinesAndFeeding.errors, {});
    assert.deepEqual(probe.twoVaccinesAndFeeding.feeding, [exclusive]);
  });

  it('keeps a saved answer, and the saved rows, when the visit is reopened after 6 months', () => {
    assert.equal(probe.reopened.opened, exclusive);
    assert.equal(probe.reopened.saved, true);
    assert.equal(probe.reopened.feeding.includes('voided'), false);
    assert.deepEqual(probe.reopened.rest, probe.reopenedWithout.rest);
    assert.deepEqual(probe.corrected.feeding, [partial]);
    assert.deepEqual(probe.corrected.rest, probe.reopenedWithout.rest);
  });

  it('removes a saved answer when the visit date is moved past 6 months', () => {
    assert.deepEqual(probe.reopenedAndMoved.feeding, ['voided']);
  });
});
