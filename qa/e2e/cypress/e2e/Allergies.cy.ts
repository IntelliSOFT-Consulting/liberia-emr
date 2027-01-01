import { type Context, patientWithVisit, voidPatient } from '../support/clinical-api';
import { recordFailedCalls } from '../support/landing';
import { api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * The Allergies page of the chart, as the roles that use it (LE-690, LE-697): the lists of the form are filled, an allergy is
 * added, corrected and removed, and the roles that only read it see it. What the server holds is read back. The REST rules of
 * every role are in RoleWorkflows.cy.ts.
 */

const WAIT = { timeout: 60000 };
const run = `${Date.now()}`;
const password = runPassword('Allergy');
const userFor = (role: string): Auth => ({ username: `e2e-allergy-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const WRITERS = ['Nurse', 'Clinician', 'Midwife', 'Physician Assistant'];
const READERS = ['Pharmacist', 'Facility in-charge'];

type Stored = { uuid: string; display: string; voided: boolean; severity?: { display: string }; reactions: Array<{ reaction: { display: string } }> };

describe('Allergies in the chart', () => {
  let client: Context;
  before(() => [...WRITERS, ...READERS, 'Registrar'].forEach((role) => createUser(userFor(role), [role])));
  beforeEach(() => patientWithVisit('F', '1987-03-09').then((created) => { client = created; }));
  afterEach(() => voidPatient(client?.patient));

  const open = (role: string) => {
    loginAs(userFor(role), `allergies-${role}`);
    cy.then(() => cy.visit(`/openmrs/spa/patient/${client.patient}/chart/allergies`));
  };
  const table = () => cy.get('table[aria-label="allergies summary"]', WAIT);
  const saveAnswered = (title: string) => {
    cy.contains('button', 'Save and close').should('be.enabled').click();
    cy.wait('@save', { timeout: 30000 }).then(({ response }) =>
      expect(response?.statusCode, JSON.stringify(response?.body?.error?.message ?? '')).to.be.oneOf([200, 201]));
    cy.contains(title, { timeout: 30000 }).should('exist');
  };
  const stored = () => asAdmin('GET', `${REST}/patient/${client.patient}/allergy?v=full`).then(({ status, body }) =>
    (status === 204 ? [] : body.results) as Array<Stored>);

  WRITERS.forEach((role) => {
    it(`the ${role} adds an allergy from the lists, corrects its severity and removes it`, () => {
      let allergen = '';
      cy.intercept('POST', /\/ws\/rest\/v1\/patient\/[^/]+\/allergy(\/|\?|$)/).as('save');
      open(role);
      // Not "Add to list" in the closed menu of the client.
      cy.contains('button:visible', /^\s*(Add|Record allergy intolerances)\s*$/, WAIT).click();

      // A medicine from the list, and a reaction.
      cy.get('#allergen', WAIT).click().type('penicillin');
      cy.get('[role="option"]', { timeout: 15000 }).contains(/penicillin/i).then(($option) => {
        allergen = $option.text().trim();
        cy.wrap($option).click();
      });
      cy.contains('label', /^\s*Rash\s*$/i).scrollIntoView().click();
      cy.contains('label', /^\s*Hives\s*$/i).should('exist');
      cy.contains('label', /^\s*Moderate\s*$/).scrollIntoView().click();
      saveAnswered('Allergy saved');
      table().should(($table) => expect($table.text()).to.contain(allergen).and.match(/rash/i));
      cy.then(stored).then((rows) => {
        expect(rows).to.have.length(1);
        expect(rows[0].display).to.eq(allergen);
        expect(rows[0].severity?.display).to.match(/moderate/i);
        expect(rows[0].reactions.map(({ reaction }) => reaction.display.toLowerCase())).to.deep.eq(['rash']);
      });

      open(role);
      const menu = (item: string) => {
        table().find('.cds--overflow-menu', { timeout: 15000 }).first().click();
        cy.get(`#${item}`, { timeout: 15000 }).click();
      };
      menu('editAllergy');
      cy.contains('label', /^\s*Severe\s*$/, WAIT).scrollIntoView().click();
      saveAnswered('Allergy updated');
      cy.then(stored).then((rows) => {
        expect(rows).to.have.length(1);
        expect(rows[0].severity?.display).to.match(/severe/i);
        expect(rows[0].reactions, 'the reaction stays').to.have.length(1);
      });

      open(role);
      menu('deleteAllergy');
      cy.contains('Are you sure you want to delete this allergy?', { timeout: 15000 }).should('be.visible');
      // A screen reader hears "danger" before the label, so the text of the button does not start with it.
      cy.get('.omrs-modals-container').find('button.cds--btn--danger').should('be.visible').and('contain.text', 'Delete').click();
      cy.contains('Allergy deleted', { timeout: 30000 }).should('exist');
      cy.then(stored).then((rows) => expect(rows.filter(({ voided }) => !voided), 'none left').to.have.length(0));
    });
  });

  it('the Pharmacist and the Facility in-charge see an allergy and cannot save one, and the Registrar has no Allergies page', () => {
    const url = () => `${REST}/patient/${client.patient}/allergy`;
    asAdmin('GET', `${REST}/concept/${'162552'}${'A'.repeat(30)}?v=full`).then(({ body }) => {
      const penicillin = body.setMembers.find(({ display }: { display: string }) => /penicillin/i.test(display));
      expect(penicillin, 'a penicillin in the medicines list').to.exist;
      api(userFor('Nurse'), 'POST', url(), { allergen: { allergenType: 'DRUG', codedAllergen: { uuid: penicillin.uuid } } }).its('status').should('eq', 201);
      READERS.forEach((role) => {
        open(role);
        table().should('contain.text', penicillin.display);
        api(userFor(role), 'POST', url(), { allergen: { allergenType: 'DRUG', codedAllergen: { uuid: penicillin.uuid } } }, false)
          .its('status').should('eq', 403);
      });
    });

    loginAs(userFor('Registrar'), 'allergies-Registrar');
    const failed = recordFailedCalls();
    cy.then(() => cy.visit(`/openmrs/spa/patient/${client.patient}/chart/patient-summary`));
    cy.get('[data-extension-slot-name="patient-chart-dashboard-slot"] a', WAIT).should('have.length.greaterThan', 0);
    cy.wait(5000);
    cy.get('a[href$="/chart/allergies"]').should('not.exist');
    cy.then(() => expect(failed.filter((call) => /allerg/i.test(call)), 'no refused request for allergies').to.deep.eq([]));
  });
});
