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
    resolve(here, 'kangaroo-mother-care.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids: Record<string, string> = probe.ids;
const c = (name: string) => ids[`concept.${name}`];
const failing = (errors: Record<string, string>) => Object.keys(errors).sort();
const saved = (run: { obs: [string, string, unknown][] }) =>
  Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));
const FORMS = ['enrolment', 'daily', 'end'];

describe('Kangaroo mother care forms in the pinned form engine', () => {
  it('records a 900 g baby, to the gram', () => {
    for (const name of FORMS) assert.deepEqual(probe.smallBaby[name].errors, {}, name);
    const enrolment = saved(probe.smallBaby.enrolment);
    assert.deepEqual(enrolment.birth_weight, [c('ciel.birth-weight'), 0.9]);
    assert.deepEqual(enrolment.gestational_age_at_birth, [c('kmc.gestational-age-at-birth'), 27]);
    const daily = saved(probe.smallBaby.daily);
    assert.deepEqual(daily.weight, [c('ciel.weight-kg'), 0.905]);
    assert.deepEqual(daily.skin_to_skin_hours, [c('kmc.skin-to-skin-hours'), 20.5]);
  });

  it('keeps one history with Newborn PNC', () => {
    const daily = saved(probe.smallBaby.daily);
    const newborn = probe.newbornConcepts;
    assert.equal(saved(probe.smallBaby.enrolment).birth_weight[0], newborn.birthWeight);
    assert.equal(daily.weight[0], newborn.currentWeight);
    assert.equal(daily.temperature[0], newborn.temperature);
    assert.equal(daily.infant_feeding[0], newborn.infantFeeding);
    assert.equal(daily.danger_signs[0], newborn.newbornPostnatalComplications);
    assert.equal(daily.other_danger_sign_details[0], newborn.otherNewbornComplicationDetails);
  });

  it('requires only what is always known', () => {
    assert.deepEqual(failing(probe.blank.enrolment.errors), ['enrolment_reason', 'start_date']);
    assert.deepEqual(failing(probe.blank.daily.errors), ['danger_signs', 'skin_to_skin_hours']);
    assert.deepEqual(failing(probe.blank.end.errors), ['end_date', 'end_outcome']);
    for (const name of ['minimal', 'noHours', 'discharged']) assert.deepEqual(probe.errors[name], {}, name);
  });

  it('refuses more than 24 hours, grams in a kilogram field and dates in the future', () => {
    const { errors } = probe;
    assert.deepEqual(errors.allDay, {});
    assert.match(errors.tooManyHours.skin_to_skin_hours, /from 0 to 24/);
    assert.deepEqual(failing(errors.negativeHours), ['skin_to_skin_hours']);
    assert.match(errors.gramsAtBirth.birth_weight, /900 g is 0\.9/);
    assert.match(errors.grams.weight, /900 g is 0\.9/);
    assert.deepEqual(failing(errors.zeroBirthWeight), ['birth_weight']);
    assert.deepEqual(failing(errors.halfWeek), ['gestational_age_at_birth']);
    assert.match(errors.daysNotWeeks.gestational_age_at_birth, /completed weeks/);
    assert.deepEqual(failing(errors.notATemperature), ['temperature']);
    assert.deepEqual(failing(errors.futureStart), ['start_date']);
    assert.deepEqual(failing(errors.futureEnd), ['end_date']);
  });

  it('does not accept None together with a danger sign', () => {
    assert.deepEqual(failing(probe.errors.noneAndSign), ['danger_signs']);
  });

  it('says that Died does not mark the baby as deceased, and only then', () => {
    assert.ok(probe.died.visible.includes('died_note'));
    assert.ok(!probe.smallBaby.end.visible.includes('died_note'));
    assert.deepEqual(probe.died.errors, {});
    assert.ok(probe.forms.end.notes.some((note: string) => note.includes('does not mark the baby as deceased')));
  });
});

describe('Kangaroo mother care content', () => {
  it('has no weight rule, target, minimum or alert', () => {
    assert.deepEqual(probe.errors.heavierThanReason, {});
    assert.deepEqual(probe.errors.cold, {});
    for (const name of FORMS) {
      assert.equal(probe.forms[name].decides, false, name);
      for (const rule of probe.forms[name].rules) assert.doesNotMatch(rule, /2500|2\.5/, rule);
    }
  });

  it('works without the programme, and no form is gated by it', () => {
    for (const name of FORMS) {
      assert.ok(!probe.forms[name].types.includes('programState'), name);
      assert.ok(!probe.programmeRules.includes(ids[`form.kmc-${name}`]), name);
    }
  });

  it('has only the exits that the end-of-care form offers', () => {
    const outcomes = probe.forms.end.answers[c('kmc.end-outcome')];
    assert.deepEqual(probe.states, [
      [c('kmc.state-in-care'), 'true', 'false'],
      ...outcomes.map((outcome: string) => [outcome, 'false', 'true']),
    ]);
    assert.deepEqual(outcomes, [
      c('kmc.discharged'),
      c('kmc.transferred-or-referred'),
      c('kmc.stopped-by-family'),
      c('ciel.deceased'),
    ]);
  });

  it('names every concept by variable and offers only answers its concept has', () => {
    for (const name of FORMS) {
      const form = probe.forms[name];
      assert.ok(form.rawConcepts.length > 0);
      for (const concept of form.rawConcepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
      assert.equal(form.hardCodedUuid, false);
      for (const [concept, answers] of Object.entries(form.answers) as [string, string[]][]) {
        assert.ok(probe.conceptAnswers[concept], concept);
        for (const answer of answers) assert.ok(probe.conceptAnswers[concept].includes(answer), answer);
      }
    }
  });

  // The loaded name of CIEL 137998 says bleeding, the specification says low temperature.
  it('leaves out the one danger sign whose name is in doubt', () => {
    const concept = c('mch.newborn-pnc-complications');
    const offered = probe.forms.daily.answers[concept];
    assert.deepEqual(
      probe.conceptAnswers[concept].filter((answer: string) => !offered.includes(answer)),
      [c('ciel.137998')],
    );
  });

  // Without this column OpenMRS refuses half an hour when the form is saved.
  it('lets the server store part of an hour, up to 24', () => {
    assert.deepEqual(probe.hoursConcept, ['Numeric', '', '0', '24', 'hours', 'Yes']);
  });

  it('is on the forms menu and saves on its own encounter type', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(
      sections.find((s: { name: string }) => s.name === 'Kangaroo Mother Care').forms,
      FORMS.map((name) => probe.forms[name].name),
    );
    for (const name of FORMS) assert.deepEqual(probe.encounterTypes, [probe.forms[name].encounter]);
  });
});
