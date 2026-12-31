import {
  answer, type Context, day, formSchema, type FormSchema, now, obs, patientWithVisit, savedObs, valueOf, voidPatient,
} from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * LE-667: one list of the facility's open referrals. Written and closed over REST as the Nurse, who
 * records them, and read as each role; the page itself is opened once. The database holds referrals of
 * other specs, so each check looks for its own by the name of the receiving facility.
 */

const LIST = `${REST}/liberiaemr/openreferrals`;
const READERS = ['Nurse', 'Physician Assistant', 'Facility in-charge'];
const REFUSED = ['Midwife', 'Pharmacist', 'Lab Technician', 'Registrar', 'Records Officer'];
const DAY = 86400;

const run = `${Date.now()}`;
const password = runPassword('Refer');
const userFor = (role: string): Auth => ({ username: `e2e-refer-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

type Row = { encounterUuid: string; patientUuid: string; daysOpen: number; urgency: string; destination: string; referralDate: string };

describe('Open referrals (LE-667)', () => {
  const routine = `QA Routine Hospital ${run}`;
  const emergency = `QA Emergency Hospital ${run}`;
  const elsewhere = `QA Elsewhere Hospital ${run}`;
  let client: Context;
  let schema: FormSchema;
  let otherLocation: string;
  const referral: Record<string, string> = {};

  const refer = (urgency: string, destination: string, daysAgo: number, location = client.location) =>
    api(userFor('Nurse'), 'POST', `${REST}/encounter`, {
      patient: client.patient, visit: client.visit, location, encounterType: schema.encounterType, form: schema.uuid,
      encounterDatetime: now(-daysAgo * DAY - 60),
      obs: [
        obs(schema, 'urgency', answer(schema, 'urgency', urgency)),
        obs(schema, 'receiving_facility', destination),
        obs(schema, 'referral_reason', `QA private reason ${run}`),
      ],
    }).then(({ status, body }) => {
      expect(status, destination).to.eq(201);
      referral[destination] = body.uuid;
    });

  /** This spec's rows, whatever page they are on. */
  const listed = (role = 'Nurse', query = ''): Cypress.Chainable<Array<Row>> => {
    const rows: Array<Row> = [];
    const read = (from: number): void => {
      api(userFor(role), 'GET', `${LIST}?limit=100&startIndex=${from}${query}`).then(({ body }) => {
        expect(JSON.stringify(body), 'no clinical text on the list').not.to.contain('QA private reason');
        rows.push(...body.results.filter((row: Row) => row.destination?.endsWith(run)));
        if (from + 100 < body.totalCount) read(from + 100);
      });
    };
    read(0);
    return cy.then(() => rows);
  };
  const destinations = () => listed().then((rows) => rows.map((row) => row.destination).sort());

  before(() => {
    [...READERS, ...REFUSED].forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1988-03-03', 6 * DAY).then((context) => { client = context; });
    formSchema('Referral').then((loaded) => { schema = loaded; });
    asAdmin('POST', `${REST}/location`, { name: `QA Other Facility ${run}`, description: 'Synthetic, for one test' }).then(({ body }) => { otherLocation = body.uuid; });
    cy.then(() => refer('Routine', routine, 5));
    cy.then(() => refer('Emergency', emergency, 2));
    cy.then(() => refer('Routine', elsewhere, 1, otherLocation));
  });

  after(() => {
    voidPatient(client?.patient);
    if (otherLocation) asAdmin('DELETE', `${REST}/location/${otherLocation}?reason=e2e-cleanup`);
  });

  READERS.forEach((role) => {
    it(`lists both open referrals of one client to the ${role}, and none of another facility`, () => {
      listed(role).then((rows) => {
        expect(rows.map((row) => [row.destination, row.urgency, row.daysOpen, row.patientUuid]), 'longest open first').to.deep.eq([
          [routine, 'ROUTINE', 5, client.patient],
          [emergency, 'EMERGENCY', 2, client.patient],
        ]);
      });
    });
  });

  REFUSED.forEach((role) => {
    it(`refuses the ${role}`, () => {
      api(userFor(role), 'GET', LIST, undefined, false).then(({ status, body }) => {
        expect(status).to.eq(403);
        expect(JSON.stringify(body)).not.to.contain(run);
      });
    });
  });

  it('puts emergencies first when sorted by urgency', () => {
    listed('Nurse', '&sort=urgency&direction=desc').then((rows) =>
      expect(rows.map((row) => row.destination)).to.deep.eq([emergency, routine]));
  });

  it('drops a referral only when both feedback answers are there, and lists it again when one is removed', () => {
    const add = (id: string, value: string) =>
      cy.then(() => api(userFor('Nurse'), 'POST', `${REST}/encounter/${referral[routine]}`, { obs: [obs(schema, id, value)] })).its('status').should('eq', 200);
    const both = [emergency, routine].sort();
    add('referral_outcome', 'Seen and returned');
    destinations().should('deep.eq', both);
    add('closed_date', day());
    destinations().should('deep.eq', [emergency]);

    ['referral_outcome', 'closed_date'].forEach((id) => {
      cy.then(() => savedObs(referral[routine])).then((rows) => {
        const row = rows.find(({ formFieldPath }) => formFieldPath === `rfe-forms-${id}`);
        expect(row, id).to.exist;
        const value = String(valueOf(row)).slice(0, id === 'closed_date' ? 10 : undefined);
        asAdmin('DELETE', `${REST}/obs/${row!.uuid}?reason=e2e`);
        destinations().should('deep.eq', both);
        add(id, value);
        destinations().should('deep.eq', [emergency]);
      });
    });
    // Open again, for the page below.
    cy.then(() => savedObs(referral[routine])).then((rows) =>
      asAdmin('DELETE', `${REST}/obs/${rows.find(({ formFieldPath }) => formFieldPath === 'rfe-forms-closed_date')!.uuid}?reason=e2e`));
    destinations().should('deep.eq', both);
  });

  it('shows the Nurse the page from the home menu, and opens the client\'s chart', () => {
    loginAs(userFor('Nurse'), 'open-referrals');
    cy.visit('/openmrs/spa/home');
    cy.contains('a', /^Open referrals$/, { timeout: 60000 }).click();
    cy.contains('h1', 'Open referrals', { timeout: 60000 }).should('be.visible');
    cy.contains('tbody tr', emergency, { timeout: 30000 }).within(() => {
      cy.contains('Emergency').should('be.visible');
      cy.get('td').last().should('have.text', '2');
      cy.get('a').click();
    });
    cy.location('pathname', { timeout: 30000 }).should((path) => expect(path).to.contain(`/patient/${client.patient}/chart`));
  });

  it('shows the Midwife, who cannot read referrals, no menu entry', () => {
    loginAs(userFor('Midwife'), 'open-referrals');
    cy.visit('/openmrs/spa/home');
    cy.contains('a', /service queues/i, { timeout: 60000 }).should('exist');
    cy.contains('a', /^Open referrals$/).should('not.exist');
  });
});
