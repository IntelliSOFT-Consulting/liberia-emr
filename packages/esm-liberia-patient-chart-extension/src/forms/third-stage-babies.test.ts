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
    resolve(here, 'third-stage-babies.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const { LIVE, FRESH, YES } = probe.uuids;

describe('Third Stage babies in the pinned form engine', () => {
  it('saves one obs group per baby', () => {
    assert.deepEqual(probe.created, [
      {
        concept: 'mch.baby-delivered',
        members: [
          ['ciel.birth-outcome', LIVE],
          ['national.time-at-which-the-baby-was-delivered', '07:45'],
          ['ciel.birth-weight', 2.4],
          ['mch.breastfed-within-1-hour', YES],
          ['national.total-apgar-score', 9],
        ],
      },
      {
        concept: 'mch.baby-delivered',
        members: [
          ['ciel.birth-outcome', FRESH],
          ['ciel.birth-weight', 1.9],
          ['national.total-apgar-score', 0],
        ],
      },
    ]);
    assert.deepEqual(probe.blank, []);
  });

  it('checks each baby against its own outcome, not the first baby’s', () => {
    const breastfed = ['Yes applies only to a live birth. Check the birth outcome or this answer.'];
    const signOfLife = ['A score above 0 is a sign of life. Check the birth outcome or this score.'];
    assert.deepEqual(probe.checks, {
      liveBreastfed: [],
      stillbornBreastfed: breastfed,
      stillbornBreastfedBlank: [],
      liveHeartRate: [],
      stillbornHeartRate: signOfLife,
      stillbornHeartRateZero: [],
      stillbornBreathing: signOfLife,
      noOutcome: ['Field is mandatory'],
      heavyBaby: ['Value must be lower than 10', 'Value must be between 0 and 10'],
    });
  });

  it('puts the answers back with the right baby when the form is reopened', () => {
    assert.deepEqual(probe.reopened, [
      [LIVE, 2.4, YES, 9],
      [FRESH, 1.9, '', 0],
    ]);
  });

  it('corrects one baby in place', () => {
    const changed = probe.edited.filter((group: { members: Array<unknown> }) => group.members.length);
    assert.equal(changed.length, 1);
    assert.equal(changed[0].uuid, 'group-1');
    assert.deepEqual(changed[0].members, [['obs-1-1', 2]]);
  });

  it('voids only the baby that is removed', () => {
    assert.deepEqual(probe.afterRemoval, [{ uuid: 'group-1', voided: true }]);
  });
});

describe('labour and postnatal form versions', () => {
  const root = resolve(here, '../../../..');
  const read = (path: string) => readFileSync(resolve(root, path), 'utf8');
  const mch = 'content-packages/content-liberia-mch/configuration/';
  const etl = 'modules/mambaetl/api/src/main/mamba/_etl/derived/rmncah/';

  it('keeps every frozen version in the ETL that reads the form', () => {
    const delivery = read(`${etl}sp_mamba_fact_rmncah_delivery.sql`);
    for (const key of [
      'first-and-second-stage-of-labor-and-delivery',
      '1-first-and-second-stage-of-labor-and-delivery.v1-2',
      '1-first-and-second-stage-of-labor-and-delivery.v1-3',
    ]) {
      assert.ok(delivery.includes(`'\${var.form.${key}.uuid}'`), key);
    }
    const pnc = read(`${etl}sp_mamba_fact_rmncah_mother_pnc.sql`);
    for (const key of ['pnc-visit', 'mother-pnc.v1-0', 'mother-pnc.v1-1']) {
      assert.ok(pnc.includes(`'\${var.form.${key}.uuid}'`), key);
    }
  });

  // An answer the ETL does not map leaves the method NULL, which drops the delivery from the
  // caesarean-rate denominator.
  it('maps every delivery method and place of delivery a form offers', () => {
    const pairs = [
      ['first_and_second_stage_of_labor_and_delivery-mch.json', 'delivery_method', 'sp_mamba_fact_rmncah_delivery.sql'],
      ['pnc-visit.json', 'placeOfDelivery', 'sp_mamba_fact_rmncah_mother_pnc.sql'],
    ];
    for (const [file, id, sql] of pairs) {
      const form = JSON.parse(read(`${mch}backend_configuration/ampathforms/${file}`));
      const question = form.pages
        .flatMap((page) => page.sections)
        .flatMap((section) => section.questions)
        .find((q) => q.id === id);
      for (const answer of question.questionOptions.answers) {
        assert.ok(read(etl + sql).includes(`WHEN '${answer.concept}' THEN`), `${sql}: ${answer.label}`);
      }
    }
  });

  it('offers Newborn PNC on a male newborn’s chart', () => {
    const gp = read(`${mch}backend_configuration/globalproperties/gp-forms.xml`);
    assert.match(gp, /var\.form\.pnc-visit\.uuid/);
    assert.doesNotMatch(gp, /newborn-pnc/);
  });
});

describe('Third Stage babies in the reporting ETL', () => {
  const root = resolve(here, '../../../..');
  const read = (path: string) => readFileSync(resolve(root, path), 'utf8');
  const sql = read('modules/mambaetl/api/src/main/mamba/_etl/derived/rmncah/sp_mamba_fact_rmncah_birth.sql');
  const mch = 'content-packages/content-liberia-mch/configuration';

  it('read every version of the form', () => {
    const versions = read(`${mch}/variables.properties`).match(/^var\.form\.(3-)?third-stage-of-labor-and-delivery[^=]*/gm);
    assert.ok(versions.length >= 4);
    for (const version of versions) assert.ok(sql.includes(`'\${${version}}'`), version);
  });

  it('map each birth outcome the form offers, and no other', () => {
    const form = JSON.parse(read(`${mch}/backend_configuration/ampathforms/third_stage_of_labor_and_delivery-mch.json`));
    const questions = form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions);
    const baby = questions.find((question) => question.id === 'baby');
    const outcome = baby.questions.find((question) => question.id === 'birth_outcome');
    const mapped = [...sql.matchAll(/WHEN '([^']+)' THEN '\w+'/g)].map((match) => match[1]);
    assert.deepEqual(mapped, outcome.questionOptions.answers.map((answer) => answer.concept));
  });
});
