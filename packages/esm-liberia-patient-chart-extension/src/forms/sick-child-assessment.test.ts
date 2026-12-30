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
    resolve(here, 'sick-child-assessment.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string) => probe.ids[`concept.${name}`];
const missing = (visible: string[], from: string[] = probe.blank.visible) => from.filter((id) => !visible.includes(id));

const CLASSIFICATIONS = [
  'danger_classification',
  'cough_classification',
  'dehydration_classification',
  'diarrhoea_classification',
  'fever_classification',
  'measles_classification',
  'ear_classification',
  'nutrition_classification',
  'anaemia_classification',
];
const PLAN = ['treatment_given', 'treatment_details', 'advice', 'followup_date', 'referral_needed', 'referral_note'];

describe('Sick Child Assessment in the pinned form engine', () => {
  it('needs only the visit date, and shows every question before anything is answered', () => {
    assert.deepEqual(probe.required, ['encounterDate']);
    assert.deepEqual(probe.blank.errors, {});
    assert.deepEqual(probe.blank.obs, []);
    assert.deepEqual(missing(probe.blank.visible, Object.keys(probe.hides)), [
      'young_infant_note',
      'older_child_note',
      'danger_signs_found',
    ]);
  });

  it('saves every answer on its concept', () => {
    assert.deepEqual(probe.full.errors, {});
    const saved = Object.fromEntries(probe.full.obs.map(([id, concept, value]: string[]) => [id, [concept, value]]));
    assert.deepEqual(saved.respiratory_rate, [c('ciel.respiratory-rate'), 85]);
    assert.deepEqual(saved.malariaRdt, [c('ciel.1643'), c('ciel.703')]);
    assert.deepEqual(saved.oedema_grade, [c('nutrition.oedema-grade'), c('ciel.1498')]);
    assert.deepEqual(saved.cough_classification, [c('sick-child.cough-classification'), c('ciel.114100')]);
    assert.deepEqual(saved.deworming_date, [c('sick-child.deworming-date'), '2026-12-26']);
    assert.deepEqual(saved.followup_date, [c('ciel.followup-date'), '2026-12-28']);
    for (const id of ['danger_signs', 'dehydration_signs', 'diarrhoea_classification', 'treatment_given']) {
      assert.equal(probe.full.obs.filter(([saved]: string[]) => saved === id).length, 2, id);
    }
    // 38 questions answered, four of them with two answers.
    assert.equal(probe.full.obs.length, 42);
  });

  it('opens a saved form again without changing it', () => {
    assert.deepEqual(probe.reopened.errors, {});
    assert.deepEqual(probe.reopened.obs, []);
  });

  it('never makes treatment, follow-up or referral depend on another answer', () => {
    for (const id of PLAN) assert.ok(!(id in probe.hides), id);
    assert.deepEqual(probe.onlyFollowUpAndReferral.errors, {});
    assert.deepEqual(
      probe.onlyFollowUpAndReferral.obs.map(([id]: string[]) => id),
      ['followup_date', 'referral_needed'],
    );
  });

  it('hides details only when the answer is No or None', () => {
    assert.deepEqual(probe.allNo.errors, {});
    assert.deepEqual(missing(probe.allNo.visible), [
      'danger_signs_missing',
      'cough_days',
      'chest_indrawing',
      'stridor',
      'cough_classification',
      'diarrhoea_days',
      'blood_in_stool',
      'dehydration_signs',
      'skin_pinch',
      'dehydration_classification',
      'diarrhoea_classification',
      'fever_days',
      'ear_days',
      'ear_classification',
    ]);
    // Difficult breathing is still blank, so nothing is hidden yet.
    assert.deepEqual(missing(probe.coughOnlyNo), []);
  });

  it('removes the diarrhoea answers when the answer becomes No', () => {
    const voided = probe.noDiarrhoeaAfterAll.filter(([, state]: string[]) => state === 'voided').map(([id]: string[]) => id);
    assert.ok(voided.includes('stored-diarrhoea_days'));
    assert.ok(voided.includes('stored-dehydration_classification'));
    assert.ok(!voided.includes('stored-cough_classification'));
  });

  it('reminds the user about danger signs, and says what a danger sign needs', () => {
    assert.ok(probe.blank.visible.includes('danger_signs_missing'));
    assert.ok(probe.full.visible.includes('danger_signs_found'));
    assert.ok(!probe.full.visible.includes('danger_signs_missing'));
    assert.ok(!probe.allNo.visible.includes('danger_signs_found'));
    // A sign counts even if None is ticked by mistake.
    assert.ok(probe.signAndNone.includes('danger_signs_found'));
  });

  it('refuses answers that cannot be right', () => {
    const { errors } = probe;
    assert.deepEqual(errors.noneAndSign, ['danger_signs', 'dehydration_signs', 'ear_signs']);
    assert.deepEqual(errors.halfDay, ['cough_days', 'fever_days']);
    assert.deepEqual(errors.rate, ['respiratory_rate']);
    assert.deepEqual(errors.muac, ['muac']);
    assert.deepEqual(errors.head, ['head_circumference']);
    assert.deepEqual(errors.medicineOnly, ['deworming_date']);
    assert.deepEqual(errors.dateOnly, ['deworming_medicine']);
    assert.deepEqual(errors.futureDeworming, ['deworming_date']);
    assert.deepEqual(errors.earlyFollowUp, ['followup_date']);
  });
});

describe('Sick Child Assessment outside 2 months up to 5 years', () => {
  const offered = (visible: string[]) => CLASSIFICATIONS.filter((id) => visible.includes(id));

  it('offers the classifications from the 2-month date until the day before the fifth birthday', () => {
    const { ages } = probe;
    for (const age of ['twoMonths', 'fourYears', 'noBirthDate']) {
      assert.deepEqual(offered(ages[age]), CLASSIFICATIONS, age);
      assert.ok(!ages[age].includes('young_infant_note') && !ages[age].includes('older_child_note'), age);
    }
    for (const age of ['oneMonth', 'fiveYears']) assert.deepEqual(offered(ages[age]), [], age);
    assert.ok(ages.oneMonth.includes('young_infant_note') && !ages.oneMonth.includes('older_child_note'));
    assert.ok(ages.fiveYears.includes('older_child_note') && !ages.fiveYears.includes('young_infant_note'));
  });

  it('hides nothing else for a young infant, and saves', () => {
    assert.deepEqual(missing(probe.ages.oneMonth), CLASSIFICATIONS);
    assert.deepEqual(probe.infantSaved.errors, {});
    assert.equal(probe.infantSaved.obs.length, 3);
    assert.match(probe.notes.young_infant_note, /does not cover the young infant assessment.*Do not delay care/);
    assert.match(probe.notes.older_child_note, /Do not delay care/);
  });

  it('keeps a saved classification when the date of birth is corrected later', () => {
    assert.deepEqual(offered(probe.ageCorrected.visible), CLASSIFICATIONS);
    assert.deepEqual(probe.ageCorrected.obs, []);
  });

  it('asks for head circumference up to 24 months', () => {
    assert.ok(probe.ages.headAt24.includes('head_circumference'));
    assert.ok(!probe.ages.headAt25.includes('head_circumference'));
  });
});

describe('Sick Child Assessment content', () => {
  it('uses the WHO IMCI classification names', () => {
    assert.deepEqual(
      CLASSIFICATIONS.map((id) => probe.labels[id]),
      [
        ['Very severe disease'],
        ['Severe pneumonia or very severe disease', 'Pneumonia', 'Cough or cold'],
        ['Severe dehydration', 'Some dehydration', 'No dehydration'],
        ['Severe persistent diarrhoea', 'Persistent diarrhoea', 'Dysentery'],
        ['Very severe febrile disease', 'Malaria', 'Fever: no malaria'],
        ['Severe complicated measles', 'Measles with eye or mouth complications', 'Measles'],
        ['Mastoiditis', 'Acute ear infection', 'Chronic ear infection', 'No ear infection'],
        [
          'Complicated severe acute malnutrition',
          'Uncomplicated severe acute malnutrition',
          'Moderate acute malnutrition',
          'No acute malnutrition',
        ],
        ['Severe anaemia', 'Anaemia', 'No anaemia'],
      ],
    );
  });

  it('calculates nothing, warns about nothing, and never reads a measurement to classify', () => {
    assert.deepEqual(probe.calculated, []);
    assert.equal(probe.warnings, false);
    for (const [id, rule] of Object.entries<string>(probe.hides)) {
      assert.doesNotMatch(rule, /respiratory_rate|muac|_days|oedema|malariaRdt|skin_pinch|indrawing|stridor/, id);
    }
  });

  it('gives no dose or threshold', () => {
    const numbers = probe.wording.filter((line: string) => /\d/.test(line.replace(/\b(2|24) months\b|\b5 years\b/g, '')));
    assert.deepEqual(numbers, []);
  });

  it('says that it does not refer, order or diagnose', () => {
    assert.match(probe.notes.referral_note, /does not send a referral.*\*\*Referral\*\* form/);
    assert.match(probe.notes.treatment_note, /does not order, dispense or charge/);
    assert.match(probe.notes.diagnosis_note, /not a diagnosis/);
  });

  // The engine finds a missing answer by its concept, so two questions must never share one.
  it('gives every question its own concept, by variable, with only the answers it has', () => {
    for (const concept of probe.concepts) assert.match(concept, /^\$\{var\.concept\.[^}]+\.uuid\}$/);
    const uuids = probe.concepts.map((token: string) => probe.ids[token.slice(6, -6)]);
    assert.equal(new Set(uuids).size, uuids.length);
    assert.equal(probe.hardCodedUuid, false);
    assert.equal(Object.keys(probe.conceptAnswers).length, 19);
    for (const [concept, answers] of Object.entries(probe.conceptAnswers)) {
      assert.deepEqual(probe.answers[concept], answers, concept);
    }
  });

  it('asks each question in the way its concept stores it', () => {
    const type: Record<string, string> = {
      radio: 'Coded',
      checkbox: 'Coded',
      number: 'Numeric',
      date: 'Date',
      textarea: 'Text',
    };
    for (const [concept, rendering] of probe.renderings) {
      if (concept in probe.dataTypes) assert.equal(probe.dataTypes[concept], type[rendering], concept);
    }
  });

  it('is on the forms menu and saves on its own encounter type', () => {
    const sections = probe.menu['@openmrs/esm-patient-forms-app'].formSections;
    assert.deepEqual(sections.find((s: { name: string }) => s.name === 'Child Health').forms, [probe.form.name]);
    assert.deepEqual(probe.encounterTypes, [probe.form.encounter]);
  });
});
