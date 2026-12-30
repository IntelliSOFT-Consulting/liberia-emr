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
    resolve(here, 'srh-visit.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string) => probe.ids[`concept.${name}`];
const ids = (visible: string[]) => new Set(visible);
const savedBy = (run: { obs: unknown[][] }) => Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));

describe('SRH Visit in the pinned form engine', () => {
  it('requires only the visit date, and saves nothing for a skipped question', () => {
    assert.deepEqual(probe.required, ['encounterDate']);
    assert.deepEqual(probe.blank.errors, {});
    assert.deepEqual(probe.blank.obs, []);
  });

  it('saves every answer on its concept and shows it again', () => {
    assert.deepEqual(probe.full.errors, {});
    assert.equal(probe.full.obs.length, 21);
    const saved = savedBy(probe.full);
    assert.deepEqual(saved.symptom_days, [c('duration-of-symptoms'), 4]);
    assert.deepEqual(saved.treatment_details, [c('srh.treatment-details'), 'As written by the provider']);
    assert.deepEqual(saved.condoms_given, [c('srh.condoms-given'), 0]);
    assert.deepEqual(saved.partner_method, [c('srh.partner-method'), c('srh.method-client')]);
    assert.deepEqual(saved.follow_up_date, [c('srh.follow-up-date'), '2027-01-02']);
    assert.deepEqual(probe.reopened.errors, {});
    assert.deepEqual(probe.reopened.visible, probe.full.visible);
    assert.ok(!probe.reopened.obs.some(([, state]: string[]) => state === 'voided'));
  });

  it('works for men and women, and points to antenatal care only for a client known to be pregnant', () => {
    assert.ok(ids(probe.blank.visible).has('pregnant'));
    assert.ok(ids(probe.unknownSex).has('pregnant'));
    assert.deepEqual(probe.male.blank, probe.blank.visible.filter((id: string) => id !== 'pregnant'));
    assert.deepEqual(probe.male.saved.errors, {});
    assert.equal(probe.male.saved.obs.length, 2);
    assert.ok(!probe.male.corrected.obs.some(([, state]: string[]) => state === 'voided'));
    assert.ok(ids(probe.pregnant).has('antenatal_note'));
    for (const visible of [probe.blank.visible, probe.notPregnant]) assert.ok(!ids(visible).has('antenatal_note'));
    assert.doesNotMatch(probe.notes.antenatal_note, /STI|syphilis|HIV|risk/i);
  });

  it('keeps "not disclosed" apart from "no symptoms"', () => {
    assert.deepEqual(savedBy(probe.notDisclosed).symptoms, [c('srh.symptoms'), c('srh.not-disclosed')]);
    for (const visible of [probe.noSymptoms, probe.notDisclosed.visible]) assert.ok(!ids(visible).has('symptom_days'));
    assert.deepEqual(probe.errors.symptomsNone, ['symptoms']);
    assert.deepEqual(probe.errors.symptomsNotDisclosed, ['symptoms']);
    assert.deepEqual(probe.errors.syndromeNone, ['syndrome']);
    assert.deepEqual(probe.errors.testsNone, ['tests']);
  });

  it('refuses answers that cannot be right', () => {
    assert.deepEqual(probe.errors.otherWithoutText, ['other_symptom', 'other_syndrome']);
    assert.deepEqual(probe.errors.numbers, ['symptom_days', 'condoms_given']);
    assert.deepEqual(probe.errors.earlyFollowUp, ['follow_up_date']);
    assert.deepEqual(probe.errors.sameDayFollowUp, []);
  });

  it('points to the emergency form for lower abdominal pain, without listing signs', () => {
    assert.ok(!ids(probe.blank.visible).has('emergency_note'));
    for (const visible of [probe.painSymptom, probe.painSyndrome]) assert.ok(ids(visible).has('emergency_note'));
    assert.match(probe.notes.emergency_note, /does not check for an emergency/);
  });

  it('asks about the partner one step at a time', () => {
    const steps = ['partner_response', 'partner_method', 'partner_done'];
    const shown = (visible: string[]) => steps.filter((id) => visible.includes(id));
    assert.deepEqual(shown(probe.notOffered), []);
    assert.deepEqual(shown(probe.offered), ['partner_response', 'partner_done']);
    assert.deepEqual(shown(probe.accepted), steps);
    assert.deepEqual(shown(probe.notWanted), ['partner_response']);
    // It can be recorded at a later visit, where nothing is offered again.
    assert.deepEqual(savedBy(probe.doneAtLaterVisit), { partner_done: [c('srh.partner-done'), c('ciel.yes')] });
    const voided = probe.withdrawn.filter(([, state]: string[]) => state === 'voided').map(([id]: string[]) => id);
    assert.deepEqual(voided.sort(), ['stored-partner_done', 'stored-partner_method']);
  });
});

describe('SRH Visit content', () => {
  it('names every concept by variable and offers exactly the answers its concept has', () => {
    for (const concept of probe.concepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(probe.hardCodedUuid, false);
    assert.deepEqual(probe.answers, probe.conceptAnswers);
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = { radio: 'Coded', checkbox: 'Coded', date: 'Date', text: 'Text', textarea: 'Text', number: 'Numeric' };
    for (const [concept, rendering] of probe.renderings) {
      if (concept === c('duration-of-symptoms')) continue; // In concepts.csv.
      assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  it('suggests no syndrome, medicine or dose', () => {
    assert.deepEqual(probe.calculated, []);
    assert.equal(probe.warnings, false);
    for (const text of probe.wording) assert.doesNotMatch(text, /\b(mg|tablets?|\w+cillin|\w+mycin|\w+azole|cef\w+)\b/i, text);
  });

  it('asks nothing about sexual behaviour and no name of a partner', () => {
    for (const text of probe.wording) assert.doesNotMatch(text, /number of partners|sex with|sexual (history|behaviou?r|orientation)|sex work|condom use/i, text);
    assert.match(probe.notes.partner_note, /Do not write the name of a partner/);
  });

  it('keeps results with the laboratory', () => {
    assert.ok(!probe.classes.includes('Test'));
    const asked = probe.renderings.map(([concept]: string[]) => concept);
    for (const test of ['ciel.165303', 'ciel.1040', 'ciel.299', 'hiv.test-result']) assert.ok(!asked.includes(c(test)), test);
  });

  it('books no appointment', () => {
    assert.equal(probe.bookingConcept, c('ciel.return-visit-date'));
    assert.ok(!probe.renderings.some(([concept]: string[]) => concept === probe.bookingConcept));
  });

  it('is on the forms menu under a name that does not say why the client came', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Sexual and Reproductive Health').forms, ['SRH Visit']);
    assert.deepEqual(probe.form, { name: 'SRH Visit', encounter: 'SRH Visit' });
  });

  it('names Manage General Consultation to view and to edit its encounter type', () => {
    const entry = probe.ids['privilege.manage-general-consultation'];
    assert.ok(entry);
    assert.deepEqual(probe.encounterTypes, [[probe.ids['encountertype.srh-visit'], 'SRH Visit', entry, entry]]);
  });

  it('is in no chart widget or other setting apart from the forms menu', () => {
    assert.ok(probe.configs.length > 5);
    for (const config of probe.configs) assert.doesNotMatch(config, /var\.(concept\.srh\.|form\.srh-|encountertype\.srh-)/);
  });
});
