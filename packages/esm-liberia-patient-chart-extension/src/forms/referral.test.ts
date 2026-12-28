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
    resolve(here, 'referral.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const ids = probe.ids;
const c = (name: string) => ids[`concept.${name}`];

const FEEDBACK = [
  'referral_accepted',
  'arrival_date',
  'receiver_name',
  'receiver_position',
  'services_provided',
  'referral_outcome',
  'closed_date',
];
const savedBy = (run: { obs: [string, string, unknown][] }) =>
  Object.fromEntries(run.obs.map(([id, concept, value]) => [id, [concept, value]]));

describe('Referral in the pinned form engine', () => {
  it('requires urgency, direction, facility and reason, and nothing else', () => {
    assert.deepEqual(Object.keys(probe.blank.errors).sort(), [
      'direction',
      'receiving_facility',
      'referral_reason',
      'urgency',
    ]);
    assert.deepEqual(probe.minimum.errors, {});
  });

  it('can be saved with no feedback, so it stays open', () => {
    assert.deepEqual(probe.sent.errors, {});
    for (const id of FEEDBACK) {
      assert.ok(probe.sent.questions.includes(id), id);
      assert.ok(!(id in savedBy(probe.sent)), id);
    }
  });

  it('saves every answer on its concept', () => {
    const saved = savedBy(probe.sent);
    assert.deepEqual(saved.urgency, [c('national.referral-urgency'), c('ciel.queue-emergency')]);
    assert.deepEqual(saved.direction, [c('national.referral-direction'), c('national.referral-direction-up')]);
    assert.deepEqual(saved.receiving_facility, [c('national.referral-receiving-facility'), 'Example Hospital']);
    assert.deepEqual(saved.referral_reason, [c('ciel.164359'), 'Needs a caesarean section']);
    assert.deepEqual(saved.transport, [c('national.referral-transport'), c('national.referral-transport-ambulance')]);
    assert.equal(probe.sent.obs.length, 9);
  });

  it('shows the referral again when it is edited later, and adds only the feedback', () => {
    const { arrived } = probe;
    assert.deepEqual(arrived.errors, {});
    assert.equal(arrived.opened.receiving_facility, 'Example Hospital');
    assert.equal(arrived.opened.urgency, c('ciel.queue-emergency'));
    // Nothing recorded at the referral is sent again, changed or voided.
    assert.deepEqual(Object.keys(savedBy(arrived)).sort(), ['arrival_date', 'receiver_name', 'referral_accepted']);
    assert.deepEqual(savedBy(arrived).arrival_date, [c('national.referral-arrival-date'), '2026-12-01']);
  });

  it('updates the same encounter and keeps the referring provider when a colleague adds feedback', () => {
    const { encounter } = probe.closedLater;
    assert.deepEqual(probe.closedLater.errors, {});
    assert.equal(encounter.uuid, 'referral-encounter-uuid');
    assert.equal(encounter.encounterProviders[0].provider.uuid, 'referrer-uuid');
    assert.equal(encounter.encounterProviders[1].provider, 'colleague-uuid');
    assert.deepEqual(savedBy(probe.closedLater).closed_date, [c('national.referral-closed-date'), '2026-12-05']);
  });

  it('can be closed when the client never arrived', () => {
    assert.deepEqual(probe.neverWent.errors, {});
    assert.deepEqual(Object.keys(savedBy(probe.neverWent)).sort(), ['closed_date', 'referral_outcome']);
  });

  it('refuses dates that cannot be right, and half a closing', () => {
    const { errors } = probe;
    assert.deepEqual(Object.keys(errors.futureArrival), ['arrival_date']);
    assert.deepEqual(Object.keys(errors.earlyArrival), ['arrival_date']);
    assert.deepEqual(Object.keys(errors.earlyClosing), ['closed_date']);
    assert.deepEqual(Object.keys(errors.closedBeforeArrival), ['closed_date']);
    assert.deepEqual(Object.keys(errors.closedWithoutOutcome), ['referral_outcome']);
    assert.deepEqual(Object.keys(errors.outcomeWithoutDate), ['closed_date']);
    // An emergency can arrive without having been accepted.
    assert.deepEqual(errors.refusedButArrived, {});
  });
});

describe('Referral content', () => {
  it('names every concept by variable and offers only answers its concept has', () => {
    assert.ok(probe.rawConcepts.length > 0);
    for (const concept of probe.rawConcepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    assert.equal(probe.hardCodedUuid, false);
    assert.equal(Object.keys(probe.conceptAnswers).length, 4);
    for (const [concept, answers] of Object.entries(probe.conceptAnswers)) {
      assert.deepEqual(probe.answers[concept], answers, concept);
    }
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = { radio: 'Coded', date: 'Date', text: 'Text', textarea: 'Text' };
    for (const [concept, rendering] of probe.renderings) {
      if (concept === c('ciel.164359')) continue; // Text in the CIEL export, not in our CSV.
      assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  // The DAK follow-up times (same day, 14 days) are only proposed.
  it('has no time limit and calculates nothing', () => {
    assert.deepEqual(probe.calculated, []);
    assert.equal(probe.warnings, false);
    for (const rule of probe.rules) assert.doesNotMatch(rule, /\d/, rule);
  });

  it('is on the forms menu and saves on its own encounter type', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Referral').forms, [probe.form.name]);
    assert.deepEqual(probe.encounterTypes, [probe.form.encounter]);
  });
});
