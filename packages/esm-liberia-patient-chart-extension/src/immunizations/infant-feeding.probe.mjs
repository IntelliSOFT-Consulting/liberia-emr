import { coded, concept, day, openForm, raw, savedVisit } from './immunization-form-engine.mjs';

const question = concept('mch.infant-feeding');
const exclusive = concept('mch.infant-feeding-exclusive');
const partial = concept('mch.infant-feeding-partial');
const none = concept('mch.infant-feeding-none');
const [bcg, opv1, penta1] = ['national.bcg', 'national.opv1', 'national.penta-1'].map(concept);
const intradermal = concept('national.intradermal');
const born = (birthDate) => ({ birthDate, gender: 'female', sex: 'F', age: 0 });
const baby = born('2026-08-20');

/** What the save would send: the feeding answer, and everything else. */
function result(form) {
  const { saved, errors, encounter } = form.save();
  const isFeeding = (obs) => obs.concept === question || obs.uuid === 'editing-feeding';
  const plain = (obs) => ({
    uuid: obs.uuid ?? 'new', path: obs.formFieldPath, value: obs.value, voided: Boolean(obs.voided),
    members: obs.groupMembers?.map(plain),
  });
  return {
    saved,
    errors,
    feeding: encounter.obs.filter(isFeeding).map((obs) => (obs.voided ? 'voided' : obs.value)),
    rest: encounter.obs.filter((obs) => !isFeeding(obs)).map(plain),
  };
}

const caregiver = async (form) => {
  await form.enter('parent_caregiver', 'Test caregiver');
  await form.enter('caregiver_phone_number', '0770000000');
};

/** A new visit. The answer is given before `then`, which may change the visit date. */
async function visit(patient, opened, answer, then = async () => {}) {
  const form = await openForm({ patient, opened });
  await caregiver(form);
  if (answer) await form.enter('infant_feeding', answer);
  await then(form);
  return result(form);
}

/** Two vaccine rows in a new visit, with or without a feeding answer between them. */
async function twoVaccines(answer) {
  const form = await openForm({ patient: baby, opened: day(2026, 10, 20, 9) });
  await caregiver(form);
  await form.enter('vaccine_name', opv1);
  await form.enter('route', concept('ciel.oral'));
  await form.enter('return_date', day(2099, 1, 5));
  if (answer) await form.enter('infant_feeding', answer);
  await form.addRow(1);
  await form.enter('vaccine_name_1', penta1);
  await form.enter('route_1', intradermal);
  await form.enter('return_date_1', day(2099, 1, 5));
  return result(form);
}

/** Saved on 20 October 2026 with two vaccines, reopened when the child is over 6 months. */
async function reopen(withFeeding, change = async () => {}) {
  const editing = savedVisit('editing', '2026-10-20', [{ vaccine: bcg, route: intradermal }, { vaccine: penta1, route: intradermal }]);
  if (withFeeding) editing.obs.push({ ...coded('editing-feeding', question, exclusive), formFieldPath: 'rfe-forms-infant_feeding' });
  const form = await openForm({ patient: baby, history: [editing], opened: day(2027, 4, 1, 9), editing });
  const opened = form.values.infant_feeding ?? null;
  await change(form);
  return { opened, ...result(form) };
}

const sections = raw.pages.flatMap((page) => page.sections);
const field = sections.flatMap((section) => section.questions).find((item) => item.id === 'infant_feeding');
process.stdout.write(JSON.stringify({
  question, exclusive, partial, none, field,
  outsideRows: !JSON.stringify(sections.flatMap((s) => s.questions).filter((q) => q.type === 'obsGroup')).includes('infant'),
  readBy: JSON.stringify(raw).split('infant_feeding').length - 1,
  blank: await visit(baby, day(2026, 10, 20, 9)),
  answers: [await visit(baby, day(2026, 10, 20, 9), exclusive), await visit(baby, day(2026, 10, 20, 9), partial), await visit(baby, day(2026, 10, 20, 9), none)],
  dayOfBirth: await visit(baby, day(2026, 8, 20, 9), exclusive),
  dayBeforeSixMonths: await visit(baby, day(2027, 2, 19, 23, 30), exclusive),
  sixMonths: await visit(baby, day(2027, 2, 20, 0, 30), exclusive),
  dateMovedPast: await visit(baby, day(2027, 2, 19, 9), exclusive, (form) => form.enter('tdEncounterDate', day(2027, 2, 20))),
  dateMovedBack: await visit(baby, day(2027, 3, 1, 9), null, async (form) => {
    await form.enter('tdEncounterDate', day(2027, 2, 1));
    await form.enter('infant_feeding', partial);
  }),
  twoVaccines: await twoVaccines(),
  twoVaccinesAndFeeding: await twoVaccines(exclusive),
  reopened: await reopen(true),
  reopenedWithout: await reopen(false),
  corrected: await reopen(true, (form) => form.enter('infant_feeding', partial)),
  reopenedAndMoved: await reopen(true, (form) => form.enter('tdEncounterDate', day(2027, 3, 20))),
}));
