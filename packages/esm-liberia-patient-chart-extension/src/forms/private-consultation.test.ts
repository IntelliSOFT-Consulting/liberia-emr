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
    resolve(here, 'private-consultation.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string) => probe.ids[`concept.${name}`];
const shown = (visible: string[], ids: string[]) => ids.filter((id) => visible.includes(id));
const voided = (run: { obs: unknown[][] }) => run.obs.filter(([, state]) => state === 'voided').map(([id]) => String(id).replace('stored-', ''));
const savedBy = (run: { obs: unknown[][] }) => Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));

const { consents, care, referrals, injuries } = probe.groups;

describe('Private Consultation in the pinned form engine', () => {
  it('requires only the time of the visit, and saves nothing for a skipped question', () => {
    assert.deepEqual(probe.required, ['encounterDate']);
    assert.deepEqual(probe.blank.errors, {});
    assert.deepEqual(probe.blank.obs, []);
  });

  it('can be saved when every step is declined, and records each refusal', () => {
    assert.deepEqual(probe.declined.errors, {});
    const saved = savedBy(probe.declined);
    for (const id of consents.filter((id: string) => id !== 'consent_genital')) assert.equal(saved[id][1], c('ciel.no'), id);
    for (const id of care) assert.equal(saved[id][1], c('gbv.care-declined'), id);
    assert.equal(saved.safety_plan[1], c('gbv.plan-declined'));
    assert.deepEqual(shown(probe.declined.visible, [...injuries, ...referrals, 'consent_genital', 'sharing_details', 'hiv_test_result']), []);
    assert.ok(!probe.declined.visible.includes('safe_contact_details'));
  });

  it('saves every answer on its concept and shows it again', () => {
    assert.deepEqual(probe.full.errors, {});
    const saved = savedBy(probe.full);
    assert.deepEqual(saved.event_datetime, [c('gbv.event-datetime'), '2026-12-25 21:30']);
    assert.deepEqual(saved.follow_up_date, [c('gbv.follow-up-date'), '2027-01-09']);
    assert.deepEqual(saved.referral_police, [c('gbv.referral-police'), c('gbv.referral-declined')]);
    const asked = probe.renderings.length;
    assert.equal(probe.full.obs.length, asked + 1, 'two types of violence, and one answer to every other question');
    assert.deepEqual(probe.reopened.errors, {});
    assert.deepEqual(probe.reopened.visible, probe.full.visible);
    assert.deepEqual(voided(probe.reopened), []);
  });

  it('records what the indicators need: type, time, HIV test and result, PEP and emergency contraception', () => {
    const saved = savedBy(probe.full);
    assert.ok(probe.full.obs.some(([, concept, value]: string[]) => concept === c('gbv.violence-type') && value === c('gbv.type-sexual')));
    assert.deepEqual(saved.visit_kind, [c('gbv.visit-kind'), c('gbv.visit-first')]);
    assert.deepEqual(saved.care_hiv_test, [c('gbv.care-hiv-test'), c('gbv.care-given')]);
    assert.deepEqual(saved.hiv_test_result, [c('hiv.test-result'), c('ciel.664')]);
    assert.deepEqual(saved.care_pep, [c('gbv.care-pep'), c('gbv.care-given')]);
    assert.deepEqual(saved.care_ec, [c('gbv.care-ec'), c('gbv.care-given')]);
  });

  it('opens a step only after consent to it, and removes its answers when consent is withdrawn', () => {
    assert.deepEqual(shown(probe.blank.visible, [...injuries, ...referrals]), []);
    assert.deepEqual(shown(probe.examined, injuries), injuries.filter((id: string) => id !== 'injuries_genital'));
    assert.deepEqual(shown(probe.examinedFully, injuries), injuries);
    assert.deepEqual(voided(probe.declinedLater).filter((id) => !id.startsWith('consent_') || id === 'consent_genital').sort(),
      [...injuries, ...referrals, 'consent_genital', 'sharing_details'].sort());
  });

  it('shows the WHO time limits for sexual violence and while the type is not recorded, and decides nothing', () => {
    for (const visible of [probe.blank.visible, probe.sexual]) assert.ok(visible.includes('time_note'));
    assert.ok(!probe.notSexual.includes('time_note'));
    assert.deepEqual(shown(probe.notSexual, care), care, 'every kind of care can still be recorded');
    assert.match(probe.notes.time_note, /no later than 72 hours.*WHO.*2020, page 24/);
    assert.match(probe.notes.time_note, /within 5 days \(120 hours\).*pages 23 and 61 \(Step 5, Prevent pregnancy\)/);
    assert.match(probe.notes.time_note, /information only/);
    assert.deepEqual(probe.calculated, ['encounterDate']);
  });

  it('asks for an HIV result only after a test, and about pregnancy only where it can apply', () => {
    assert.ok(probe.tested.includes('hiv_test_result'));
    assert.ok(!probe.testDeclined.includes('hiv_test_result'));
    assert.ok(probe.testCorrected.visible.includes('hiv_test_result'));
    assert.ok(!voided(probe.testCorrected).includes('hiv_test_result'), 'a saved result stays until it is cleared');
    assert.deepEqual(shown(probe.male, ['care_ec', 'care_pregnancy_test']), []);
    assert.deepEqual(voided(probe.maleCorrected), [], 'a corrected sex removes nothing');
  });

  it('refuses answers that cannot be right', () => {
    assert.deepEqual(probe.errors, {
      typeAlone: ['violence_type'],
      relationshipAlone: ['relationship'],
      contactAlone: ['safe_contact'],
      eventAfterVisit: ['event_datetime'],
      eventSameMorning: [],
      timeNotKnown: ['event_time_known'],
      earlyFollowUp: ['follow_up_date'],
      sameDayFollowUp: [],
    });
  });
});

