import { concept, day, openForm, pregnancy, savedVisit } from './immunization-form-engine.mjs';

const VACCINE = {
  bcg: concept('national.bcg'), opv1: concept('national.opv1'), opv2: concept('national.opv2'), penta1: concept('national.penta-1'),
  td1: concept('national.td'), hpv1: concept('national.hpv1'), hpv2: concept('national.hpv2'),
  pfizer1: concept('national.pediatric-pfizer-covid-19-dose-1'), jj: concept('national.j-j'),
};
const nameOf = (uuid) => Object.keys(VACCINE).find((name) => VACCINE[name] === uuid) ?? uuid;
const oral = concept('ciel.oral');
const intradermal = concept('national.intradermal');
const row = (index) => (index ? `_${index}` : '');

const baby = { birthDate: '2026-08-20', gender: 'female', sex: 'F', age: 0 };
const woman = { birthDate: '1996-05-01', gender: 'female', sex: 'F', age: 30 };
const girl = { birthDate: '2016-03-10', gender: 'female', sex: 'F', age: 10 };
const pregnantGirl = { birthDate: '2013-03-10', gender: 'female', sex: 'F', age: 13 };
// Her 9th birthday is 20 October 2026, the day of the saved visit.
const justNine = { birthDate: '2017-10-20', gender: 'female', sex: 'F', age: 9 };
const pregnant = pregnancy('2026-10-05');

/** Saved on 20 October 2026, reopened on the 26th. */
async function reopen({ patient, vaccines, before = [], historyDown = false }, change = async () => {}) {
  const rows = vaccines.map((name) => ({ vaccine: VACCINE[name], route: intradermal }));
  const editing = savedVisit('editing', '2026-10-20', rows, patient.age <= 18);
  const history = [
    ...before.map((item) => (typeof item === 'string'
      ? savedVisit(`before-${item}`, '2026-09-01', [{ vaccine: VACCINE[item], route: intradermal }])
      : item)),
    editing,
  ];
  const form = await openForm({ patient, history, historyDown, opened: day(2026, 10, 26, 9, 30), editing });
  const checks = vaccines.map((_, index) =>
    ['td_gate', 'hpv_gate', 'pediatric_pfizer_gate', 'already_captured_gate'].map((id) => form.values[`${id}${row(index)}`] || 'empty'));
  const labels = vaccines.map((_, index) => form.values[`hpv_status${row(index)}`] ?? '');
  await change(form);
  const { saved, errors, encounter } = form.save();
  return {
    saved,
    errors,
    checks,
    labels,
    // What the save would send for the rows: a uuid is a stored record.
    sent: encounter.obs.filter((obs) => obs.voided || obs.groupMembers).map((obs) => ({
      uuid: obs.uuid ?? 'new',
      ...(obs.voided && { voided: true }),
      ...(obs.groupMembers && {
        members: obs.groupMembers.map((member) => `${member.uuid ?? 'new'} ${member.voided ? 'voided' : `${member.formFieldPath.slice(10)}=${nameOf(member.value)}`}`
          .replace(oral, 'oral').replace(intradermal, 'intradermal')),
      }),
    })),
  };
}

const visits = {
  twoRoutine: { patient: baby, vaccines: ['opv1', 'penta1'] },
  threeRoutine: { patient: baby, vaccines: ['bcg', 'opv1', 'penta1'] },
  tdSecond: { patient: woman, vaccines: ['jj', 'td1'], before: [pregnant] },
  tdFirst: { patient: woman, vaccines: ['td1', 'jj'], before: [pregnant] },
  hpvSecond: { patient: girl, vaccines: ['jj', 'hpv1'] },
  pfizerAndHpv: { patient: girl, vaccines: ['hpv1', 'pfizer1'] },
  tdAndHpv: { patient: pregnantGirl, vaccines: ['td1', 'hpv1'], before: [pregnant] },
  threeMixed: { patient: pregnantGirl, vaccines: ['jj', 'td1', 'hpv1'], before: [pregnant] },
};
const last = (visit) => visit.vaccines.length - 1;

const out = { visits: {} };
for (const [name, visit] of Object.entries(visits)) {
  out.visits[name] = {
    unchanged: await reopen(visit),
    dateChanged: await reopen(visit, (form) => form.enter('tdEncounterDate', day(2026, 10, 21))),
    routeChanged: await reopen(visit, (form) => form.enter(`route${row(last(visit))}`, oral)),
    rowRemoved: await reopen(visit, (form) => form.removeRow(last(visit))),
    rowAdded: await reopen(visit, async (form) => {
      const added = row(visit.vaccines.length);
      await form.addRow(visit.vaccines.length);
      await form.enter(`vaccine_name${added}`, concept('national.ipv'));
      await form.enter(`route${added}`, intradermal);
      await form.enter(`return_date${added}`, day(2099, 1, 5));
    }),
    historyDown: await reopen({ ...visit, historyDown: true }),
  };
}

const change = (index, vaccine) => async (form) => {
  await form.enter(`vaccine_name${row(index)}`, VACCINE[vaccine]);
  await form.enter(`route${row(index)}`, oral);
};
// An unchanged row is not refused for a dose that another visit holds: see dose-dates.probe.mjs.
const nextDay = (form) => form.enter('tdEncounterDate', day(2026, 10, 21));
out.refused = {
  tdBeforePregnancy: await reopen(visits.threeMixed, (form) => form.enter('tdEncounterDate', day(2026, 10, 4))),
  tdNoPregnancy: await reopen({ ...visits.tdSecond, before: [] }),
  hpvTooYoung: await reopen({ ...visits.hpvSecond, patient: justNine }, (form) => form.enter('tdEncounterDate', day(2026, 10, 19))),
  hpvNotFemale: await reopen({ ...visits.hpvSecond, patient: { ...girl, gender: 'male', sex: 'M' } }),
  tdGivenBefore: await reopen({ ...visits.tdSecond, before: [pregnancy('2026-08-25'), pregnant, 'td1'] }, nextDay),
  hpvGivenBefore: await reopen({ ...visits.hpvSecond, before: ['hpv1'] }, nextDay),
  routineGivenBefore: await reopen({ ...visits.threeRoutine, before: ['opv1'] }, nextDay),
  changedToGiven: await reopen({ ...visits.twoRoutine, before: ['bcg'] }, change(1, 'bcg')),
  changedToHpv2: await reopen(visits.hpvSecond, change(1, 'hpv2')),
  changedToOtherRow: await reopen(visits.twoRoutine, change(1, 'opv1')),
};
out.corrected = {
  vaccineChanged: await reopen(visits.twoRoutine, change(1, 'bcg')),
  tooYoungRowRemoved: await reopen({ ...visits.hpvSecond, patient: justNine }, async (form) => {
    await form.enter('tdEncounterDate', day(2026, 10, 19));
    form.removeRow(1);
  }),
  replaced: await reopen(visits.hpvSecond, async (form) => {
    form.removeRow(1);
    await form.addRow(2);
    await form.enter('vaccine_name_2', VACCINE.pfizer1);
    await form.enter('route_2', intradermal);
    await form.enter('return_date_2', day(2099, 1, 5));
  }),
};
process.stdout.write(JSON.stringify(out));
