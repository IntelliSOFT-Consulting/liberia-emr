import { field } from './chart-form';

/** Reopening a saved form, and days without a time, for specs that correct what was saved. */

/**
 * `openForm` watches every answer of the server until the test ends. When the page is left while a request is still
 * open, that watch fails the test. Call this once the form is open, in a test that leaves the page later.
 */
export const stopWatchingCalls = () => cy.intercept({ url: '**/openmrs/ws/**' }, (request) => { request.continue(); });

const PANEL = '[role="tabpanel"]:not([hidden])';
const MONTHS = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/**
 * Opens an encounter for editing from the chart's All encounters table, and waits for this field. The caller has
 * signed in. `date` (YYYY-MM-DD) says which one; without it the patient must have only one.
 */
export const reopenForm = (patient: string, firstField: string, date?: string) => {
  const [, month, dayOfMonth] = (date ?? '').split('-').map(Number);
  const shown = date ? new RegExp(`(^|\\D)0?${dayOfMonth}\\W+${MONTHS[month - 1]}`, 'i') : /./;
  cy.visit(`/openmrs/spa/patient/${patient}/chart/visits`);
  cy.contains('button[role="tab"]', /all encounters/i, { timeout: 60000 }).click();
  const rows = () => cy.get(PANEL, { timeout: 30000 }).find('tbody tr:has(.cds--table-expand__button)', { timeout: 30000 })
    .filter((_, row) => shown.test(row.textContent ?? ''));
  rows().should('have.length', 1);
  rows().find('.cds--table-expand__button').click();
  cy.contains(`${PANEL} button`, /edit this encounter/i, { timeout: 15000 }).click();
  return field(firstField);
};

/** Types a day (YYYY-MM-DD) part by part, whatever the time zone of the browser. */
export const pickDay = (id: string, iso: string) => {
  const [year, month, date] = iso.split('-');
  field(id);
  Object.entries({ day: date, month, year }).forEach(([part, value]) => {
    cy.get(`#${id} [data-type="${part}"]`, { timeout: 15000 }).click();
    cy.get(`#${id} [data-type="${part}"]`).type(value);
  });
};

/** Marks a choice that shows or hides other questions: the form then draws the choice again, so look for it afresh. */
export const mark = (id: string, label: string) => {
  const choice = `input[id="${id}-${label}"]`;
  cy.get(choice, { timeout: 60000 }).scrollIntoView();
  cy.get(choice).check({ force: true });
  cy.get(choice).should('be.checked');
};

/** The day that a date field shows is this one (YYYY-MM-DD). */
export const showsDay = (id: string, iso: string) =>
  field(id).should(($field) => {
    const part = (name: string) => $field.find(`[data-type="${name}"]`).text().trim().padStart(2, '0');
    expect(`${part('year')}-${part('month')}-${part('day')}`, `${id} shows`).to.eq(iso);
  });
