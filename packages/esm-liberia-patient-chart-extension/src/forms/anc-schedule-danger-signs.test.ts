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
    resolve(here, 'anc-schedule-danger-signs.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const c = (name: string): string => probe.ids[`concept.${name}`];
const runs = probe.runs;
const has = (name: string, ...parts: string[]) => {
  for (const part of parts) assert.ok(runs[name].schedule.includes(part), `${name}: "${part}" is not in\n${runs[name].schedule}`);
};
const hasNot = (name: string, ...parts: string[]) => {
  for (const part of parts) assert.ok(!runs[name].schedule.includes(part), `${name}: "${part}" is in\n${runs[name].schedule}`);
};
const savesCleanly = (run: { saved: boolean; errors: object }, label: string) =>
  assert.deepEqual([run.saved, run.errors], [true, {}], label);

describe('ANC contact schedule on the forms', () => {
  it('sits after the gestational age, is read-only and saves nothing', () => {
    for (const name of ['initial', 'followup']) {
      const labels = probe.sections[name];
      assert.equal(labels[labels.indexOf('ANC contact schedule') - 1], 'Maternal Assessment');
      assert.equal(probe.questions[name].ancSchedule.readonly, true);
      assert.equal(probe.questions[name].ancSchedule.questionOptions.isTransient, true);
    }
    for (const [name, run] of Object.entries<any>(runs)) {
      assert.ok(run.showsSchedule, name);
      assert.ok(!run.obs.some(([id]: string[]) => id === 'ancSchedule'), name);
    }
  });

  it('says where the gestational age comes from', () => {
    has('lateFirst', 'Gestational age at this visit: 22 weeks, as entered on this form.');
    has('firstVisitLmpOnly', '24 weeks and 1 day, worked out from the LMP: 12 Jul 2026, entered on this form');
    has('lmpFromInitial', 'The LMP gives the same: 12 Jul 2026, recorded on ANC Initial Visit on 5 Oct 2026.', '26 weeks, on 10 Jan 2027');
    has('lmpDiffers', '27 weeks, as entered on this form', 'a different one, 24 weeks and 1 day', 'The schedule below uses the entered one');
  });

  it('does not guess an unknown gestational age', () => {
    has('unknownAge', 'not known. None is entered', '- 2 Nov 2026, gestational age not recorded', 'Next contact due: not known');
    hasNot('unknownAge', 'No visit recorded here', 'about');
  });

  it('gives the next contact with its date, and says when whole weeks make the date approximate', () => {
    has('firstVisit', 'Next contact due: 26 weeks, on 10 Jan 2027.');
    has('lateFirst', 'Next contact due: 26 weeks, about 25 Jan 2027. It can be up to 6 days earlier');
  });

  it('shows a late first contact, contacts without a visit, and two visits for one contact', () => {
    has('lateFirst', 'already recorded in this pregnancy: none', 'First contact recorded at 22 weeks (this visit), after the 12-week contact');
    hasNot('lateFirst', 'No visit recorded here');
    has('missed', 'No visit recorded here for: 20 weeks (about 12 Oct 2026), 26 weeks (about 23 Nov 2026).', '- 25 Aug 2026, 13 weeks');
    hasNot('missed', 'First contact recorded at');
    has('sameWindow', 'More than one visit for the 20-week contact (20 to 25 weeks): 7 Dec 2026, this visit.');
    has('sameDay', '- 28 Dec 2026, 24 weeks, the same date as this visit');
    hasNot('sameDay', 'More than one visit');
  });

  it('has no contact after 40 weeks', () => {
    has('last', 'Next contact due: none. 40 weeks is the last contact in the schedule.');
    has('postTerm', '42 weeks, as entered', 'Next contact due: none. This pregnancy is past 40 weeks');
  });

  it('leaves out an earlier pregnancy, with or without its delivery on file', () => {
    has('afterDelivery', '- 2 Nov 2026, 12 weeks');
    hasNot('afterDelivery', '2025', '2024');
    has('noDeliveryOnFile', 'The LMP gives more than 45 weeks, so it is not used', 'Not counted, because by this gestational age they are from before this pregnancy: 3 Feb 2025');
    has('nationalForm', '- 5 Oct 2026, 12 weeks');
  });

  it('follows the gestational age as it is typed, with one load of the visits', () => {
    has('typed', '26 weeks, as entered on this form', 'Next contact due: 30 weeks');
    // The tetanus list reads two addresses, the schedule one.
    assert.equal(runs.typed.loads, 3);
  });

  it('never blocks saving or fills in the return date', () => {
    for (const name of ['unreadable', 'unreadableInitial', 'editUnreadable']) {
      savesCleanly(runs[name], name);
      has(name, 'could not be loaded', 'You can still save this form.', 'Next contact due: 26 weeks');
      hasNot(name, 'recorded in this pregnancy: none', 'First contact recorded');
    }
    for (const name of ['firstVisitLmpOnly', 'unknownAge']) {
      assert.deepEqual(Object.keys(runs[name].errors), ['gestationalAge'], 'required before this change too');
    }
    for (const name of ['initial', 'followup']) assert.equal(probe.questions[name].returnDate.questionOptions.calculate, undefined);
  });

  it('shows the schedule of the visit being edited, without counting it twice', () => {
    savesCleanly(runs.edit, 'edit');
    assert.equal(runs.edit.atOpen, runs.edit.schedule);
    has('edit', '24 weeks, as entered', '- 5 Oct 2026, 12 weeks', 'Recorded after this visit: 18 Jan 2027.');
    hasNot('edit', '28 Dec 2026', 'More than one visit');
    savesCleanly(runs.editAge, 'editAge');
    has('editAge', '26 weeks, as entered', 'Next contact due: 30 weeks');
  });
});

describe('ANC danger signs', () => {
  it('comes first, is the same on both forms and is not required', () => {
    assert.deepEqual([probe.sections.initial[0], probe.sections.followup[0]], ['Danger signs', 'Danger signs']);
    for (const id of ['ancDangerSigns', 'ancDangerSignsMissing', 'ancDangerSignsFound']) {
      assert.deepEqual(probe.questions.initial[id], probe.questions.followup[id]);
    }
    const question = probe.questions.initial.ancDangerSigns;
    assert.equal(question.required, undefined);
    assert.equal(question.questionOptions.concept, c('mch.anc-danger-signs'));
    assert.deepEqual(question.questionOptions.answers.map((answer: { label: string }) => answer.label), [
      'Vaginal bleeding', 'Convulsions', 'Severe pain', 'Fluid leaking (waters)', 'No fetal movement',
      'Severe headache', 'Blurred vision', 'Epigastric pain', 'None',
    ]);
  });

  it('points to both forms and does not repeat the blood pressure or heart rate warnings', () => {
    const [text] = probe.questions.initial.ancDangerSignsFound.value;
    assert.match(text, /urgent care and referral/);
    assert.match(text, /Emergency Assessment and Referral forms/);
    assert.doesNotMatch(text, /pressure|heart|presentation/i);
  });

  for (const name of ['initial', 'followup']) {
    const signs = probe.signs[name];
    const recorded = (run: any) => run.obs.filter(([id]: string[]) => id === 'ancDangerSigns').map(([, , value]: string[]) => value);

    it(`${name}: reminds when blank, and still saves`, () => {
      savesCleanly(signs.blank, name);
      assert.deepEqual([signs.blank.reminder, signs.blank.urgent, recorded(signs.blank)], [true, false, []]);
    });

    it(`${name}: is quiet on None and urgent on any sign`, () => {
      savesCleanly(signs.none, name);
      assert.deepEqual([signs.none.reminder, signs.none.urgent, recorded(signs.none)], [false, false, [c('ciel.1107')]]);
      savesCleanly(signs.one, name);
      assert.deepEqual([signs.one.reminder, signs.one.urgent, recorded(signs.one)], [false, true, [c('ciel.147232')]]);
      assert.deepEqual([signs.two.urgent, recorded(signs.two)], [true, [c('ciel.147232'), c('mch.anc-severe-pain')]]);
    });

    it(`${name}: refuses None together with a sign`, () => {
      assert.deepEqual(signs.both.errors, { ancDangerSigns: 'Choose either None or the signs, not both.' });
    });
  }

  it('opens and corrects a saved answer', () => {
    const { opened, corrected } = probe.signs.edit;
    savesCleanly(opened, 'opened');
    assert.deepEqual([opened.reminder, opened.urgent, opened.obs.length], [false, true, 0]);
    savesCleanly(corrected, 'corrected');
    assert.equal(corrected.urgent, false);
    assert.equal(corrected.obs.filter((obs: unknown[]) => obs[3]).length, 1, 'the old sign is voided');
    assert.deepEqual(corrected.obs.filter((obs: unknown[]) => !obs[3]).map((obs: unknown[]) => obs[2]), [c('ciel.1107')]);
  });
});

it('saves on an older chart extension: no schedule, danger signs as usual, new and edit', () => {
  for (const [name, run] of Object.entries<any>(probe.older)) {
    savesCleanly(run, name);
    assert.equal(run.showsSchedule, false, name);
  }
  assert.equal(probe.older.initial.urgent, true);
  assert.doesNotMatch(result.stderr, /No function named ancContactSchedule/);
});
