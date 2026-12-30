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
    resolve(here, 'inpatient-forms.probe.mjs'),
  ],
  { encoding: 'utf8' },
);
if (result.status !== 0) {
  throw new Error(result.stderr || `probe exited ${result.status}`);
}
const probe = JSON.parse(result.stdout);
const { admission, round, summary, concepts, type } = probe;

describe('inpatient forms and the admission state', () => {
  // emrapi treats any encounter of these types as the movement itself, whichever form wrote it.
  it('maps the movement types for emrapi and keeps every form off them', () => {
    const mapped = Object.fromEntries(probe.mappings.map(([code, , , uuid]: string[]) => [code, uuid]));
    assert.equal(mapped['emr.admissionEncounterType'], probe.types.admission);
    assert.equal(mapped['emr.transferWithinHospitalEncounterType'], probe.types.transfer);
    assert.equal(mapped['emr.exitFromInpatientEncounterType'], probe.types.discharge);
    assert.equal(mapped['emr.inpatientNoteEncounterType'], probe.types['inpatient-note']);
    assert.match(probe.encounterTypeRows, /\$\{var\.encountertypes\.inpatient-note\.uuid\},,Inpatient Note,/);
    for (const text of probe.text) assert.equal(JSON.parse(text).encounter, 'Inpatient Note');
  });

  it('never writes a disposition, which emrapi would read as a request', () => {
    for (const text of probe.text) assert.ok(!text.includes(probe.disposition));
  });
});

describe('Inpatient Admission Form', () => {
  it('needs a reason and saves the diagnoses as encounter diagnoses', () => {
    assert.deepEqual(admission.blank.invalid, [['admissionReason', 'Field is mandatory']]);
    assert.equal(admission.saved.valid, true);
    assert.deepEqual(admission.saved.obs, [['admissionReason', concepts['ipd.admission-reason'], 'Severe malaria']]);
    assert.deepEqual(admission.saved.diagnoses, [
      ['malaria', 1, 'PROVISIONAL'],
      ['anaemia', 2, 'PROVISIONAL'],
      ['pneumonia', 2, 'PROVISIONAL'],
    ]);
  });
});

describe('Ward Round Note', () => {
  it('refuses an empty note but accepts any single part', () => {
    assert.deepEqual(round.blank.invalid, [['assessment', 'Fill in at least one part of this note']]);
    assert.equal(round.clinician.valid, true);
    assert.equal(round.nurse.valid, true);
    assert.deepEqual(round.nurse.obs, [['nursingNote', concepts['ipd.nursing-note'], 'Slept well']]);
  });

  it('asks for the hours only when a fluid total is entered, zero included', () => {
    assert.ok(!round.nurse.visible.includes('fluidPeriod'));
    assert.deepEqual(round.noPeriod.invalid, [['fluidPeriod', 'Field is mandatory']]);
    assert.deepEqual(round.fluids.obs, [
      ['fluidIntake', concepts['ipd.fluid-intake'], 1500],
      ['fluidOutput', concepts['ipd.fluid-output'], 900],
      ['fluidPeriod', concepts['ipd.fluid-period'], 24],
    ]);
    assert.equal(round.fluids.valid, true);
    assert.deepEqual(round.badFluids.invalid.map(([id]: string[]) => id), ['fluidIntake', 'fluidOutput', 'fluidPeriod']);
  });
});

describe('Discharge Summary', () => {
  const always = ['dischargeNotice', 'dischargeType', 'finalDiagnosis', 'otherFinalDiagnosis', 'proceduresPerformed', 'admissionResults', 'admissionMedicines'];
  const goingHome = ['conditionAtDischarge', 'medicinesNotice', 'homeMedicines', 'homeCareInstructions', 'followupDate'];
  const cases: Array<[string, string[]]> = [
    ['blank', []],
    ['home', goingHome],
    ['ama', goingHome],
    ['transferred', ['transferDestination', 'conditionAtDischarge']],
    ['absconded', []],
    ['died', ['diedNextStep']],
  ];
  for (const [key, extra] of cases) {
    it(`shows only the questions that apply: ${key}`, () => {
      assert.deepEqual(new Set(summary[key].visible), new Set([...always, ...extra]));
    });
  }

  it('needs a discharge type, and a destination for a transfer', () => {
    assert.deepEqual(summary.blank.invalid, [['dischargeType', 'Field is mandatory']]);
    assert.deepEqual(summary.transferred.invalid, [
      ['transferDestination', 'Enter the facility the patient was transferred to'],
    ]);
    for (const key of ['transferredTo', 'home', 'ama', 'absconded', 'died']) assert.equal(summary[key].valid, true, key);
  });

  it('saves the final diagnoses', () => {
    assert.deepEqual(summary.diagnoses.diagnoses, [
      ['malaria', 1, 'PROVISIONAL'],
      ['anaemia', 2, 'PROVISIONAL'],
    ]);
  });

  it('refuses a past follow-up date on a new summary, but not when an old one is reopened', () => {
    assert.equal(summary.homeWithCare.valid, true);
    assert.equal(summary.followupToday.valid, true);
    assert.deepEqual(summary.followupPast.invalid, [
      ['followupDate', 'The follow-up date cannot be in the past'],
    ]);
    assert.equal(summary.followupPastReopened.valid, true);
  });

  it('voids the answers a corrected discharge type hides', () => {
    assert.equal(summary.homeWithCare.obs.length, 4);
    const { obs } = summary.correctedToDied;
    assert.deepEqual(obs.filter((o: { voided?: boolean }) => o.voided).map((o: { uuid: string }) => o.uuid), ['obs-1', 'obs-2', 'obs-3']);
    assert.equal(obs.length, 4);
    assert.equal(obs[0][2], type.died);
  });
});
