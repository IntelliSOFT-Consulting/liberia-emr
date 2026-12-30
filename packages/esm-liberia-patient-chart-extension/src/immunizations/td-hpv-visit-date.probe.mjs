import { concept, day, kind, openForm, pregnancy, savedVisit } from './immunization-form-engine.mjs';

const VACCINE = {
  td1: concept('national.td'), td2: concept('national.td2'),
  hpv1: concept('national.hpv1'), hpv2: concept('national.hpv2'), jj: concept('national.j-j'),
};
const route = concept('national.intradermal');
const laterReturn = day(2099, 1, 5);
const given = (vaccine, date, uuid = `given-${date}`) => savedVisit(uuid, date, [{ vaccine: VACCINE[vaccine], route }]);

/** Opens the real form, gives one vaccine as a user does, and saves. */
async function run({ patient, vaccine, history = [], opened = day(2026, 10, 26, 9, 30), pick, secondRow = false, editing }) {
  const { values, seen, enter, addRow, save } = await openForm({ patient, history, opened, editing });
  const atOpen = kind(values.tdEncounterDate);
  if (!editing) {
    if (patient.age <= 18) {
      await enter('parent_caregiver', 'Test caregiver');
      await enter('caregiver_phone_number', '0770000000');
    }
    const rows = secondRow ? [['', 'jj'], ['_1', vaccine]] : [['', vaccine]];
    for (const [suffix, name] of rows) {
      if (suffix) await addRow();
      await enter(`vaccine_name${suffix}`, VACCINE[name]);
      await enter(`route${suffix}`, route);
      await enter(`return_date${suffix}`, laterReturn);
    }
  }
  if (pick !== undefined) {
    await enter('tdEncounterDate', pick);
    // A route refused under the first date is entered again under the new one.
    if (!editing) await enter(`route${secondRow ? '_1' : ''}`, route);
  }
  const { saved, errors, encounter } = save();
  const suffix = secondRow ? '_1' : '';
  return {
    saved,
    errors,
    atOpen,
    afterwards: kind(values.tdEncounterDate),
    seen: [...new Set(seen.map((call) => call.join(' ')))].sort(),
    td: values[`td_gate${suffix}`] ?? null,
    hpv: values[`hpv_gate${suffix}`] ?? null,
    hpv2Offer: values.hpv2_offer ?? null,
    vaccines: saved
      ? encounter.obs.filter((obs) => obs.groupMembers).map((obs) => obs.groupMembers.filter((m) => m.value === VACCINE[vaccine]).length)
      : [],
    encounterDatetime: JSON.parse(JSON.stringify(encounter.encounterDatetime ?? null)),
  };
}

const woman = { birthDate: '1996-05-01', gender: 'female', sex: 'F', age: 30 };
const girl = { birthDate: '2016-03-10', gender: 'female', sex: 'F', age: 10 };
// Her 9th birthday is 27 October 2026.
const almostNine = { birthDate: '2017-10-27', gender: 'female', sex: 'F', age: 9 };
const pregnant = pregnancy('2026-10-05');
const td = (options) => run({ patient: woman, vaccine: 'td1', history: [pregnant], ...options });
const hpv = (options) => run({ patient: girl, vaccine: 'hpv1', ...options });
const editTd = given('td1', '2026-10-20', 'editing');
const editHpv = given('hpv1', '2026-10-20', 'editing');

const out = {
  timeZone: Intl.DateTimeFormat().resolvedOptions().timeZone,
  td: {
    atOpen: await td({}),
    dateChanged: await td({ pick: day(2026, 10, 22) }),
    lateEvening: await td({ opened: day(2026, 10, 26, 23, 30) }),
    secondRow: await td({ secondRow: true }),
    secondRowDateChanged: await td({ secondRow: true, pick: day(2026, 10, 22) }),
    pregnancyRecordedThatDay: await td({ history: [pregnancy('2026-10-22')], pick: day(2026, 10, 22) }),
    pregnancyNotRecorded: await td({ history: [] }),
    pregnancyRecordedAfterwards: await td({ pick: day(2026, 10, 4) }),
    alreadyGiven: await td({ history: [pregnant, given('td1', '2026-10-08')] }),
    secondDoseTooSoon: await td({ vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 21) }),
    secondDoseOnTheDay: await td({ vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 22) }),
    secondRowTooSoon: await td({ secondRow: true, vaccine: 'td2', history: [pregnant, given('td1', '2026-09-24')], pick: day(2026, 10, 21) }),
    dateCleared: await td({ pick: null }),
    dateUnreadable: await td({ pick: new Date(NaN) }),
    edited: await td({ history: [pregnant, editTd], editing: editTd }),
    editedDateChanged: await td({ history: [pregnant, editTd], editing: editTd, pick: day(2026, 10, 19) }),
    editedToBeforePregnancy: await td({ history: [pregnant, editTd], editing: editTd, pick: day(2026, 10, 4) }),
    yearOnlyBirthDate: await td({ patient: { ...woman, birthDate: '1996' } }),
  },
  hpv: {
    atOpen: await hpv({}),
    dateChanged: await hpv({ pick: day(2026, 10, 22) }),
    lateEvening: await hpv({ opened: day(2026, 10, 26, 23, 30) }),
    secondRow: await hpv({ secondRow: true }),
    secondRowDateChanged: await hpv({ secondRow: true, pick: day(2026, 10, 22) }),
    tooYoung: await hpv({ patient: almostNine, pick: day(2026, 10, 26) }),
    tooYoungLateEvening: await hpv({ patient: almostNine, opened: day(2026, 10, 26, 23, 30) }),
    ninthBirthday: await hpv({ patient: almostNine, pick: day(2026, 10, 27) }),
    secondRowTooYoung: await hpv({ patient: almostNine, secondRow: true, pick: day(2026, 10, 26) }),
    notFemale: await hpv({ patient: { ...girl, gender: 'male', sex: 'M' } }),
    alreadyGiven: await hpv({ history: [given('hpv1', '2026-06-01')] }),
    secondDoseTooSoon: await hpv({ vaccine: 'hpv2', history: [given('hpv1', '2026-04-22')], pick: day(2026, 10, 21) }),
    secondDoseOnTheDay: await hpv({ vaccine: 'hpv2', history: [given('hpv1', '2026-04-22')], pick: day(2026, 10, 22) }),
    dateCleared: await hpv({ pick: null }),
    dateUnreadable: await hpv({ pick: new Date(NaN) }),
    edited: await hpv({ history: [editHpv], editing: editHpv }),
    editedDateChanged: await hpv({ history: [editHpv], editing: editHpv, pick: day(2026, 10, 19) }),
    editedToTooYoung: await hpv({ patient: almostNine, history: [given('hpv1', '2026-10-28', 'editing')], editing: given('hpv1', '2026-10-28', 'editing'), pick: day(2026, 10, 26) }),
  },
};
process.stdout.write(JSON.stringify(out));
