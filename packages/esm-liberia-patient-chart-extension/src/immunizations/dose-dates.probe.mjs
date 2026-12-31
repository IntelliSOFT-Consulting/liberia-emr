import { getGlobalStore } from '@openmrs/esm-framework';
import { concept, day, openForm, pregnancy, savedVisit } from './immunization-form-engine.mjs';

const VACCINE = {
  bcg: concept('national.bcg'), opv1: concept('national.opv1'), opv2: concept('national.opv2'),
  penta1: concept('national.penta-1'), ipv: concept('national.ipv'), jj: concept('national.j-j'),
  td1: concept('national.td'), td2: concept('national.td2'), hpv1: concept('national.hpv1'), hpv2: concept('national.hpv2'),
  pfizer1: concept('national.pediatric-pfizer-covid-19-dose-1'),
};
const nameOf = (uuid) => Object.keys(VACCINE).find((name) => VACCINE[name] === uuid) ?? uuid;
const oral = concept('ciel.oral');
const intradermal = concept('national.intradermal');
const at = (index) => (index ? `_${index}` : '');

const baby = { birthDate: '2026-08-20', gender: 'female', sex: 'F', age: 0 };
const woman = { birthDate: '1996-05-01', gender: 'female', sex: 'F', age: 30 };
const girl = { birthDate: '2016-03-10', gender: 'female', sex: 'F', age: 10 };
const pregnant = pregnancy('2026-10-01');

const visit = (date, vaccines, { patient = baby, returnDate, uuid = `visit-${date}` } = {}) => savedVisit(
  uuid, date, vaccines.map((name) => ({ vaccine: VACCINE[name], route: intradermal, returnDate })), patient.age <= 18,
);
const ancVisit = (date, ttDate) => ({
  ...pregnancy(date),
  uuid: `anc-tt-${date}`,
  obs: [...pregnancy(date).obs, { uuid: `tt1-${date}`, concept: { uuid: concept('national.date-of-tt1') }, value: `${ttDate}T00:00:00.000+0000` }],
});

const shown = (member) => `${member.uuid ?? 'new'} ${member.voided ? 'voided' : `${member.formFieldPath.slice(10)}=${nameOf(member.value)}`}`
  .replace(oral, 'oral').replace(intradermal, 'intradermal');

/** Reopens the visit of that date, makes the change and saves. */
async function edit(visits, date, change = async () => {}, { patient = baby, historyDown = false, extra = [] } = {}) {
  const editing = visits.find((item) => item.encounterDatetime.startsWith(date));
  const form = await openForm({
    patient, history: [...extra, ...visits], historyDown, opened: day(2026, 12, 28, 9, 30), editing,
  });
  const rows = editing.obs.filter((obs) => obs.groupMembers).length;
  const notes = Array.from({ length: rows }, (_, index) => form.values[`dose_note${at(index)}`] ?? '');
  await change(form);
  const { saved, errors, warnings, encounter } = form.save();
  return {
    saved, errors, warnings, notes,
    sent: encounter.obs.filter((obs) => obs.voided || obs.groupMembers).map((obs) => ({
      uuid: obs.uuid ?? 'new',
      ...(obs.voided && { voided: true }),
      ...(obs.groupMembers && { members: obs.groupMembers.map(shown) }),
    })),
  };
}

const setRoute = (index) => (form) => form.enter(`route${at(index)}`, oral);
const setVaccine = (index, vaccine) => (form) => form.enter(`vaccine_name${at(index)}`, vaccine && VACCINE[vaccine]);
const setDate = (month, date) => (form) => form.enter('tdEncounterDate', day(2026, month, date));
const add = (number, vaccine) => async (form) => {
  await form.addRow(number);
  await form.enter(`vaccine_name_${number}`, VACCINE[vaccine]);
  await form.enter(`route_${number}`, intradermal);
  await form.enter(`return_date_${number}`, day(2099, 1, 5));
};
/** Empties the first vaccine and enters the same answers again, with a wrong return date first if asked. */
const clearAndRestore = (wrongFirst) => async (form) => {
  const { route, return_date: returnDate } = form.values;
  await form.enter('vaccine_name', null);
  await form.enter('vaccine_name', VACCINE.opv1);
  if (wrongFirst) await form.enter('return_date', day(2099, 2, 5));
  await form.enter('route', route);
  await form.enter('return_date', returnDate);
};
const both = (...steps) => async (form) => { for (const step of steps) await step(form); };