describe('Private Consultation content', () => {
  it('names every concept by variable and offers exactly the answers its concept has', () => {
    for (const concept of probe.concepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(probe.hardCodedUuid, false);
    assert.deepEqual(probe.answers, probe.conceptAnswers);
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = { radio: 'Coded', checkbox: 'Coded', date: 'Date', datetime: 'Datetime', text: 'Text', textarea: 'Text' };
    for (const [concept, rendering] of probe.renderings) {
      if (concept === c('hiv.test-result')) continue; // In hiv-national.csv.
      assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  it('gives no medicine or dose, and asks for no name', () => {
    for (const text of probe.wording) assert.doesNotMatch(text, /\b(mg|tablets?|\w+cillin|\w+mycin|\w+azole|cef\w+|levonorgestrel|ulipristal)\b/i, text);
    for (const text of probe.wording) assert.doesNotMatch(text, /^(name of|who is the)/i, text);
    assert.match(probe.notes.privacy_note, /Do not write the name of the person who did this/);
  });

  it('has a name and descriptions that do not say why the client came', () => {
    assert.equal(probe.form.name, 'Private Consultation');
    const entry = probe.ids['privilege.manage-private-consultation'];
    assert.deepEqual(probe.encounterTypes, [[probe.ids['encountertype.private-consultation'], 'Private Consultation', 'Private consultation with a named provider', entry, entry]]);
    assert.doesNotMatch(JSON.stringify(probe.form), /violence|gbv|abuse|assault|survivor/i);
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Private Consultation').forms, ['Private Consultation']);
  });

  it('adds no visit type, service, queue, flag, programme or price, and no chart widget', () => {
    assert.ok(probe.elsewhere.length > 5);
    for (const file of probe.elsewhere) assert.doesNotMatch(file, /private.consultation|\bgbv\b|gender.based|violence/i);
    for (const config of probe.configs) assert.doesNotMatch(config, /var\.(concept\.gbv\.|form\.private-|encountertype\.private-)/);
  });

  it('books no appointment, and is listed with the sensitive records', () => {
    assert.ok(!probe.renderings.some(([concept]: string[]) => concept === probe.bookingConcept));
    assert.ok(probe.sensitive.includes('${var.encountertype.private-consultation.uuid}') && probe.sensitive.includes('${var.form.private-consultation.uuid}'));
  });

  it('is opened by one role, which is not a job role', () => {
    assert.deepEqual(probe.roles, ['Private Consultation Provider']);
  });
});
