import { concept, day, openForm, savedVisit } from './immunization-form-engine.mjs';

const VACCINE = { bcg: concept('national.bcg'), opv1: concept('national.opv1'), ipv: concept('national.ipv'), penta1: concept('national.penta-1') };
const ROUTE = { oral: concept('ciel.oral'), intradermal: concept('national.intradermal') };
const names = new Map(Object.entries({ ...VACCINE, ...ROUTE }).map(([name, uuid]) => [uuid, name]));
const patient = { birthDate: '2026-08-20', gender: 'female', sex: 'F', age: 0 };

// OPV1 was given in an earlier visit, so it is refused in any other.
const given = savedVisit('given', '2026-11-10', [{ vaccine: VACCINE.opv1, route: ROUTE.oral }]);
const saved = savedVisit('saved', '2026-12-15', [
  { vaccine: VACCINE.bcg, route: ROUTE.intradermal },
  { vaccine: VACCINE.penta1, route: ROUTE.intradermal },
]);

async function run(change, editing) {
  const form = await openForm({ patient, history: editing ? [given, editing] : [given], opened: day(2026, 12, 28, 9, 30), editing });
  if (!editing) {
    await form.enter('parent_caregiver', 'Test caregiver');
    await form.enter('caregiver_phone_number', '0770000000');
  }
  await change(form);
  const { saved: ok, errors, encounter } = form.save();
  return {
    saved: ok,
    errors,
    sent: encounter.obs.filter((obs) => obs.voided || obs.groupMembers).map((obs) => (obs.voided
      ? `${obs.uuid} voided`
      : obs.groupMembers.map((member) => `${member.uuid ?? 'new'} ${member.voided ? 'voided' : `${member.formFieldPath.slice(10)}=${names.get(member.value) ?? member.value}`}`))),
  };
}

const vaccine = (name, row = '') => (form) => form.enter(`vaccine_name${row}`, VACCINE[name]);
const route = (name, row = '') => (form) => form.enter(`route${row}`, name && ROUTE[name]);
const date = (value, row = '') => (form) => form.enter(`return_date${row}`, value);
const steps = (...all) => async (form) => { for (const step of all) await step(form); };
const FUTURE = day(2099, 1, 5);

process.stdout.write(JSON.stringify({
  // The report: the vaccine is refused, its route is chosen, then an allowed vaccine takes its place.
  allowed: await run(steps(vaccine('opv1'), route('oral'), date(FUTURE), vaccine('bcg'))),
  secondRow: await run(steps(
    vaccine('bcg'), route('intradermal'), date(FUTURE), (form) => form.addRow(1),
    vaccine('opv1', '_1'), route('oral', '_1'), date(FUTURE, '_1'), vaccine('ipv', '_1'),
  )),
  stillRefused: await run(steps(vaccine('opv1'), route('oral'), date(FUTURE))),
  // The other way round: the route is right when it is chosen, and refused after the change of vaccine.
  refusedLater: await run(steps(vaccine('bcg'), route('oral'), date(FUTURE), vaccine('opv1'))),
  refusedLaterAndBack: await run(steps(vaccine('bcg'), route('oral'), date(FUTURE), vaccine('opv1'), route('intradermal'), vaccine('bcg'))),
  edit: {
    unchanged: await run(steps(vaccine('opv1'), vaccine('bcg')), saved),
    route: await run(steps(vaccine('opv1'), route('oral'), vaccine('bcg')), saved),
    routeAndBack: await run(steps(vaccine('opv1'), route('oral'), route('intradermal'), vaccine('bcg')), saved),
    otherVaccine: await run(steps(vaccine('opv1', '_1'), route('oral', '_1'), vaccine('ipv', '_1')), saved),
    refused: await run(steps(vaccine('opv1'), route('oral')), saved),
    removed: await run(steps(vaccine('opv1', '_1'), route('oral', '_1'), (form) => form.removeRow(1)), saved),
  },
}));
