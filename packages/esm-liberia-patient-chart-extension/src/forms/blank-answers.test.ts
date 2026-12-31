import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

/**
 * An emptied number (LE-676) and an answer in a group whose question is hidden (LE-677) are not saved, in the
 * real forms and the pinned form engine.
 */
type Sent = Record<string, unknown>;
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  sent: Sent;
  values: Record<string, unknown>;
}
type Probe = Record<'number' | 'hidden', Record<string, Run>>;

const here = dirname(fileURLToPath(import.meta.url));

/** The library as published, or with the rules of the image's patches. */
function probe(patched: boolean): Probe {
  const result = spawnSync(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    ...(patched ? ['--import', resolve(here, '../immunizations/form-engine-reopened-rows.mjs')] : []),
    resolve(here, 'blank-answers.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
  return JSON.parse(result.stdout);
}

const published = probe(false);
const out = probe(true);
const saves = (run: Run, sent: Sent) => assert.deepEqual([run.saved, run.errors, run.sent], [true, {}, sent]);
const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);

describe('a number that is typed and cleared on the Triage form', () => {
  const { number } = out;

  it('is saved as 0 in the engine as published', () => {
    assert.equal(published.number.emptied.saved, true);
    assert.equal(published.number.emptied.sent.weight, 0);
    assert.equal(published.number.editedMandatory.sent.weight, 0);
  });

  it('blocks the save when it is mandatory', () => {
    assert.equal(number.complete.saved, true);
    assert.equal(number.complete.sent.weight, 12);
    refuses(number.emptied, { weight: 'Field is mandatory' });
    assert.equal('weight' in number.emptied.sent, false);
    refuses(number.editedMandatory, { weight: 'Field is mandatory' });
  });

  it('is not saved when it is optional, and a saved one is voided', () => {
    assert.equal(number.optional.saved, true);
    assert.equal('muac' in number.optional.sent, false);
    saves(number.edited, { muac: 'voided' });
  });

  it('leaves no calculated score or BMI', () => {
    assert.equal(number.complete.values.whz, -0.59);
    assert.equal(number.emptied.values.whz, null);
    assert.equal(number.editedMandatory.values.bmi, null);
    assert.equal(number.editedMandatory.sent.bmi, 'voided');
  });

  it('is still 0 when 0 is typed', () => {
    assert.equal(number.optional.sent.pain_score, 0);
    saves(number.editedToZero, { pain_score: 0 });
  });
});

describe('an answer in a group whose question is hidden', () => {
  const { hidden } = out;
  const YES = '1065AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';
  const NO = '1066AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA';

  it('is saved in the engine as published', () => {
    const kept = { previously_treated_for_tb: NO, date_tb_treatment_was_started: '2020-01-05' };
    assert.deepEqual(published.hidden.hidden.sent.previously_treated_for_tb_group, kept);
    assert.equal('date_tb_treatment_was_started' in (published.hidden.edited.sent.previously_treated_for_tb_group as Sent), false);
  });

  it('is left out of a new TB screening, and saved while its question is shown', () => {
    const shown = { previously_treated_for_tb: YES, date_tb_treatment_was_started: '2020-01-05' };
    assert.equal(hidden.hidden.saved, true);
    assert.deepEqual(hidden.hidden.sent.previously_treated_for_tb_group, { previously_treated_for_tb: NO });
    assert.deepEqual(hidden.shown.sent.previously_treated_for_tb_group, shown);
    assert.deepEqual(hidden.back.sent.previously_treated_for_tb_group, shown);
    // A calculated 0 outside the group is kept.
    assert.equal(hidden.hidden.sent.total_score, 0);
  });

  it('is removed from a saved TB screening', () => {
    saves(hidden.unchanged, {});
    saves(hidden.edited, { previously_treated_for_tb_group: { previously_treated_for_tb: NO, date_tb_treatment_was_started: 'voided' } });
  });

  it('is left out of, and removed from, an OPD consultation', () => {
    const group = (run: Run) => Object.keys(run.sent.disposition_group as Sent);
    assert.deepEqual(group(hidden.referralShown), ['outcomeDisposition', 'referralDestination', 'referralReason']);
    assert.deepEqual(group(hidden.referral), ['outcomeDisposition']);
    saves(hidden.opdEdited, {
      jaundice_group: { jaundice: NO, jaundiceClinicalFindings: 'voided' },
      followup_group: { followupRequired: NO, followupDate: 'voided' },
    });
  });

  it('does not remove the finding of another question that was saved without a path', () => {
    saves(hidden.otherFinding, {});
  });

  it('is never one that a form needs: a question in a group that is always hidden saves nothing', () => {
    const packages = resolve(here, '../../../../content-packages');
    const always: string[] = [];
    for (const pkg of readdirSync(packages)) {
      const forms = join(packages, pkg, 'configuration/backend_configuration/ampathforms');
      let files: string[] = [];
      try {
        files = readdirSync(forms).filter((name) => name.endsWith('.json'));
      } catch {
        continue;
      }
      for (const file of files) {
        const form = JSON.parse(readFileSync(join(forms, file), 'utf8'));
        const groups = form.pages.flatMap((page) => page.sections ?? []).flatMap((section) => section.questions ?? [])
          .filter((question) => question.type === 'obsGroup');
        for (const child of groups.flatMap((group) => group.questions ?? [])) {
          if (String(child.hide?.hideWhenExpression ?? child.hide).trim() !== 'true') continue;
          always.push(child.id);
          assert.equal(child.type !== 'obs' || child.questionOptions.isTransient === true, true, `${file}: ${child.id} would not be saved`);
        }
      }
    }
    assert.deepEqual(always.sort(), ['already_captured_gate', 'hpv_gate', 'pediatric_pfizer_gate', 'td_gate']);
  });
});
