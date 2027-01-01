import { byName, type Context, now, patientWithVisit, voidPatient } from '../support/clinical-api';
import { recordFailedCalls } from '../support/landing';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * The pages that list work over all clients, as the roles that use them (LE-699). A search over records names one client, and
 * these pages keep their lists: the laboratory for the Lab Technician, the prescriptions for the Pharmacist, the queues
 * and the active visits for the Nurse. What the server refuses over REST and FHIR is in RecordTotals.cy.ts.
 */

const WAIT = { timeout: 60000 };
const run = `${Date.now()}`;
const password = runPassword('Lists');
const userFor = (role: string): Auth => ({ username: `e2e-lists-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const family = `Worklist${Cypress._.sampleSize('abcdefghijklmnopqrstuvwxyz'.split(''), 8).join('')}`;

describe('Work lists over all clients', () => {
  let client: Context;
  before(() => {
    ['Clinician', 'Lab Technician', 'Pharmacist', 'Nurse'].forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1992-09-14').then((created) => { client = created; });
    // A name that no other client has.
    cy.then(() => asAdmin('GET', `${REST}/person/${client.patient}?v=custom:(preferredName:(uuid))`)).then(({ body }) =>
      asAdmin('POST', `${REST}/person/${client.patient}/name/${body.preferredName.uuid}`, { familyName: family }));
    makeProvider(userFor('Clinician')).then((orderer) =>
      asAdmin('GET', `${REST}/encountertype?v=custom:(uuid,name)&limit=100`).then(({ body: types }) =>
        asAdmin('GET', `${REST}/caresetting?v=custom:(uuid,name)`).then(({ body: settings }) => {
          const order = (details: Record<string, unknown>) =>
            api(userFor('Clinician'), 'POST', `${REST}/encounter`, {
              patient: client.patient, visit: client.visit, location: client.location, encounterType: byName(types.results, 'Order'),
              encounterDatetime: now(-20),
              orders: [{ patient: client.patient, careSetting: byName(settings.results, 'Outpatient'), orderer, action: 'NEW', urgency: 'ROUTINE', ...details }],
            }, false).then(({ status, body }) => expect(status, JSON.stringify(body?.error?.message ?? '')).to.eq(201));
          asAdmin('GET', `${REST}/concept?references=CIEL:21&v=custom:(uuid)`).then(({ body }) => order({ type: 'testorder', concept: body.results[0].uuid }));
          asAdmin('GET', `${REST}/orderentryconfig`).then(({ body: config }) =>
            asAdmin('GET', `${REST}/drug?q=amoxicillin&v=custom:(uuid,concept:(uuid))&limit=1`).then(({ body: drugs }) => order({
              type: 'drugorder', concept: drugs.results[0].concept.uuid, drug: drugs.results[0].uuid, dosingType: 'org.openmrs.SimpleDosingInstructions',
              dose: 1, doseUnits: config.drugDosingUnits[0].uuid, route: config.drugRoutes[0].uuid, frequency: config.orderFrequencies[0].uuid,
              quantity: 10, quantityUnits: config.drugDispensingUnits[0].uuid, numRefills: 0,
            })));
        })));
  });
  after(() => voidPatient(client?.patient));

  const open = (role: string, page: string) => {
    loginAs(userFor(role), `work-lists-${role}`);
    const failed = recordFailedCalls();
    cy.visit(`/openmrs/spa/${page}`);
    return failed;
  };
  const nothingRefused = (failed: Array<string>) => {
    cy.wait(3000);
    cy.then(() => expect(failed.filter((call) => / (401|403|5\d\d): /.test(call)), 'requests of the page that the server refused').to.deep.eq([]));
  };
  const named = new RegExp(family, 'i');

  it('the Lab Technician finds the ordered test in the laboratory', () => {
    const failed = open('Lab Technician', 'home/laboratory');
    cy.contains(/tests ordered/i, WAIT).should('exist');
    cy.contains('td', named, WAIT).should('exist');
    nothingRefused(failed);
  });

  it('the Pharmacist finds the prescription among the active ones', () => {
    const failed = open('Pharmacist', 'dispensing');
    cy.contains('[role="tab"]', /active prescriptions/i, WAIT).click();
    cy.contains('td', named, WAIT).should('exist');
    nothingRefused(failed);
  });

  it('the Nurse opens the queues, and reads the list of active visits', () => {
    const failed = open('Nurse', 'home/service-queues');
    cy.contains(/patients currently in queue/i, WAIT).should('be.visible');
    nothingRefused(failed);
    cy.then(() => api(userFor('Nurse'), 'GET', `${REST}/visit?includeInactive=false&totalCount=true&limit=100&v=custom:(uuid,patient:(uuid))`)).then(({ body }) =>
      expect(body.results.map(({ uuid }: { uuid: string }) => uuid), 'the list of the active visits').to.include(client.visit));
  });
});
