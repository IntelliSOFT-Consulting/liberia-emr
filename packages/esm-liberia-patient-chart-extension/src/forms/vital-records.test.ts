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
    resolve(here, 'vital-records.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
const probe = JSON.parse(result.stdout);
const c = (name: string) => probe.ids[`concept.${name}`];
const failing = (errors: Record<string, string>) => Object.keys(errors).sort();
const shows = (visible: string[], ...ids: string[]) => ids.forEach((id) => assert.ok(visible.includes(id), id));
const hides = (visible: string[], ...ids: string[]) => ids.forEach((id) => assert.ok(!visible.includes(id), id));
const EXTERNAL = ['external_date', 'external_description', 'external_place'];
const INFANT = ['multiple_pregnancy', 'hours_survived', 'birth_weight', 'gestational_age_at_birth', 'mother_age', 'maternal_conditions'];

describe('the questions for a birth notification', () => {
  it('are all optional on the Third Stage form, so they never hold up a delivery record', () => {
    for (const id of ['birth_date', 'head_circumference', 'congenital_abnormality', 'baby_name', 'father_name', 'informant_name', 'birth_attendant']) {
      assert.ok(probe.forms.delivery.ids.includes(id), id);
      assert.ok(!probe.forms.delivery.required.includes(id), id);
    }
  });

  it('are the same on Birth Record, with the details of each baby in the group of the Third Stage form', () => {
    assert.deepEqual(probe.late.errors, {});
    for (const id of ['birth_outcome', 'birth_date', 'sex', 'head_circumference', 'baby_name']) assert.equal(probe.late.obs[id][2], c('mch.baby-delivered'), id);
    for (const id of ['father_name', 'gestational_age_at_birth', 'place_of_birth']) assert.equal(probe.late.obs[id][2], null, id);
    for (const id of probe.forms.late.ids.filter((one: string) => !/note$|^encounterDate$|^place_of_birth|^delivery_method$/.test(one))) {
      assert.ok(probe.forms.delivery.ids.includes(id), id);
    }
  });

  it('ask of a late record only what is always known', () => {
    assert.deepEqual(failing(probe.blank.late.errors), ['birth_date', 'birth_outcome', 'place_of_birth', 'sex']);
    assert.deepEqual(failing(probe.lateFuture), ['birth_date']);
    assert.deepEqual(failing(probe.daysNotWeeks), ['gestational_age_at_birth']);
  });
});

describe('the Death Notification form', () => {
  it('asks only for the day and the place, and says when nobody can certify', () => {
    assert.deepEqual(failing(probe.blank.death.errors), ['date_of_death', 'place_of_death']);
  });

  it('keeps the causes in the words of the certifier: no list and no suggestion', () => {
    for (const line of 'abcd') {
      assert.ok(!probe.forms.death.choices.includes(`cause_${line}`));
      assert.ok(!probe.forms.death.choices.includes(`interval_${line}`));
    }
    assert.deepEqual(probe.adult.errors, {});
    assert.deepEqual(probe.adult.obs.cause_a.slice(0, 2), [c('death.cause-a'), 'A']);
    assert.equal(probe.adult.obs.time_of_death[1], '14:30');
  });

  it('does not accept a line below an empty line, or a time without a condition', () => {
    assert.deepEqual(failing(probe.skippedLine), ['cause_c', 'interval_b']);
    assert.match(probe.skippedLine.cause_c, /line b first/);
  });

  it('shows each part only where it applies', () => {
    hides(probe.disease, ...EXTERNAL);
    shows(probe.accident, ...EXTERNAL);
    hides(probe.man, 'pregnant', 'pregnancy_timing');
    hides(probe.adult.visible, 'pregnancy_timing', ...INFANT);
    shows(probe.adult.visible, 'pregnant');
    shows(probe.pregnant, 'pregnancy_timing', 'pregnancy_contributed');
    shows(probe.infant, ...INFANT);
    shows(probe.noBirthDate, ...INFANT);
    assert.deepEqual(failing(probe.grams), ['birth_weight']);
  });

  it('refuses a death before the birth, and accepts one on the same day', () => {
    assert.match(probe.deathBeforeBirth.date_of_death, /before the date of birth/);
    assert.deepEqual(probe.deathOnDayOfBirth, {});
  });

  it('takes the date of death from the chart', () => {
    assert.equal(probe.filled.marked, '2026-12-29');
    assert.ok(!probe.filled.notMarked);
  });

  it('has no part for a stillbirth', () => assert.ok(!probe.forms.death.ids.some((id: string) => /still/.test(id))));
});

describe('the content', () => {
  it('has each answer in the dictionary, and no UUID in a form', () => {
    for (const [name, form] of Object.entries(probe.forms) as Array<[string, { hardCodedUuid: boolean; answers: Record<string, string[]> }]>) {
      assert.equal(form.hardCodedUuid, false, name);
      for (const [concept, answers] of Object.entries(form.answers)) {
        if (!probe.conceptAnswers[concept]) continue;
        assert.deepEqual([...answers].sort(), [...probe.conceptAnswers[concept]].sort(), concept);
      }
    }
  });
});