const OCT = '2026-10-20';
const NOV = '2026-11-17';
const DEC = '2026-12-15';
const out = {};

// OPV1 is in both visits by mistake. Penta 1 and BCG are the other vaccines.
const twice = [visit(OCT, ['opv1', 'penta1']), visit(NOV, ['bcg', 'opv1'])];
out.twice = {
  firstUnchanged: await edit(twice, OCT),
  firstOther: await edit(twice, OCT, setRoute(1)),
  secondUnchanged: await edit(twice, NOV),
  secondOther: await edit(twice, NOV, setRoute(0)),
  added: await edit(twice, OCT, add(2, 'ipv')),
  route: await edit(twice, OCT, setRoute(0)),
  routeAndBack: await edit(twice, OCT, both(setRoute(0), (form) => form.enter('route', intradermal))),
  date: await edit(twice, OCT, setDate(10, 21)),
  dateAndBack: await edit(twice, OCT, both(setDate(10, 21), setDate(10, 20))),
  swapped: await edit(twice, OCT, both(setVaccine(0, 'penta1'), setVaccine(1, 'opv1'))),
  removedAndAdded: await edit(twice, NOV, both((form) => form.removeRow(1), add(2, 'opv1'))),
  routeThenVaccine: await edit(twice, OCT, both(setRoute(0), setVaccine(0, 'ipv'))),
  dateThenCleared: await edit(twice, OCT, both(setDate(10, 21), setVaccine(0, null))),
  corrected: await edit(twice, OCT, setVaccine(0, 'ipv')),
  removed: await edit(twice, NOV, (form) => form.removeRow(1)),
  cleared: await edit(twice, OCT, setVaccine(0, null)),
  clearedLater: await edit(twice, NOV, setVaccine(1, null)),
  clearedAndSet: await edit(twice, OCT, both(setVaccine(0, null), setVaccine(0, 'opv1'))),
  clearedAndRestored: await edit(twice, OCT, clearAndRestore(false)),
  clearedAndRestoredBadly: await edit(twice, OCT, clearAndRestore(true)),
  returnDate: await edit(twice, OCT, (form) => form.enter('return_date', day(2099, 2, 5))),
  onlyRowCleared: await edit([visit(OCT, ['opv1']), twice[1]], OCT, setVaccine(0, null)),
  historyDown: await edit(twice, OCT, undefined, { historyDown: true }),
};
const hidden = structuredClone(twice);
hidden[1].obs[0].groupMembers[0].value = { uuid: 'hidden-sensitive-value', display: 'Hidden: sensitive' };
out.twice.hidden = await edit(hidden, OCT);
const unreadable = { ...visit(DEC, ['opv1']), encounterDatetime: null, uuid: 'unreadable' };
out.twice.unreadable = await edit(twice, OCT, undefined, { extra: [unreadable] });

const thrice = [...twice, visit(DEC, ['ipv', 'opv1'])];
out.thrice = {};
for (const date of [OCT, NOV, DEC]) {
  out.thrice[date] = { unchanged: await edit(thrice, date), other: await edit(thrice, date, setRoute(date === OCT ? 1 : 0)) };
}
out.thrice.newDuplicate = await edit([...twice, visit(DEC, ['ipv'])], DEC, add(1, 'opv1'));

const sameDay = [visit(OCT, ['opv1', 'penta1']), visit(OCT, ['opv1', 'bcg'], { uuid: 'second-same-day' })];
out.sameDay = { unchanged: await edit(sameDay, OCT), other: await edit(sameDay, OCT, setRoute(1)) };

