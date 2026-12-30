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
    resolve(here, 'hiv.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids = probe.ids;
const c = (name: string) => ids[`concept.${name}`];
const v = (name: string) => ids[name];
const errorsOf = (run: { errors: Record<string, string> }) => Object.keys(run.errors).sort();
const savedBy = (run: { obs: [string, string, unknown][] }) =>
  Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));
const TEST = ['test_reason', 'test_result'];

describe('HIV Testing in the pinned form engine', () => {
  const { testing } = probe;

  it('asks for consent first and nothing else until it is given', () => {
    assert.deepEqual(testing.blank.visible, ['encounterDate', 'consent']);
    assert.deepEqual(errorsOf(testing.blank), ['consent']);
    assert.deepEqual(testing.consented.visible, ['encounterDate', 'consent', ...TEST]);
    assert.deepEqual(errorsOf(testing.consented), ['test_reason']);
  });

  it('ends when the client declines, and saves only the consent answer', () => {
    for (const run of [testing.declined, testing.declinedAfterAnswers]) {
      assert.deepEqual(run.visible, ['encounterDate', 'consent']);
      assert.deepEqual(run.errors, {});
      assert.deepEqual(savedBy(run), { consent: [c('hiv.test-consent'), c('ciel.no')] });
    }
  });

  it('removes the saved test answers when consent is corrected to No', () => {
    const { withdrawn } = probe;
    assert.deepEqual(withdrawn.errors, {});
    const voided = withdrawn.encounter.obs.filter((obs: { voided?: boolean }) => obs.voided);
    assert.deepEqual(
      voided.map((obs: { uuid: string }) => obs.uuid.replace('obs-rfe-forms-', '')).sort(),
      ['linkage', ...TEST],
    );
  });

  /** Why a form with hidden answers is covered, and why the server refuses its save (ADR 0016). */
  it('would remove answers it could not read', () => {
    const { openedHidden } = probe;
    assert.deepEqual(openedHidden.visible, ['encounterDate', 'consent']);
    const voided = openedHidden.encounter.obs.filter((obs: { voided?: boolean }) => obs.voided);
    assert.deepEqual(voided.map((obs: { uuid: string }) => obs.uuid.replace('obs-rfe-forms-', '')).sort(), ['linkage', ...TEST]);
  });

  it('can be saved before the final result is known', () => {
    assert.deepEqual(testing.pending.errors, {});
    assert.ok(!('test_result' in savedBy(testing.pending)));
  });

  it('asks about linkage to care only after a positive result', () => {
    assert.ok(!testing.negative.visible.includes('linkage'));
    assert.ok(!testing.inconclusive.visible.includes('linkage'));
    assert.deepEqual(testing.negative.errors, {});
    assert.deepEqual(testing.inconclusive.errors, {});
    assert.deepEqual(errorsOf(testing.positive), ['linkage']);
    assert.deepEqual(probe.linked.errors, {});
    assert.deepEqual(savedBy(probe.linked), {
      consent: [c('hiv.test-consent'), c('ciel.yes')],
      test_reason: [c('hiv.test-reason'), c('hiv.test-reason-client')],
      test_result: [c('hiv.test-result'), c('ciel.703')],
      linkage: [c('hiv.linkage'), c('hiv.linkage-here')],
    });
  });
});

