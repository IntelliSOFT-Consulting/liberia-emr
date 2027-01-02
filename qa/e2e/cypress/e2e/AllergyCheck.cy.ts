import { byName, type Context, now, patientWithVisit, voidPatient } from '../support/clinical-api';
import { loadLocalEsms } from '../support/local-esm';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * A medicine and the recorded allergies (LE-721): modules/liberiaemr's AllergyCheck and the extensions of
 * esm-liberia-patient-chart-extension in the order basket, the prescription form and the medication chart.
 *
 * A synthetic client has an amoxicillin prescription, and then a penicillin allergy. Amoxicillin is listed in that group.
 */
const run = `${Date.now()}`;
const password = runPassword('Allergy');
const userFor = (role: string): Auth => ({ username: `e2e-allergy-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const prescriber = userFor('Physician Assistant');
const REASON = 'e2e: took it last year without a reaction';
const PENICILLINS = '162297'.padEnd(36, 'A');

describe('Allergy check', () => {
  const meta: Record<string, string> = {};
  let client: Context;
  let first: string;
  let prescription: (part?: Record<string, unknown>) => Record<string, unknown>;

  const encounterWith = (order: Record<string, unknown>) =>
    api(prescriber, 'POST', `${REST}/encounter`, {
      patient: client.patient, visit: client.visit, location: client.location, encounterType: meta.Order, encounterDatetime: now(-60), orders: [order],
    }, false);
  const check = (role: string, order: string) =>
    api(userFor(role), 'GET', `${REST}/liberiaemr/allergycheck/${client.patient}?order=${order}`).then(({ body }) => body.prescriptions[order]);

  before(() => {
    ['Physician Assistant', 'Pharmacist', 'Nurse', 'Registrar'].forEach((role) => createUser(userFor(role), [role]));
    makeProvider(prescriber).then((uuid) => { meta.prescriber = uuid; });
    patientWithVisit('F', '1990-03-14').then((context) => { client = context; });
    asAdmin('GET', `${REST}/encountertype?v=custom:(uuid,name)&limit=100`).then(({ body }) => { meta.Order = byName(body.results, 'Order'); });
    asAdmin('GET', `${REST}/caresetting?v=custom:(uuid,name)`).then(({ body }) => { meta.outpatient = byName(body.results, 'Outpatient'); });
    asAdmin('GET', `${REST}/orderentryconfig`).then(({ body: config }) => {
      asAdmin('GET', `${REST}/drug?q=amoxicillin&v=custom:(uuid,name,concept:(uuid))&limit=50`).then(({ body: drugs }) => {
        const drug = drugs.results.find(({ name }: { name: string }) => name === 'Amoxicillin 250mg capsule');
        expect(drug, 'the formulary item').to.exist;
        meta.drug = drug.uuid;
        prescription = (part = {}) => ({
          type: 'drugorder', patient: client.patient, careSetting: meta.outpatient, orderer: meta.prescriber, action: 'NEW', urgency: 'ROUTINE',
          concept: drug.concept.uuid, drug: drug.uuid, dosingType: 'org.openmrs.SimpleDosingInstructions',
          dose: 1, doseUnits: config.drugDosingUnits[0].uuid, route: config.drugRoutes[0].uuid, frequency: config.orderFrequencies[0].uuid,
          quantity: 10, quantityUnits: config.drugDispensingUnits[0].uuid, numRefills: 0, ...part,
        });
      });
    });
  });

  after(() => voidPatient(client?.patient));

  it('asks for a reason once the allergy is recorded, and shows the allergy on the earlier prescription', () => {
    encounterWith(prescription()).then(({ status, body }) => {
      expect(status, JSON.stringify(body)).to.eq(201);
      first = body.orders[0].uuid;
      asAdmin('POST', `${REST}/patient/${client.patient}/allergy`, {
        allergen: { allergenType: 'DRUG', codedAllergen: { uuid: PENICILLINS } },
      }).its('status').should('eq', 201);

      encounterWith(prescription({ action: 'REVISE', previousOrder: first })).then(({ status: refused, body: answer }) => {
        expect(refused).to.eq(400);
        expect(answer.error.message).to.contain('Amoxicillin 250mg capsule matches a recorded allergy').and.to.contain('same group');
      });
      ['Pharmacist', 'Nurse'].forEach((role) =>
        check(role, first).then((row) => {
          expect(row.warnings.map(({ by }: { by: string }) => by)).to.deep.eq(['GROUP']);
          expect(row.isNew, 'the prescriber did not see it').to.eq(true);
        }),
      );
      api(userFor('Registrar'), 'GET', `${REST}/liberiaemr/allergycheck/${client.patient}?order=${first}`, undefined, false).its('status').should('eq', 403);
    });
  });

  it('takes the reason on the page when a prescription is modified, and keeps it with the new one', () => {
    loginAs(prescriber, 'allergy-check');
    loadLocalEsms([{ module: '@liberiaemr/esm-liberia-patient-chart-extension', dir: 'esm-liberia-patient-chart-extension', needs: 'liberia-allergy-order-form' }]);
    cy.visit(`/openmrs/spa/patient/${client.patient}/chart/medications`);
    cy.contains('tr', 'moxicillin', { timeout: 60000 }).find('button[aria-haspopup="true"]').first().click();
    cy.contains('[role="menuitem"]', 'Modify').click();
    cy.get('[data-testid="allergy-warning"]', { timeout: 30000 }).should('contain', 'is in the same group');
    cy.get('#indication').clear().type('e2e');
    cy.contains('button', 'Save order').click();
    cy.get('[data-testid="allergy-basket"]', { timeout: 30000 }).should('contain', 'give a reason');
    // Without the reason the basket shows the words of the server.
    cy.contains('button', 'Sign and close').click();
    cy.contains('matches a recorded allergy', { timeout: 30000 }).should('be.visible');

    cy.get('[data-testid="allergy-basket"]').click();
    cy.get('#liberia-allergy-reason').type(REASON);
    cy.contains('button', 'Save order').click();
    cy.get('[data-testid="allergy-basket"]', { timeout: 30000 }).should('contain', REASON);
    cy.intercept('POST', '**/ws/rest/v1/encounter').as('signed');
    cy.contains('button', 'Sign and close').click();
    cy.wait('@signed').then(({ response }) => {
      expect(response?.statusCode).to.eq(201);
      const order = response?.body.orders[0].uuid as string;
      check('Pharmacist', order).then((row) => {
        expect(row.reason.text).to.eq(REASON);
        expect(row.isNew).to.eq(false);
      });
      // One reason is for one prescription, and stopping asks nothing.
      encounterWith(prescription({ action: 'REVISE', previousOrder: order })).its('status').should('eq', 400);
      encounterWith({ type: 'drugorder', action: 'DISCONTINUE', previousOrder: order, patient: client.patient, careSetting: meta.outpatient,
        orderer: meta.prescriber, concept: prescription().concept, drug: meta.drug }).its('status').should('eq', 201);
    });
  });
});