// After the wrong row is gone, the history holds one date again.
const after = [twice[0], { ...twice[1], obs: twice[1].obs.map((obs, index) => (index === 1 ? { ...obs, voided: true } : obs)) }];
const emptied = [{ ...twice[0], obs: twice[0].obs.map((obs, index) => (index === 0 ? { ...obs, groupMembers: null } : obs)) }, twice[1]];
out.after = {
  removed: await edit(after, OCT, setRoute(0)),
  emptied: await edit(emptied, NOV, setRoute(1)),
  emptiedReopened: await edit(emptied, OCT, setRoute(1)),
  emptiedReused: await edit(emptied, OCT, both(setVaccine(0, 'ipv'), setRoute(0), (form) => form.enter('return_date', day(2099, 1, 5)))),
};

// The checks of new and changed rows.
const single = [visit(OCT, ['penta1']), visit(NOV, ['opv1'])];
out.refused = {
  newDuplicate: await edit(single, OCT, add(1, 'opv1')),
  newThenCorrected: await edit(single, OCT, both(add(1, 'opv1'), setVaccine(1, 'ipv'))),
  changedToDuplicate: await edit(single, OCT, setVaccine(0, 'opv1')),
};

// A return date that has passed since the visit.
const past = [visit(OCT, ['opv1', 'penta1'], { returnDate: NOV })];
out.pastReturn = {
  unchanged: await edit(past, OCT),
  other: await edit(past, OCT, setRoute(1)),
  vaccine: await edit(past, OCT, setVaccine(0, 'ipv')),
  date: await edit(past, OCT, setDate(10, 21)),
  route: await edit(past, OCT, setRoute(0)),
  returnDate: await edit(past, OCT, (form) => form.enter('return_date', day(2026, 11, 18))),
  restored: await edit(past, OCT, clearAndRestore(false)),
};

const td = [visit(OCT, ['jj', 'td1'], { patient: woman }), visit(NOV, ['td1', 'ipv'], { patient: woman })];
const tdRun = (visits, date, change, extra = [pregnant]) => edit(visits, date, change, { patient: woman, extra });
out.td = {
  first: await tdRun(td, OCT, setRoute(0)),
  second: await tdRun(td, NOV, setRoute(1)),
  thrice: await tdRun([...td, visit(DEC, ['td1', 'jj'], { patient: woman })], DEC),
  antenatal: await tdRun([td[0]], OCT, setRoute(0), [ancVisit('2026-10-01', '2026-09-20')]),
  newDuplicate: await tdRun([visit(OCT, ['jj'], { patient: woman }), td[1]], OCT, add(1, 'td1')),
  tooSoon: await tdRun([visit(OCT, ['td1'], { patient: woman }), visit(NOV, ['jj'], { patient: woman })], NOV, both(setDate(10, 25), add(1, 'td2'))),
  tdRoute: await tdRun(td, OCT, setRoute(1)),
};
const hpv = [visit(OCT, ['hpv1', 'jj'], { patient: girl }), visit(NOV, ['jj', 'hpv1'], { patient: girl })];
const pfizer = [visit(OCT, ['pfizer1', 'ipv'], { patient: girl }), visit(NOV, ['pfizer1'], { patient: girl })];
const girlRun = (visits, date, change, options) => edit(visits, date, change, { patient: girl, ...options });
out.hpv = {
  first: await girlRun([hpv[0], visit(NOV, ['ipv', 'hpv1'], { patient: girl })], OCT, setRoute(1)),
  second: await girlRun([visit(OCT, ['hpv1', 'ipv'], { patient: girl }), hpv[1]], NOV, setRoute(0)),
  date: await girlRun(hpv, NOV, setDate(11, 18)),
  historyDown: await girlRun(hpv, NOV, undefined, { historyDown: true }),
};
out.pfizer = { first: await girlRun(pfizer, OCT, setRoute(1)), second: await girlRun(pfizer, NOV) };

// A stack whose chart extension is older than the form: the form then works as before.
const { expressionHelpers } = getGlobalStore('forms-engine-store', {}).getState();
for (const name of ['doseRecordedTwice', 'savedVaccineCleared', 'vaccineRowChanged', 'vaccineRowOrDateChanged']) delete expressionHelpers[name];
const future = [visit(OCT, ['opv1', 'penta1'], { returnDate: '2099-01-05' })];
out.older = {
  other: await edit(future, OCT, setRoute(1)),
  past: await edit(past, OCT),
};

process.stdout.write(JSON.stringify(out));
