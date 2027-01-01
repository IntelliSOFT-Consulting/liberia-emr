import { type Context, patientWithVisit, voidPatient } from '../support/clinical-api';
import { loadLocalEsms } from '../support/local-esm';
import { api, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * Imaging requests and reports (LE-716), as the real roles: a request, the work list, two results at the same moment,
 * a report and its correction on the page, and who is refused.
 */

const run = `${Date.now()}`;
const password = runPassword('Imaging');
const ROLES = ['Clinician', 'Physician Assistant', 'Nurse', 'Midwife', 'Registrar'];
const userFor = (role: string): Auth => ({ username: `e2e-imaging-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

type Named = { uuid: string; display: string };
type Row = { uuid: string; patientUuid: string; urgency: string; status: string; result: { uuid: string } | null; earlier: Array<{ conclusion: string }> };

describe('Imaging', () => {
  let client: Context;
  const url = () => `${REST}/liberiaemr/imaging/patient/${client.patient}`;
  const one = (all: Named[], text: string) => {
    const found = all.find(({ display }) => display.includes(text));
    expect(found, text).to.not.eq(undefined);
    return (found as Named).uuid;
  };
  const ask = (examination: string, urgency: string, part: Record<string, unknown> = {}) =>
    api(userFor('Physician Assistant'), 'GET', url()).then(({ body }) =>
      api(userFor('Physician Assistant'), 'POST', `${url()}/request`, {
        examination: one(body.examinations, examination), urgency: one(body.urgency, urgency), question: 'e2e: is there a fracture?',
        pregnancy: one(body.pregnancy, 'Possibly'), ...part,
      }, false));
  const requests = (): Cypress.Chainable<Row[]> => api(userFor('Clinician'), 'GET', url()).then(({ body }) => body.requests as Row[]);

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1990-03-14').then((context) => { client = context; });
  });

  after(() => voidPatient(client?.patient));

  it('takes a whole request from a requester only, and lists emergencies first', () => {
    ask('chest', 'Routine', { pregnancy: '' }).its('status').should('eq', 400);
    ask('chest', 'Routine').its('status').should('eq', 201);
    ask('chest', 'Routine').its('status').should('eq', 409);
    ask('wrist', 'Emergency').its('status').should('eq', 400);
    ask('Ultrasound: abdomen', 'Emergency').its('status').should('eq', 201);
    api(userFor('Clinician'), 'GET', `${REST}/liberiaemr/imaging/open`).then(({ body }) => {
      const rows = body.results as Row[];
      const urgencies = rows.map(({ urgency }) => urgency);
      expect(urgencies.lastIndexOf('EMERGENCY'), 'emergencies first').to.be.lessThan(urgencies.indexOf('ROUTINE'));
      expect(rows.filter(({ patientUuid }) => patientUuid === client.patient)).to.have.length(2);
    });
    api(userFor('Nurse'), 'GET', url()).its('body').should('include', { mayRequest: false, mayReport: false });
    ['Midwife', 'Registrar'].forEach((role) => api(userFor(role), 'GET', url(), undefined, false).its('status').should('eq', 403));
    requests().then(([latest]) => {
      api(userFor('Nurse'), 'POST', `${url()}/request/${latest.uuid}/result`, { outcome: 'NOT_DONE', reason: 'e2e' }, false).its('status').should('eq', 403);
      // It is written on this page only.
      api(userFor('Clinician'), 'DELETE', `${REST}/encounter/${latest.uuid}`, undefined, false).its('status').should('be.at.least', 400);
    });
  });

  it('saves one of two results sent at the same moment', () => {
    requests().then(([latest]) => {
      loginAs(userFor('Clinician'), 'imaging');
      cy.visit('/openmrs/spa/home');
      cy.window().then({ timeout: 60000 }, (page) => {
        const send = () =>
          page.fetch(`${url()}/request/${latest.uuid}/result`, {
            method: 'POST', credentials: 'same-origin', headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
            body: JSON.stringify({ outcome: 'NOT_DONE', reason: 'e2e: no gel', seen: null }),
          }).then(({ status }) => status);
        return Promise.all([send(), send()]);
      }).then((statuses) => expect(statuses.sort()).to.deep.eq([201, 409]));
    });
  });

  it('goes from the work list to the chart, where a report is written and corrected', () => {
    loginAs(userFor('Clinician'), 'imaging');
    loadLocalEsms([
      { module: '@liberiaemr/esm-liberia-patient-chart-extension', dir: 'esm-liberia-patient-chart-extension', needs: 'liberia-imaging' },
      { module: '@liberiaemr/esm-liberia-reports-app', dir: 'esm-liberia-reports-app', needs: 'open-imaging-dashboard' },
    ]);
    cy.visit('/openmrs/spa/home/open-imaging');
    cy.get(`a[href*="${client.patient}/chart/imaging"]`, { timeout: 60000 }).first().click();
    cy.contains('button', /^Record examination$/, { timeout: 60000 }).click();
    cy.contains('Possibly pregnant').should('be.visible');
    cy.get('#imaging-done').check({ force: true });
    cy.get('#imaging-findings').type('e2e: clear');
    cy.get('#imaging-conclusion').type('e2e: no fracture');
    cy.get('#imaging-reporter').type('e2e Reader');
    cy.contains('button', /^Save$/).click();
    cy.contains('Report ready', { timeout: 30000 }).should('be.visible');
    cy.contains('button', /^Correct report$/).click();
    cy.get('#imaging-conclusion').clear().type('e2e: fracture of a rib');
    cy.contains('button', /^Save$/).click();
    cy.contains('Enter why the record is changed').should('be.visible');
    cy.get('#imaging-why').type('e2e: read again');
    cy.contains('button', /^Save$/).click();
    cy.contains('Earlier versions (1)', { timeout: 30000 }).click();
    cy.contains('e2e: no fracture').should('be.visible');
    requests().then((rows) => {
      const [reported] = rows.filter(({ status }) => status === 'REPORTED');
      expect(reported.earlier.map(({ conclusion }) => conclusion)).to.deep.eq(['e2e: no fracture']);
    });
  });
});
