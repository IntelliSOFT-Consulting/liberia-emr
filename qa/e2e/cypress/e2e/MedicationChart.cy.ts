import { byName, type Context, now, patientWithVisit, voidPatient } from '../support/clinical-api';
import { loadLocalEsms } from '../support/local-esm';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * The medication chart of an admitted client (LE-710), as the real roles: a dose given, the same medicine recorded by
 * two requests at the same moment, a correction on the page, and who is refused.
 */

const run = `${Date.now()}`;
const password = runPassword('Chart');
const ROLES = ['Nurse', 'Midwife', 'Physician Assistant', 'Clinician', 'Pharmacist', 'Facility in-charge', 'Lab Technician', 'Registrar'];
const userFor = (role: string): Auth => ({ username: `e2e-chart-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

type Medicine = { uuid: string; state: string; canRecord: boolean; route: { uuid: string } };
type Dose = { uuid: string; time: string; corrected?: boolean; why?: string };

describe('Medication chart', () => {
  const meta: Record<string, string> = {};
  let client: Context;
  const url = () => `${REST}/liberiaemr/medicationchart/${client.patient}`;
  const moved = (type: string) =>
    asAdmin('POST', `${REST}/encounter`, {
      patient: client.patient, visit: client.visit, location: client.location, encounterType: meta[type], encounterDatetime: now(-60),
    });
  const medicine = (role: string): Cypress.Chainable<Medicine> =>
    api(userFor(role), 'GET', url()).then(({ body }) => {
      expect(body.medicines, `prescriptions the ${role} reads`).to.have.length(1);
      return body.medicines[0] as Medicine;
    });
  const entry = ({ uuid, route }: Medicine, part: Record<string, unknown> = {}) => ({
    order: uuid, time: new Date().toISOString(), given: true, amount: 1, route: route.uuid, seen: [], ...part,
  });
  const record = (role: string, body: Record<string, unknown>) => api(userFor(role), 'POST', `${url()}/dose`, body, false);

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    makeProvider(userFor('Physician Assistant')).then((uuid) => { meta.prescriber = uuid; });
    patientWithVisit('F', '1990-03-14').then((context) => { client = context; });
    asAdmin('GET', `${REST}/encountertype?v=custom:(uuid,name)&limit=100`).then(({ body }) => {
      ['Order', 'Admission'].forEach((name) => { meta[name] = byName(body.results, name); });
    });
    asAdmin('GET', `${REST}/caresetting?v=custom:(uuid,name)`).then(({ body }) => { meta.outpatient = byName(body.results, 'Outpatient'); });
    asAdmin('GET', `${REST}/orderentryconfig`).then(({ body: config }) => {
      asAdmin('GET', `${REST}/drug?q=amoxicillin&v=custom:(uuid,concept:(uuid))&limit=1`).then(({ body: drugs }) => {
        api(userFor('Physician Assistant'), 'POST', `${REST}/encounter`, {
          patient: client.patient, visit: client.visit, location: client.location, encounterType: meta.Order, encounterDatetime: now(-120),
          orders: [{
            type: 'drugorder', patient: client.patient, careSetting: meta.outpatient, orderer: meta.prescriber, action: 'NEW', urgency: 'ROUTINE',
            concept: drugs.results[0].concept.uuid, drug: drugs.results[0].uuid, dosingType: 'org.openmrs.SimpleDosingInstructions',
            dose: 1, doseUnits: config.drugDosingUnits[0].uuid, route: config.drugRoutes[0].uuid, frequency: config.orderFrequencies[0].uuid,
            quantity: 10, quantityUnits: config.drugDispensingUnits[0].uuid, numRefills: 0,
          }],
        }).its('status').should('eq', 201);
      });
    });
  });

  after(() => voidPatient(client?.patient));

  it('takes a dose from a Nurse or Midwife only, and only after the admission', () => {
    medicine('Nurse').then((ordered) => {
      expect(ordered.canRecord, 'before the admission').to.eq(false);
      record('Nurse', entry(ordered)).its('status').should('eq', 409);
      moved('Admission');
      ['Physician Assistant', 'Clinician', 'Pharmacist', 'Facility in-charge'].forEach((role) => {
        medicine(role).its('canRecord').should('eq', false);
        record(role, entry(ordered)).its('status').should('eq', 403);
      });
      ['Lab Technician', 'Registrar'].forEach((role) => api(userFor(role), 'GET', url(), undefined, false).its('status').should('eq', 403));
      record('Nurse', entry(ordered, { time: new Date(Date.now() + 600000).toISOString() })).its('status').should('eq', 400);
      record('Nurse', entry(ordered)).then(({ status, body }) => {
        expect(status, JSON.stringify(body)).to.eq(201);
        record('Midwife', entry(ordered)).then(({ status: again, body: asked }) => {
          expect(again, 'the same medicine again').to.eq(409);
          expect(asked.earlier.map(({ uuid }: Dose) => uuid)).to.deep.eq([body.uuid]);
        });
        // A dose is written on this page only.
        api(userFor('Nurse'), 'DELETE', `${REST}/encounter/${body.uuid}`, undefined, false).its('status').should('be.at.least', 400);
        api(userFor('Midwife'), 'POST', `${url()}/dose/${body.uuid}/correction`, { remove: true, why: 'e2e' }).its('status').should('eq', 201);
      });
    });
  });

  /** Signing in reads the database on the same connection, before the dose is saved. */
  [
    { how: 'from one session', headers: {}, credentials: 'same-origin' as const, role: 'Nurse' },
    { how: 'from an account that signs in with each request', headers: null, credentials: 'omit' as const, role: 'Midwife' },
  ].forEach(({ how, headers, credentials, role }) => it(`saves one of two records made at the same moment ${how}, and asks about the other`, () => {
    medicine('Nurse').then((ordered) => {
      loginAs(userFor('Nurse'), 'medication-chart');
      cy.visit('/openmrs/spa/home');
      const { username, password: secret } = userFor(role);
      cy.window().then({ timeout: 60000 }, (page) => {
        const send = () =>
          page.fetch(`${url()}/dose`, {
            method: 'POST', credentials, body: JSON.stringify(entry(ordered)),
            headers: { Accept: 'application/json', 'Content-Type': 'application/json', ...(headers ?? { Authorization: `Basic ${btoa(`${username}:${secret}`)}` }) },
          }).then((answer) => answer.json().then((body) => ({ status: answer.status, uuid: body.uuid as string })));
        return Promise.all([send(), send()]);
      }).then((answers) => {
        expect(answers.map(({ status }) => status).sort()).to.deep.eq([201, 409]);
        const saved = answers.find(({ status }) => status === 201);
        api(userFor('Nurse'), 'POST', `${url()}/dose/${saved?.uuid}/correction`, { remove: true, why: 'e2e' }).its('status').should('eq', 201);
        // The timeline of the visit lists its encounters. A removed dose is not among them.
        asAdmin('GET', `${REST}/visit/${client.visit}?v=custom:(uuid,encounters:(uuid))`).then(({ body }) =>
          expect(body.encounters.map(({ uuid }: Dose) => uuid)).not.to.include(saved?.uuid));
      });
    });
  }));

  it('shows the dose on the page, with the allergies, and keeps the first record when it is corrected', () => {
    medicine('Nurse').then((ordered) => record('Nurse', entry(ordered)).its('status').should('eq', 201));
    loginAs(userFor('Nurse'), 'medication-chart');
    loadLocalEsms([{ module: '@liberiaemr/esm-liberia-patient-chart-extension', dir: 'esm-liberia-patient-chart-extension', needs: 'liberia-medication-chart' }]);
    cy.visit(`/openmrs/spa/patient/${client.patient}/chart/medication-chart`);
    cy.contains('h2', 'Medication chart', { timeout: 60000 }).should('be.visible');
    cy.contains('It is not known whether the client has allergies').should('be.visible');
    cy.contains('button', /^Correct$/).click();
    cy.contains('It is not known whether the client has allergies').should('be.visible');
    cy.get('#dose-why').type('e2e: half was spat out');
    cy.get('#dose-given').check({ force: true });
    cy.get('#dose-amount').clear().type('0.5');
    cy.contains('This is not what was prescribed').should('be.visible');
    cy.contains('button', 'Save record').click();
    cy.contains('e2e: half was spat out', { timeout: 30000 }).should('be.visible');
    api(userFor('Nurse'), 'GET', url()).then(({ body }) => {
      const doses = body.doses as Array<Dose & { amount: number }>;
      expect(doses.filter(({ corrected }) => !corrected).map(({ amount }) => amount), 'records that count').to.deep.eq([0.5]);
      expect(doses.filter(({ why }) => why === 'e2e: half was spat out').map(({ amount }) => amount), 'the first record').to.deep.eq([1]);
    });
  });
});
