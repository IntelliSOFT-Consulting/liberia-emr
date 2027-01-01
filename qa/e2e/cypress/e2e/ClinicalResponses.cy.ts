import { type Context, formSchema, obs, patientWithVisit, questionsOf, saveAs, savedObs, voidPatient } from '../support/clinical-api';
import { admin, api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * Clinical answers in a browser that several users share (LE-670), and FHIR reports by role (LE-678).
 *
 * The browser asks for the same address as one user and then as another, and each is given what that user may read.
 * After signing out, Back does not show the chart. A DiagnosticReport is read by those who may read every result it names.
 */

const FHIR = '/openmrs/ws/fhir2/R4';
const run = `${Date.now()}`;
const password = runPassword('Answers');
const userFor = (role: string): Auth => ({ username: `e2e-responses-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const ROLES = ['Nurse', 'Lab Technician', 'Midwife', 'Clinician'];
const FORMS = { consultation: 'OPD Consultation Form', triage: 'Triage Form' };
type Kind = keyof typeof FORMS;
type Bundle = { total?: number; entry?: Array<{ resource?: { id: string } }> };

describe('Clinical responses belong to the user who asked', () => {
  let client: Context;
  const encounters = {} as Record<Kind, string>;
  const observations = {} as Record<Kind, string>;

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1991-06-17').then((created) => { client = created; });
    (Object.keys(FORMS) as Array<Kind>).forEach((kind) => {
      formSchema(FORMS[kind]).then((schema) => {
        const [id, value] = kind === 'triage' ? ['temp', 37.5] : ['presentingComplaint', 'QA complaint'];
        expect(questionsOf(schema).map((question) => question.id)).to.include(id);
        saveAs(userFor('Nurse'), schema, client, [obs(schema, id as string, value)]).then(({ status, body }) => {
          expect(status, kind).to.eq(201);
          encounters[kind] = body.uuid;
          savedObs(body.uuid).then((rows) => { observations[kind] = rows[0].uuid; });
        });
      });
    });
  });
  after(() => voidPatient(client?.patient));

  describe('a browser that several users share (LE-670)', () => {
    it('is told to keep no REST or FHIR answer, and is never answered "not changed"', () => {
      const user = userFor('Nurse');
      cy.then(() => [
        `${REST}/encounter?patient=${client.patient}&v=default`,
        `${REST}/encounter/${encounters.consultation}`,
        `${REST}/obs?patient=${client.patient}`,
        `${REST}/visit/${client.visit}`,
        `${REST}/patient/${client.patient}?v=full`,
        `${FHIR}/Patient/${client.patient}`,
        `${FHIR}/Encounter/${encounters.triage}`,
        `${FHIR}/Observation?patient=${client.patient}`,
      ]).then((addresses) => addresses.forEach((url) => {
        [{}, { 'If-None-Match': '*' }, { 'If-Modified-Since': new Date(Date.now() + 86400000).toUTCString() }].forEach((question) => {
          cy.clearCookie('JSESSIONID');
          cy.request({ url, auth: user, headers: { Accept: 'application/json', ...question } }).then(({ status, headers, body }) => {
            const asked = `${url.replace(/\?.*/, '')} ${JSON.stringify(question)}`;
            expect(status, asked).to.eq(200);
            expect(body, asked).to.be.an('object').and.not.be.empty;
            expect(String(headers['cache-control']), asked).to.match(/^no-store$/);
            expect(headers, asked).not.to.have.any.keys('etag', 'last-modified');
          });
        });
      }));
    });

    it('gives the second user their own answer at an address that the first user has read', () => {
      const address = () => `${REST}/encounter?patient=${client.patient}&v=custom:(uuid)&limit=50`;
      /** By the page itself, so that the browser may use what it kept. cy.request would not. */
      const read = (role: string) => {
        loginAs(userFor(role), 'responses-shared');
        cy.visit('/openmrs/spa/home');
        cy.get('header', { timeout: 60000 }).should('be.visible');
        return cy.window().then((page) =>
          cy.wrap(page.fetch(address(), { headers: { Accept: 'application/json' } }).then((answer) => answer.json()), { timeout: 30000 }),
        ).then((body) => (body as { results: Array<{ uuid: string }> }).results.map(({ uuid }) => uuid).sort());
      };
      const both = () => Object.values(encounters).sort();
      read('Nurse').then((uuids) => expect(uuids, 'the Nurse').to.deep.eq(both()));
      read('Lab Technician').then((uuids) => expect(uuids, 'the Lab Technician, after the Nurse').to.deep.eq([encounters.triage]));
      read('Nurse').then((uuids) => expect(uuids, 'the Nurse again').to.deep.eq(both()));
    });

    it('shows nothing of the chart on Back after signing out', () => {
      const LOGIN = { timeout: 60000 };
      let name: string;
      cy.then(() => asAdmin('GET', `${REST}/person/${client.patient}?v=custom:(display)`)).then(({ body }) => { name = body.display; });
      loginAs(userFor('Nurse'), 'responses-back');
      cy.then(() => cy.visit(`/openmrs/spa/patient/${client.patient}/chart/patient-summary`));
      cy.then(() => cy.contains(name, LOGIN).should('be.visible'));
      // The address that the Logout button opens, in the same page.
      cy.intercept('DELETE', '**/ws/rest/v1/session').as('signOut');
      cy.window().then((page) => page.history.pushState({}, '', '/openmrs/spa/logout'));
      cy.wait('@signOut', { timeout: 30000 });
      cy.get('#username', LOGIN).should('be.visible');
      cy.location('pathname').should('contain', '/login');

      cy.go('back');
      // Time for the chart to open, if it could.
      cy.wait(5000);
      cy.get('#username', LOGIN).should('be.visible');
      cy.then(() => cy.get('body').should('not.contain.text', name));
      cy.request(`${REST}/session`).its('body.authenticated').should('eq', false);
    });
  });

  describe('FHIR DiagnosticReport (LE-678)', () => {
    const reports = {} as Record<Kind | 'mixed', string>;
    const READS: Record<string, Array<Kind | 'mixed'>> = {
      Nurse: ['consultation', 'triage', 'mixed'],
      Clinician: ['consultation', 'triage', 'mixed'],
      Midwife: ['triage'],
      'Lab Technician': ['triage'],
    };

    before(() => {
      const report = (name: Kind | 'mixed', kind: Kind, results: () => Array<string>) =>
        cy.then(() => asAdmin('GET', `${REST}/obs/${observations[kind]}?v=custom:(concept:(uuid))`)).then(({ body: saved }) =>
          admin().then((auth) => {
            cy.clearCookie('JSESSIONID');
            cy.request({
              method: 'POST', url: `${FHIR}/DiagnosticReport`, auth, failOnStatusCode: false,
              headers: { 'Content-Type': 'application/fhir+json', Accept: 'application/json' },
              body: JSON.stringify({
                resourceType: 'DiagnosticReport', status: 'final', issued: new Date(Date.now() - 20000).toISOString(),
                code: { coding: [{ code: saved.concept.uuid }] },
                subject: { reference: `Patient/${client.patient}`, type: 'Patient' },
                encounter: { reference: `Encounter/${encounters[kind]}`, type: 'Encounter' },
                result: results().map((uuid) => ({ reference: `Observation/${uuid}`, type: 'Observation' })),
              }),
            }).then(({ status, body }) => {
              const created = typeof body === 'string' ? JSON.parse(body) : body;
              expect(status, `report ${name}: ${JSON.stringify(created).slice(0, 400)}`).to.eq(201);
              reports[name] = created.id;
            });
          }));
      report('triage', 'triage', () => [observations.triage]);
      report('consultation', 'consultation', () => [observations.consultation]);
      report('mixed', 'triage', () => [observations.triage, observations.consultation]);
    });

    Object.entries(READS).forEach(([role, readable]) => {
      it(`${role}: the list, its total and each report`, () => {
        const user = userFor(role);
        const search = () => `${FHIR}/DiagnosticReport?patient=${client.patient}`;
        const expected = () => readable.map((name) => reports[name]).sort();
        cy.then(() => api(user, 'GET', search())).then(({ body }) => {
          const { total, entry } = body as Bundle;
          expect((entry ?? []).map(({ resource }) => resource?.id).sort(), 'the reports').to.deep.eq(expected());
          expect(total, 'the total').to.eq(readable.length);
        });
        cy.then(() => api(user, 'GET', `${search()}&_summary=count`)).its('body.total').should('eq', readable.length);
        cy.then(() => (Object.keys(reports) as Array<Kind | 'mixed'>).forEach((name) => {
          api(user, 'GET', `${FHIR}/DiagnosticReport/${reports[name]}`, undefined, false).then(({ status, body }) => {
            if (readable.includes(name)) {
              expect(status, name).to.eq(200);
              expect(body.id).to.eq(reports[name]);
            } else {
              expect(status, name).to.be.oneOf([401, 403, 404]);
            }
          });
        }));
      });
    });
  });
});
