import { byName, type Context, day, patientWithVisit, voidPatient, formSchema, obs, answer, saveAs } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * EMR.K appointment states over REST (LE-16): book, check in, complete, miss, cancel and reschedule,
 * as a role that may manage appointments; a view-only role is refused; a next-visit date on a form
 * books one appointment and moves it when the date is edited. SMS reminders are not delivered.
 */

const run = Date.now();
const nurse: Auth = { username: `e2e-appt-nurse-${run}`, password: runPassword('Appt') };
const midwife: Auth = { username: `e2e-appt-midwife-${run}`, password: runPassword('Appt') };

type Appointment = { uuid: string; status: string; startDateTime: number; service: { name: string } };

describe('Appointments', () => {
  let context: Context;
  const services: Record<string, string> = {};
  const NAMES = ['Outpatient Department', 'Antenatal Care', 'Postnatal Care', 'Family Planning', 'Immunization'];

  before(() => {
    createUser(nurse, ['Nurse']);
    createUser(midwife, ['Midwife']);
    asAdmin('GET', `${REST}/appointmentService/all/full`).then(({ body }) => {
      NAMES.forEach((name) => { services[name] = byName(body, name); });
    });
  });
  beforeEach(() => { patientWithVisit('F', '1992-01-15').then((created) => { context = created; }); });
  afterEach(() => voidPatient(context?.patient));

  const booking = (service: string, offsetDays: number, extra: Record<string, unknown> = {}) => ({
    patientUuid: context.patient, serviceUuid: services[service], locationUuid: context.location, appointmentKind: 'Scheduled',
    startDateTime: `${day(offsetDays)}T09:00:00.000+0000`, endDateTime: `${day(offsetDays)}T09:30:00.000+0000`, providers: [], comments: '', ...extra,
  });
  const book = (user: Auth, body: Record<string, unknown>) => api(user, 'POST', `${REST}/appointment`, body, false);
  const change = (user: Auth, uuid: string, toStatus: string) =>
    api(user, 'POST', `${REST}/appointments/${uuid}/status-change`, { toStatus, onDate: new Date().toISOString(), timeZone: 'UTC' }, false);
  const mine = (): Cypress.Chainable<Array<Appointment>> =>
    asAdmin('POST', `${REST}/appointments/search`, { patientUuid: context.patient, startDate: `${day(-1)}T00:00:00.000Z` }).its('body');

  it('books each clinic service', () => {
    NAMES.forEach((name, index) => {
      book(nurse, booking(name, index + 1)).then(({ status, body }) => {
        expect(status, name).to.eq(200);
        expect(body.status).to.eq('Scheduled');
      });
    });
    mine().then((rows) => expect(rows.map((row) => row.service.name).sort()).to.deep.eq([...NAMES].sort()));
  });

  [['CheckedIn', 'Completed'], ['Missed'], ['Cancelled']].forEach((path) => {
    it(`moves an appointment from Scheduled to ${path.join(', then ')}`, () => {
      book(nurse, booking('Outpatient Department', 0)).then(({ body }) => {
        path.forEach((status) => {
          change(nurse, body.uuid, status).its('status').should('eq', 200);
          mine().then((rows) => expect(rows.find((row) => row.uuid === body.uuid)!.status).to.eq(status));
        });
      });
    });
  });

  it('reschedules the same appointment to a new date', () => {
    book(nurse, booking('Outpatient Department', 3)).then(({ body }) => {
      book(nurse, booking('Outpatient Department', 9, { uuid: body.uuid })).its('status').should('eq', 200);
      mine().then((rows) => {
        expect(rows, 'still one appointment').to.have.length(1);
        expect(new Date(rows[0].startDateTime).toISOString().slice(0, 10)).to.eq(day(9));
        expect(rows[0].status).to.eq('Scheduled');
      });
    });
  });

  it('refuses booking and status changes by a role that may only view', () => {
    book(midwife, booking('Antenatal Care', 2)).its('status').should('be.within', 400, 403);
    book(nurse, booking('Antenatal Care', 2)).then(({ body }) => {
      change(midwife, body.uuid, 'CheckedIn').its('status').should('be.within', 400, 403);
      mine().then((rows) => expect(rows.map(({ status }) => status)).to.deep.eq(['Scheduled']));
    });
  });

  it('books one appointment from a form\'s follow-up date, and moves it when the date is edited', () => {
    formSchema('OPD Consultation Form').then((schema) => {
      const path = 'followupDate';
      saveAs(nurse, schema, context, [
        obs(schema, 'presentingComplaint', 'QA follow-up'),
        obs(schema, 'followupRequired', answer(schema, 'followupRequired', 'Yes')),
        obs(schema, path, day(14)),
      ]).then(({ status, body }) => {
        expect(status).to.eq(201);
        mine().then((rows) => {
          expect(rows, 'booked once').to.have.length(1);
          expect(new Date(rows[0].startDateTime).toISOString().slice(0, 10)).to.eq(day(14));
        });
        asAdmin('GET', `${REST}/encounter/${body.uuid}?v=custom:(obs:(uuid,formFieldPath))`).then(({ body: saved }) => {
          const date = saved.obs.find((row: { formFieldPath: string }) => row.formFieldPath === `rfe-forms-${path}`);
          api(nurse, 'POST', `${REST}/encounter/${body.uuid}`, { obs: [{ ...obs(schema, path, day(21)), uuid: date.uuid }] })
            .its('status').should('eq', 200);
        });
        mine().then((rows) => {
          expect(rows, 'moved, not added').to.have.length(1);
          expect(new Date(rows[0].startDateTime).toISOString().slice(0, 10)).to.eq(day(21));
        });
      });
    });
  });
});
