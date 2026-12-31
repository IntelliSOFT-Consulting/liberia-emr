import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';
import { pageMargins } from './letter-style.ts';
import { loadLetter, loadSavedRecords, NotPrintable } from './load-letter.ts';
import * as records from './letter-records.mjs';

const path = (name: string) => fileURLToPath(new URL(name, import.meta.url));
const run = spawnSync(process.execPath, [
  '--experimental-strip-types', '--import', path('../growth-chart/growth-render-loader.mjs'), path('letter.probe.mjs'),
], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
if (run.status !== 0) throw new Error(run.stderr || `probe exited ${run.status}`);

/** What a reader sees: without the style sheet and the tags, one space between the parts. */
const text = Object.fromEntries(
  Object.entries(JSON.parse(run.stdout) as Record<string, string>).map(([name, html]) => [
    name, html.replace(/<style>.*?<\/style>/s, '').replace(/<[^>]+>/g, ' ').replace(/\s+/g, ' '),
  ]),
);
const has = (name: string, ...parts: string[]) => parts.forEach((part) => assert.ok(text[name].includes(part), `${name}: ${part}`));
const lacks = (name: string, ...parts: string[]) => parts.forEach((part) => assert.ok(!text[name].includes(part), `${name}: ${part}`));

describe('a printed referral', () => {
  it('has the labels of the form, the client, the facility and the provider', () => {
    has('referral',
      'Republic of Liberia Ministry of Health Example Health Center Example OPD Referral letter',
      'Korto Flomo Kpannah', 'MOH Health Record Number: LBR-0001234', 'Sex: Female', 'Date of birth: 12-Mar-1994', '32 yrs',
      'Date of referral 29-Dec-2026', 'Urgency Emergency', 'Direction Up (to a higher level of care)',
      'Receiving facility Example County Referral Hospital', 'Treatment given before referral Example treatment A',
      'Transport Ambulance', 'Provider: Boakai Togba Sumo', 'Name and position Signature Date',
      'Printed by Garmai Yarkpawolo , 31-Dec-2026, 08:15 · Form: Referral 1.0');
    lacks('referral', 'Not recorded', 'Dictionary name', 'estimated', 'not complete', 'OLD-1');
  });

  it('prints text as text', () => has('referral', 'with &lt;b&gt;marks&lt;/b&gt; &amp; &quot;quotes&quot;'));

  it('says which key answers are blank, and leaves out the others', () => {
    has('referralMinimal', 'Clinical summary Not recorded', 'Treatment given before referral Not recorded');
    lacks('referralMinimal', 'Transport', 'Contact');
    has('referralNoPerson', 'Sex: Not recorded', 'Date of birth: Not recorded');
  });

  it('marks an estimated date of birth and the age from it', () => {
    has('referralLong', '01-Jan-1958 (estimated)', '68 yrs (estimated)', 'ꕙꔤ محمد 陳大文');
  });

  it('has the answers of now after a correction, and names the feedback that it leaves out', () => {
    has('referralEdited', 'Corrected reason.', 'Also in the record, not on this document: Outcome and feedback; Date the referral was closed.',
      'Provider: Boakai Togba Sumo', 'Also added to this record: Garmai Yarkpawolo');
    lacks('referralEdited', 'OLD REASON', 'FEEDBACK TEXT', 'Removed Person');
  });

  it('prints an answer that the form does not ask for', () => has('referralUnknownQuestion', 'Another question KEPT ANSWER'));
});

describe('a printed discharge summary', () => {
  it('has the diagnoses by rank, the results, the medicines and the follow-up', () => {
    has('discharge', 'Discharge type Home', 'Final diagnosis Example main diagnosis Other diagnosis Example other diagnosis one Example other diagnosis two',
      'Laboratory results of this admission Example test 1:', 'Medicines to continue at home Example medicine B',
      'Home-care instructions Example instruction one', 'Follow-up date 14-Jan-2027', 'Date of this record: 29-Dec-2026');
    lacks('discharge', 'REMOVED DIAGNOSIS', 'Not recorded');
  });

  it('expects the home part only of a client who goes home', () => {
    has('dischargeMinimal', 'Home-care instructions Not recorded', 'Follow-up date Not recorded', 'Final diagnosis Not recorded');
    has('dischargeDied', 'Discharge type Died', 'Final diagnosis Not recorded');
    lacks('dischargeDied', 'at home', 'Home-care', 'Follow-up', 'Condition');
  });

  it('prints version 1.0 with the questions of version 1.0', () => {
    has('dischargeVersionOne', 'Form: Discharge Summary 1.0', 'Final diagnosis Example main diagnosis', 'Condition at discharge Improved');
    lacks('dischargeVersionOne', 'Laboratory results', 'Medicines to continue');
  });
});

describe('what is hidden or missing', () => {
  it('prints the marker and says so, and never calls a hidden value blank', () => {
    has('referralHidden', 'Some values of this record are hidden', 'Reason for referral Hidden: sensitive', 'Clinical summary Hidden: sensitive');
    lacks('referralHidden', 'Not recorded', 'hidden-sensitive-value');
    has('dischargeHidden', 'Discharge type Hidden: sensitive', 'Final diagnosis Hidden: sensitive', 'Home-care instructions Not recorded');
  });

  it('says which part could not be loaded', () => {
    has('dischargeNotLoaded', 'This document is not complete. The diagnoses could not be loaded.', 'Final diagnosis Could not be loaded');
    has('referralNotLoaded', 'The provider could not be loaded.', 'The facility could not be worked out', 'Example Outpost');
    has('referralNoForm', 'The questions of the form could not be loaded.', 'Corrected reason.', 'FEEDBACK TEXT', 'cannot number the pages');
  });
});

describe('the margin of the page', () => {
  it('cannot be broken by a translation', () => {
    const css = pageMargins({ draft: 'a"; } </style>\\', page: 'P', of: 'o' });
    assert.ok(css.includes('content: "a\\22 \\3b  \\7d  \\3c \\2f style\\3e \\5c "'), css);
  });
});

describe('loading', () => {
  const encounter = records.referrals.full;
  const answers: Record<string, unknown> = {
    sensitivevalues: { enabled: false }, encounter, patient: records.patient(), forms: records.referralForm,
  };
  const load = (changes: Record<string, unknown> = {}) => loadLetter('encounter', 'patient', '/rest', async (url) => {
    const found = { ...answers, ...changes }[/^\/rest\/(?:liberiaemr\/|o3\/)?(\w+)/.exec(url)?.[1] ?? ''];
    if (found instanceof Error) throw found;
    return found as never;
  });

  it('reads the record, the client and the form that it was saved with', async () => {
    assert.deepEqual(await load(), { encounter, patient: answers.patient, schema: records.referralForm });
  });

  it('goes on without the form only', async (test) => {
    test.mock.method(console, 'error', () => undefined);
    assert.equal((await load({ forms: new Error('offline') })).schema, null);
    for (const part of ['sensitivevalues', 'encounter', 'patient']) await assert.rejects(load({ [part]: new Error('offline') }), /offline/);
  });

  it('prints nothing while sensitive values are shown, and nothing deleted or of another client', async () => {
    const reason = (expected: string) => (error: unknown) => error instanceof NotPrintable && error.reason === expected;
    await assert.rejects(load({ sensitivevalues: { enabled: true, secondsLeft: 20 } }), reason('valuesShown'));
    await assert.rejects(load({ encounter: { ...encounter, voided: true } }), reason('gone'));
    await assert.rejects(load({ patient: records.patient({ uuid: 'other' }) }), /another patient/);
    assert.ok(await load({ sensitivevalues: { enabled: true, secondsLeft: 0 } }));
  });

  it('lists every page of the saved records of these forms, newest first', async () => {
    const { referral, dischargeSummary } = records.config;
    const row = (uuid: string, at: string, form: string, voided = false) => ({ uuid, voided, encounterDatetime: at, form: { uuid: form } });
    const list = (config = records.config) => loadSavedRecords('p', config, '/ws/rest/v1', async (url) => (
      url.includes(referral.encounterTypeUuid)
        ? { results: [row('r', '2026-12-02T08:00:00.000+0000', referral.formUuids[0]), row('gone', '2026-12-03T08:00:00.000+0000', referral.formUuids[0], true)] }
        : url.includes('startIndex')
          ? { results: [row('new', '2026-12-09T08:00:00.000+0000', dischargeSummary.formUuids[1])] }
          : {
            results: [row('old', '2026-12-01T08:00:00.000+0000', dischargeSummary.formUuids[0]), row('note', '2026-12-08T08:00:00.000+0000', 'ward-round')],
            links: [{ rel: 'next', uri: `http://host/openmrs${url}&startIndex=100` }],
          }) as never);
    assert.deepEqual((await list()).map((one) => [one.uuid, one.kind]), [['new', 'dischargeSummary'], ['r', 'referral'], ['old', 'dischargeSummary']]);
    assert.equal((await list({ ...records.config, referral: { ...referral, encounterTypeUuid: '' } })).length, 2);
  });
});

describe('the shipped configuration', () => {
  it('names questions that the forms have, and answers that they offer', () => {
    for (const [kind, form] of [['referral', records.referralForm], ['dischargeSummary', records.dischargeForm]] as const) {
      const questions = form.pages.flatMap((page: any) => page.sections).flatMap((section: any) => section.questions);
      const { keyQuestions, keyQuestionsWhen, leaveOut, formUuids } = records.config[kind];
      const ids = [...keyQuestions, ...leaveOut, ...keyQuestionsWhen.flatMap((rule: any) => [rule.question, ...rule.keyQuestions])];
      for (const id of ids) assert.ok(questions.some((one: any) => one.id === id), id);
      for (const rule of keyQuestionsWhen) {
        const offered = questions.find((one: any) => one.id === rule.question).questionOptions.answers.map((one: any) => one.concept);
        for (const answer of rule.answers) assert.ok(offered.includes(answer), answer);
      }
      assert.ok(formUuids.includes(form.uuid));
    }
  });

  it('offers every version of the two forms, and asks for no privilege of its own', () => {
    const versions = (name: string) => Object.entries(records.variables)
      .filter(([key]) => new RegExp(`^var\\.form\\.${name}(\\.v[\\d-]+)?\\.uuid$`).test(key)).map(([, uuid]) => uuid).sort();
    assert.deepEqual([...records.config.referral.formUuids].sort(), versions('referral'));
    assert.deepEqual([...records.config.dischargeSummary.formUuids].sort(), versions('discharge-summary'));
    const route = JSON.parse(readFileSync(path('../routes.json'), 'utf8')).extensions
      .find((one: { name: string }) => one.name === 'liberia-print-letters');
    assert.equal(route.slot, 'patient-chart-encounters-dashboard-slot');
    assert.equal(route.privileges, undefined);
  });
});
