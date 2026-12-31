import { toDateParts } from './faker';

/** Opening, filling and saving a form in the patient chart, for specs whose patient was made over REST. */

const WAIT = 60000;
const OPTION = '[role="option"], .cds--list-box__menu-item';

const exactly = (text: string) => new RegExp(`^\\s*${text.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}\\s*$`);

/** Opens the chart and then the form from the Clinical forms list. The caller has signed in. */
export const openForm = (patient: string, name: string) => {
  cy.visit(`/openmrs/spa/patient/${patient}/chart/patient-summary`);
  cy.get('[data-extension-slot-name="patient-chart-summary-dashboard-slot"]', { timeout: WAIT }).should('be.visible');
  cy.get('button[aria-label="Clinical forms"]', { timeout: WAIT }).should('be.visible').click();
  cy.contains('a.cds--link', exactly(name), { timeout: WAIT }).scrollIntoView().click();
};

export const field = (id: string) => cy.get(`#${id}`, { timeout: WAIT }).scrollIntoView();

export const typeNumber = (id: string, value: number) =>
  field(id).should('be.enabled').type(`{selectall}${value}`).should('have.value', String(value)).blur();

export const pick = (id: string, label: string) => {
  field(id).find('button[role="combobox"]').click();
  cy.get(`#${id}`).contains(OPTION, exactly(label), { timeout: 15000 }).click();
  cy.get(`#${id}`).should('contain.text', label);
};

export const pickDate = (id: string, date: Date) =>
  field(id).within(() => {
    Object.entries(toDateParts(date)).forEach(([part, value]) => {
      cy.get(`[data-type="${part}"]`, { timeout: 15000 }).click().type(value);
    });
  });

export const choose = (id: string, label: string) =>
  cy.get(`input[id="${id}-${label}"]`, { timeout: WAIT }).scrollIntoView().check({ force: true }).should('be.checked');

const pressSave = () => cy.contains('button', /^Save$/, { timeout: 20000 }).should('be.enabled').click();

/** Saves; yields the uuid of the encounter the server stored. A failure names the messages on the form. */
export const saveForm = (): Cypress.Chainable<string> => {
  cy.intercept('POST', '**/ws/rest/v1/encounter**').as('saveChartForm');
  pressSave();
  cy.get('body', { timeout: 30000 }).should(($body) => {
    const messages = [...$body.find('.cds--form-requirement, [class*="errorMessage"], [class*="notification--error"]')]
      .map((element) => element.textContent?.trim()).filter(Boolean);
    const open = $body.find('button').filter((_, element) => element.textContent?.trim() === 'Save').length;
    expect(open, `the form closes; it shows: ${messages.join(' | ')}`).to.eq(0);
  });
  return cy.wait('@saveChartForm', { timeout: 30000 }).then(({ response }) => {
    expect(response?.statusCode, JSON.stringify(response?.body?.error?.message ?? '')).to.be.oneOf([200, 201]);
    return response!.body.uuid as string;
  });
};

/** Presses Save and expects this message, the form still open, and nothing sent. */
export const refusedWith = (message: string) => {
  cy.intercept('POST', '**/ws/rest/v1/encounter**').as('mustNotSave');
  pressSave();
  cy.contains(message, { timeout: 20000 }).should('exist');
  cy.contains('button', /^Save$/).should('exist');
  cy.get('@mustNotSave.all').should('have.length', 0);
};
