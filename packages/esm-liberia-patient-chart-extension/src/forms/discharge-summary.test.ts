import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const run = spawnSync(
  process.execPath,
  [
    '--experimental-strip-types',
    '--import',
    resolve(here, '../discharge-chart/chart-test-register.mjs'),
    resolve(here, 'discharge-summary.probe.mjs'),
  ],
  { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 },
);
if (run.status !== 0) {
  throw new Error(run.stderr || `probe exited ${run.status}`);
}
const probe = JSON.parse(run.stdout);
const day = (hours: number) => probe.dates[hours];
const texts = (list: { rows: Array<{ text: string }> }) => list.rows.map((row) => row.text);
const row = (list: { rows: Array<{ id: string; text: string; tags: string[] }> }, id: string) =>
  list.rows.find((item) => item.id === id);

describe('Discharge Summary 1.1 in the form engine', () => {
  it('saves before the chart app is pinned: the three questions are left out', () => {
    assert.equal(probe.version, '1.1');
    assert.deepEqual(probe.before.controls, ['undefined', 'undefined', 'undefined']);
    assert.equal(probe.before.save.valid, true);
    assert.equal(probe.before.save.obs.length, 1);
  });

  it('is registered at startup, once, and gives the control the patient, visit and mode', () => {
    const index = readFileSync(resolve(here, '../index.ts'), 'utf8');
    assert.match(index, /registerFormEngineControl\('liberia-admission-chart'/);
    assert.match(index, /registerFormEngineExpressionHelper\('admissionChartContext'/);
    assert.equal(probe.controlsRegistered, 1);
    for (const [mode, readonly, context] of probe.contexts) {
      assert.equal(readonly, mode.endsWith('view'), mode);
      assert.deepEqual(context, { patientUuid: 'patient-1', visitUuid: 'visit-1', mode });
    }
  });

  it('opens with the text as it was', () => {
    assert.equal(probe.engine.box, probe.typed);
  });

  it('shows only the saved text when a summary is viewed', () => {
    assert.match(probe.view.text, /Line 1\s+Line 2/);
    assert.deepEqual(probe.view.checkboxes, []);
    assert.equal(probe.view.box, null);
  });
});

describe('Results of the admission', () => {
  const { results } = probe;
  it('lists name, value, unit, date and the flag of the server, each result once', () => {
    assert.deepEqual(texts(results), [
      `Creatinine: no result yet, ordered ${day(-3)}.`,
      `Urine: declined by the laboratory, no result, ordered ${day(-30)}.`,
      `Glucose: marked as done, but no result found, ordered ${day(-50)}.`,
      `Preliminary: Growth (preliminary), ${day(-10)}.`,
      `White cells: 12 g/dL (high), ${day(-20)}.`,
      `Haemoglobin: 8.2 g/dL (critically low), ${day(-20)}.`,
      `Malaria: Positive, ${day(-104)}. Before this admission.`,
    ]);
    assert.deepEqual(results.checkboxes, texts(results));
    assert.equal(results.addDisabled, true);
  });

  it('leaves out results from before the visit and voided ones', () => {
    assert.ok(!texts(results).some((text) => /Voided|CBC|Old test/.test(text)));
  });

  it('reads every page', () => {
    assert.deepEqual(texts(probe.resultsPaged), texts(results));
    assert.ok(probe.resultsPaged.requests > results.requests);
  });

  it('marks a result recorded after the client left the ward', () => {
    assert.deepEqual(row(probe.leftWard, row(results, probe.leftWard.rows[3].id)!.id)!.tags, ['preliminary', 'afterDischarge']);
    assert.match(probe.leftWard.rows[3].text, /Recorded after leaving the ward\.$/);
  });
});

describe('Medicines of the admission', () => {
  const { medicines, homeMedicines } = probe;
  it('never shows a stopped or ended medicine as current', () => {
    for (const id of ['Stopped', 'Lowered', 'Before stay']) {
      assert.match(row(medicines, id)!.text, /STOPPED/);
      assert.doesNotMatch(row(medicines, id)!.text, /Active/);
      assert.ok(row(medicines, id)!.tags.includes('stopped'));
      assert.equal(row(homeMedicines, id), undefined);
    }
    assert.match(row(medicines, 'Ended')!.text, new RegExp(`ENDED ${day(-10)}`));
    assert.equal(row(homeMedicines, 'Ended'), undefined);
    assert.equal(homeMedicines.past, 4);
    assert.match(homeMedicines.text, /4 stopped or ended medicines are not listed here/);
  });

  it('writes the prescription as ordered, with its state', () => {
    assert.equal(
      row(medicines, 'Active')!.text,
      `Active: 1 Tablet, Oral, Twice daily. Started ${day(-90)}. Active on ${day(0)}. Dispensed.`,
    );
    assert.equal(
      row(homeMedicines, 'Active')!.text,
      `Active: 1 Tablet, Oral, Twice daily. Quantity 20 Tablet. Started ${day(-90)}. Active on ${day(0)}. Dispensed.`,
    );
    assert.equal(
      row(medicines, 'Free text')!.text,
      `Free text: One at night. Started ${day(-30)}. Active on ${day(0)}.`,
    );
    assert.match(row(medicines, 'Refused by pharmacy')!.text, /as needed \(pain\), for 5 Day\(s\).*Not dispensed: closed by the pharmacy\.$/);
    assert.equal(row(medicines, 'Later')!.text, `Later: 1 Tablet, Oral, Twice daily. Not started: starts ${day(48)}.`);
    assert.match(row(medicines, 'Lowered')!.text, /replaced by a changed prescription/);
  });

  it('marks what began before the admission and leaves out what ended before the visit', () => {
    assert.match(row(medicines, 'Long term')!.text, /Started before this admission\.$/);
    assert.match(row(medicines, 'Before stay')!.text, /Before this admission\.$/);
    assert.equal(row(medicines, 'Old'), undefined);
    assert.equal(row(medicines, 'Cancel order'), undefined);
  });

  it('does not choose: nothing is ticked, and the button waits for a tick', () => {
    assert.equal(medicines.addDisabled, true);
    assert.equal(homeMedicines.addDisabled, true);
    assert.equal(homeMedicines.box, '');
  });
});

describe('The period of the admission', () => {
  it('starts at the ward admission, else at the admission form, and says which', () => {
    assert.match(probe.medicines.text, new RegExp(`Admitted to the ward on ${day(-100)}`));
    assert.match(probe.fromForm.text, /Admission date taken from the Inpatient Admission Form/);
  });

  it('says when the admission date is not known', () => {
    assert.equal(probe.fromVisit.startSource, 'visit');
    assert.match(probe.fromVisit.text, /The admission date is not known\. The list starts at the beginning of the visit/);
    assert.match(row(probe.fromVisit, 'Long term')!.text, /Started before this visit\.$/);
    assert.equal(probe.noVisit.state, 'noStay');
    assert.match(probe.noVisit.text, /The admission date is not known, so nothing is listed/);
  });

  it('uses the latest admission of the visit', () => {
    assert.match(row(probe.readmitted, 'First stay')!.text, /Before this admission/);
    assert.deepEqual(row(probe.readmitted, 'This stay')!.tags, []);
  });
});

describe('None, not available, and failed are different', () => {
  it('says none only to a user who may read the module', () => {
    assert.match(probe.noResults.text, /No laboratory tests found/);
    assert.match(probe.noMedicines.text, /No prescribed medicines found/);
    assert.match(probe.noHomeMedicines.text, /No active prescriptions found/);
    for (const key of ['refusedResults', 'refusedMedicines', 'filteredResults', 'filteredMedicines']) {
      assert.match(probe[key].text, /not available to you\. This does not mean that there are none/, key);
      assert.doesNotMatch(probe[key].text, /No (laboratory tests|prescribed medicines) found/, key);
    }
    assert.match(probe.partlyFiltered.text, /You may not be able to see everything/);
  });

  it('knows from the privileges which roles may read each list', () => {
    // Results, medicines, medicines for home. The roles come from roles-common.csv.
    assert.deepEqual(probe.reads, {
      'Physician Assistant': [true, true, true],
      Nurse: [false, true, true],
      'Lab Technician': [true, false, false],
      Pharmacist: [false, true, true],
      'Facility in-charge': [false, false, false],
      'Systems Administrator': [false, false, false],
    });
  });

  it('never says none when the server counts more than it lists, or leaves out the order of a result', () => {
    for (const key of ['leftOutResults', 'leftOutMedicines', 'leftOutSome', 'orderLeftOut']) {
      assert.equal(probe[key].state, 'refused', key);
      assert.match(probe[key].text, /not available to you\. This does not mean that there are none/, key);
      assert.doesNotMatch(probe[key].text, /found|no result/, key);
      assert.deepEqual(probe[key].checkboxes, [], key);
    }
  });

  it('shows nothing rather than a part when any page or request fails, and keeps the text box', () => {
    for (const key of ['failedResults', 'failedMedicines', 'failedSecondPage', 'failedEncounters', 'otherPatient']) {
      assert.equal(probe[key].state, 'failed', key);
      assert.match(probe[key].text, /could not be read, so none are shown.*You can still write below and save/, key);
      assert.deepEqual(probe[key].checkboxes, [], key);
    }
    assert.equal(probe.failedResults.box, probe.typed);
  });
});

describe('What is saved', () => {
  it('adds the chosen lines below the text already typed, and not twice', () => {
    assert.equal(probe.added.added, 2);
    assert.ok(probe.added.text.startsWith(`${probe.typed}\n`));
    assert.deepEqual(probe.addedAgain, { text: probe.added.text, added: 0 });
    assert.deepEqual(probe.addedToEmpty, { text: 'One.\nTwo.', added: 2 });
    const saved = probe.save.obs.find((obs: { concept: string }) => obs.concept === probe.concept);
    assert.equal(probe.save.valid, true);
    assert.equal(saved.value, probe.added.text);
  });

  it('leaves a saved summary as it is until the user changes it', () => {
    assert.equal(probe.edit.box, 'Typed before');
    assert.match(probe.edit.text, /The text saved earlier has not been changed/);
    assert.deepEqual(probe.editUntouched.obs, []);
    assert.deepEqual(
      probe.editAdded.obs.map((obs: { uuid: string; value: string }) => [obs.uuid, obs.value]),
      [['obs-admissionResults', 'Saved results\nNew line.']],
    );
    assert.deepEqual(probe.editCleared.obs, [{ uuid: 'obs-admissionResults', voided: true }]);
  });

  it('lists up to the date of the saved summary, with the state of today', () => {
    assert.match(probe.edit.text, new RegExp(`4 dated after ${day(-50)} not listed`));
    assert.match(row(probe.edit, 'Stopped')!.text, new RegExp(`STOPPED ${day(-24)}`));
    assert.equal(row(probe.edit, 'Raised'), undefined);
  });

  it('lists nothing when the saved summary cannot be found or another form is open', () => {
    for (const key of ['editUnknown', 'editOtherForm']) {
      assert.equal(probe[key].state, 'noStay', key);
      assert.equal(probe[key].box, 'Typed before', key);
    }
  });
});