describe('HIV Care Visit in the pinned form engine', () => {
  const { care } = probe;

  it('requires only the follow-up status', () => {
    assert.deepEqual(errorsOf(care.blank), ['follow_up_status']);
    assert.deepEqual(care.minimum.errors, {});
  });

  it('saves every answer on its concept', () => {
    assert.deepEqual(care.complete.errors, {});
    const saved = savedBy(care.complete);
    assert.deepEqual(saved.enrolment_date, [c('hiv.enrolment-date'), '2026-12-28']);
    assert.deepEqual(saved.who_stage, [c('hiv.who-stage'), c('hiv.who-stage-2')]);
    assert.deepEqual(saved.art_regimen, [c('hiv.art-regimen'), 'As written by the provider']);
    assert.deepEqual(saved.art_line, [c('hiv.art-line'), c('hiv.art-line-1')]);
    assert.deepEqual(saved.adherence, [c('hiv.adherence'), c('hiv.adherence-good')]);
    assert.deepEqual(saved.viral_load, [c('ciel.856'), 250000]);
    assert.equal(care.complete.obs.filter(([id]: [string]) => id === 'preventive_therapy').length, 2);
    assert.equal(care.complete.obs.length, 12);
  });

  it('takes a number or below detection, with a date, and no half answer', () => {
    assert.deepEqual(care.undetected.errors, {});
    assert.deepEqual(savedBy(care.undetected).viral_load_undetected, [c('ciel.1305'), c('ciel.1306')]);
    assert.deepEqual(care.zero.errors, {});
    assert.deepEqual(errorsOf(care.bothLoads), ['viral_load']);
    assert.deepEqual(errorsOf(care.loadWithoutDate), ['viral_load_date']);
    assert.deepEqual(errorsOf(care.undetectedWithoutDate), ['viral_load_date']);
    assert.deepEqual(errorsOf(care.dateWithoutLoad), ['viral_load_date']);
  });

  it('refuses dates that cannot be right, and None with another therapy', () => {
    assert.deepEqual(errorsOf(care.lateEnrolment), ['enrolment_date']);
    assert.deepEqual(errorsOf(care.futureStart), ['art_start_date']);
    assert.deepEqual(errorsOf(care.pastNextVisit), ['next_visit_date']);
    assert.deepEqual(errorsOf(care.noneAndOther), ['preventive_therapy']);
    assert.deepEqual(care.none.errors, {});
  });

  it('does not ask for a next visit after a death', () => {
    assert.ok(!care.died.visible.includes('next_visit_date'));
    assert.deepEqual(care.died.errors, {});
  });
});

describe('HIV content', () => {
  const forms = Object.values(probe.forms) as any[];

  it('names every concept by variable and offers only answers its concept has', () => {
    for (const form of forms) {
      assert.ok(form.rawConcepts.length > 0);
      for (const concept of form.rawConcepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
      assert.equal(form.hardCodedUuid, false);
    }
    const offered = Object.fromEntries(forms.flatMap((form) => form.answers));
    assert.equal(Object.keys(probe.conceptAnswers).length, 9);
    for (const [concept, answers] of Object.entries(probe.conceptAnswers)) assert.deepEqual(offered[concept], answers, concept);
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = { radio: 'Coded', checkbox: 'Coded', date: 'Date', text: 'Text' };
    for (const [concept, rendering] of forms.flatMap((form) => form.renderings)) {
      if (concept === c('ciel.856') || concept === c('ciel.1305')) continue; // CIEL, not in this CSV.
      assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  // The testing algorithm, regimen list and viral load schedule are not agreed.
  it('has no algorithm, threshold, dose, interval or interpretation', () => {
    for (const form of forms) {
      assert.deepEqual(form.calculated, []);
      assert.equal(form.warnings, false);
      for (const rule of form.rules) {
        assert.doesNotMatch(rule.replace(/length > 1/, ''), /\d/, rule);
        assert.doesNotMatch(rule, /suppress|failure|high|detectable/i, rule);
      }
    }
    assert.deepEqual(probe.forms.testing.limits, []);
    assert.deepEqual(probe.forms.care.limits, [['viral_load', '0', null]]);
  });

  it('is on the forms menu and saves on its own encounter types', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'HIV').forms, ['HIV Testing', 'HIV Care Visit']);
    assert.deepEqual(forms.map((form) => [form.name, form.encounter]), [
      ['HIV Testing', 'HIV Testing'],
      ['HIV Care Visit', 'HIV Care Visit'],
    ]);
  });

  it('names Manage General Consultation to view and to edit both encounter types', () => {
    const entry = v('privilege.manage-general-consultation');
    assert.ok(entry);
    assert.deepEqual(probe.encounterTypes, [
      [v('encountertype.hiv-testing'), 'HIV Testing', entry, entry],
      [v('encountertype.hiv-care-visit'), 'HIV Care Visit', entry, entry],
    ]);
  });

  it('adds no programme', () => {
    for (const text of probe.programs) assert.doesNotMatch(text, /hiv/i);
  });

  it('books no appointment', () => {
    const asked = forms.flatMap((form) => form.renderings.map(([concept]: [string]) => concept));
    assert.equal(probe.bookingConcept, c('ciel.return-visit-date'));
    assert.ok(!asked.includes(probe.bookingConcept));
    assert.equal(savedBy(probe.care.complete).next_visit_date[0], c('hiv.next-visit-date'));
  });

  it('is in no chart widget, results group or other setting apart from the forms menu', () => {
    assert.ok(probe.configs.length > 5);
    for (const config of probe.configs) assert.doesNotMatch(config, /var\.(concept\.hiv\.|form\.hiv-|encountertype\.hiv-)/);
    // A Test concept would be shown with the laboratory results.
    assert.ok(!probe.classes.includes('Test'));
  });
});
