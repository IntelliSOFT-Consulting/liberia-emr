import { byName, type Context, day, now, patientWithVisit, voidPatient, formSchema, type FormSchema, obs, type ObsPayload, answer, saveAs } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * EMR.K appointment states over REST (LE-16): book, check in, complete, miss, cancel and reschedule,
 * as a role that may manage appointments; a view-only role is refused; a next-visit date on a form
 * books one appointment for that form's service and moves it when the date is edited; a client marked as
 * deceased keeps no future appointment. The answer about SMS reminders is kept;
 * nothing is sent.
 */

const run = Date.now();
const nurse: Auth = { username: `e2e-appt-nurse-${run}`, password: runPassword('Appt') };
const registrar: Auth = { username: `e2e-appt-registrar-${run}`, password: runPassword('Appt') };
const midwife: Auth = { username: `e2e-appt-midwife-${run}`, password: runPassword('Appt') };

type Appointment = { uuid: string; status: string; startDateTime: number; service: { name: string } };

describe('Appointments', () => {
  let context: Context;
  const services: Record<string, string> = {};
  const NAMES = ['Outpatient Department', 'Antenatal Care', 'Postnatal Care', 'Family Planning', 'Immunization'];

  before(() => {
    createUser(nurse, ['Nurse']);
    createUser(midwife, ['Midwife']);
    createUser(registrar, ['Registrar']);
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

  /**
   * The appointment for a form's date is saved by a listener on another thread, after the form's own
   * save has answered. So this reads until the patient's only appointment is on this day, for
   * this service, for up to 30 seconds. A lost move, or a second appointment, never matches and fails.
   */
  const expectBooked = (date: string, service: string, what: string, deadline = Date.now() + 30000): void => {
    mine().then((rows) => {
      const found = rows.map((row) => `${new Date(row.startDateTime).toISOString().slice(0, 10)} ${row.service.name}`);
      if (!Cypress._.isEqual(found, [`${date} ${service}`]) && Date.now() < deadline) {
        cy.wait(500).then(() => expectBooked(date, service, what, deadline));
        return;
      }
      expect(found, what).to.deep.eq([`${date} ${service}`]);
    });
  };

  /** @param before what to do before each look */
  const expectCancelled = (what: string, before: () => void = () => {}, deadline = Date.now() + 30000): void => {
    before();
    mine().then((rows) => {
      const found = rows.map(({ status }) => status);
      if (!Cypress._.isEqual(found, ['Cancelled']) && Date.now() < deadline) {
        cy.wait(500).then(() => expectCancelled(what, before, deadline));
        return;
      }
      expect(found, what).to.deep.eq(['Cancelled']);
    });
  };

  /** Saves the date on the form, edits it and deletes the form: one appointment, which moves and is cancelled. */
  const bookThenEdit = (user: Auth, schema: FormSchema, path: string, service: string, others: Array<ObsPayload> = []) => {
    saveAs(user, schema, context, [...others, obs(schema, path, day(14))]).then(({ status, body }) => {
      expect(status).to.eq(201);
      expectBooked(day(14), service, 'booked once');
      asAdmin('GET', `${REST}/encounter/${body.uuid}?v=custom:(obs:(uuid,formFieldPath))`).then(({ body: saved }) => {
        const date = saved.obs.find((row: { formFieldPath: string }) => row.formFieldPath === `rfe-forms-${path}`);
        api(user, 'POST', `${REST}/encounter/${body.uuid}`, { obs: [{ ...obs(schema, path, day(21)), uuid: date.uuid }] })
          .its('status').should('eq', 200);
      });
      expectBooked(day(21), service, 'moved, not added');
      // Deleting the form cancels the appointment that it made, on the same thread as above.
      asAdmin('DELETE', `${REST}/encounter/${body.uuid}?reason=QA`);
      expectCancelled('cancelled with its form');
    });
  };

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

  it('books an outpatient appointment from the OPD form\'s follow-up date, and moves it when the date is edited', () => {
    formSchema('OPD Consultation Form').then((schema) => {
      bookThenEdit(nurse, schema, 'followupDate', 'Outpatient Department', [
        obs(schema, 'presentingComplaint', 'QA follow-up'),
        obs(schema, 'followupRequired', answer(schema, 'followupRequired', 'Yes')),
      ]);
    });
  });

  // The Midwife may only view appointments: the server books, not the user.
  it('books an Antenatal Care appointment from an antenatal form saved by a Midwife, and moves it', () => {
    formSchema('ANC Follow-up Visit').then((schema) => bookThenEdit(midwife, schema, 'returnDate', 'Antenatal Care'));
  });

  // The clean-up runs every ten minutes. This runs it at once.
  it('cancels a booking by hand when the client is marked as deceased', () => {
    book(nurse, booking('Postnatal Care', 5)).its('status').should('eq', 200);
    asAdmin('GET', `${REST}/concept?source=CIEL&code=1065&v=custom:(uuid)`).then(({ body }) => {
      // Any concept will do as the cause.
      asAdmin('POST', `${REST}/person/${context.patient}`, { dead: true, deathDate: now(-5), causeOfDeath: body.results[0].uuid });
    });
    expectCancelled('cancelled by the clean-up', () => {
      asAdmin('POST', `${REST}/taskaction`, { action: 'runtask', tasks: ['LiberiaEMR Appointment Clean-up'] });
    });
  });

  it('records the answer about SMS reminders, and keeps the earlier one when it is changed', () => {
    const concepts: Record<string, string> = {};
    let type = '';
    const save = (user: Auth, value: string) =>
      api(user, 'POST', `${REST}/patient/${context.patient}`, { person: { attributes: [{ attributeType: type, value }] } }, false);
    const answers = () =>
      asAdmin('GET', `${REST}/person/${context.patient}/attribute?v=custom:(uuid,value,attributeType:(uuid))`)
        .then(({ body }) => body.results.filter((row: { attributeType: { uuid: string } }) => row.attributeType.uuid === type));

    asAdmin('GET', `${REST}/personattributetype?v=custom:(uuid,name)&limit=100`).then(({ body }) => {
      type = byName(body.results, 'Appointment Reminders by SMS');
      byName(body.results, 'Shared Phone');
    });
    ['1065', '1066'].forEach((code) => {
      asAdmin('GET', `${REST}/concept?source=CIEL&code=${code}&v=custom:(uuid)`).then(({ body }) => { concepts[code] = body.results[0].uuid; });
    });
    cy.then(() => answers()).then((rows) => expect(rows, 'nobody has asked yet').to.have.length(0));
    cy.then(() => save(registrar, concepts['1065'])).its('status').should('eq', 200);
    cy.then(() => answers()).then((first) => {
      expect(first).to.have.length(1);
      expect(first[0].value.uuid).to.eq(concepts['1065']);
      save(registrar, concepts['1066']).its('status').should('eq', 200);
      answers().then((second) => {
        expect(second).to.have.length(1);
        expect(second[0].value.uuid).to.eq(concepts['1066']);
        expect(second[0].uuid).not.to.eq(first[0].uuid);
      });
      asAdmin('GET', `${REST}/person/${context.patient}/attribute/${first[0].uuid}?v=custom:(uuid,voided,value,auditInfo)`).then(({ body }) => {
        expect(body.voided, 'the earlier answer is kept').to.eq(true);
        expect(body.value.uuid).to.eq(concepts['1065']);
        expect(body.auditInfo.voidedBy.display).to.eq(registrar.username);
        expect(body.auditInfo.dateVoided).to.be.a('string');
      });
    });
    cy.then(() => save(nurse, concepts['1065'])).its('status').should('eq', 403);
  });
});
