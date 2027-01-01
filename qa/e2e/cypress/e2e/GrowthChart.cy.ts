import { type Context, day, formSchema, type FormSchema, obs, patientWithVisit, voidPatient } from '../support/clinical-api';
import { asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * The growth chart on the Vitals & Biometrics page, against the running server (LE-665). The measurements and scores are the
 * examples in the README of WHO's `anthro` package, at 1,000 days of age. The rules are in the unit tests of the chart extension.
 */

const DAY = 86400;
const AGE = 1000;
const nurse: Auth = { username: `e2e-growth-nurse-${Date.now()}`, password: runPassword('Growth') };

describe('Growth chart of a child under 5', () => {
  let child: Context;
  let triage: FormSchema;
  before(() => {
    createUser(nurse, ['Nurse']);
    formSchema('Triage Form').then((schema) => { triage = schema; });
  });
  afterEach(() => voidPatient(child?.patient));

  const measured = (daysAgo: number, weight: number, height: number) =>
    cy.then(() => asAdmin('POST', `${REST}/encounter`, {
      patient: child.patient, visit: child.visit, location: child.location, encounterType: triage.encounterType, form: triage.uuid,
      encounterDatetime: `${day(-daysAgo)}T10:00:00.000+0000`, obs: [obs(triage, 'weight', weight), obs(triage, 'height', height)],
    })).its('status').should('eq', 201);
  const born = (gender: 'M' | 'F', daysAgo: number) =>
    patientWithVisit(gender, day(-daysAgo), 10 * DAY).then((created) => { child = created; });
  const open = () => {
    loginAs(nurse, `growth-${Cypress.currentTest.title}`);
    cy.then(() => cy.visit(`/openmrs/spa/patient/${child.patient}/chart/vitals-and-biometrics`));
  };
  const tab = (name: string) => cy.contains('button[role="tab"]', name, { timeout: 60000 }).scrollIntoView().click();
  const tableView = () => cy.get('[role="tablist"][aria-label="Growth indicators"]').closest('[class*="widget"]')
    .find('.cds--content-switcher button').eq(1).click();
  const rows = (indicator: string) => {
    tab(indicator);
    return cy.get(`table[aria-label="${indicator}"] tbody tr`, { timeout: 15000 });
  };

  ([
    { sex: 'F', weight: 15, height: 80, scores: { 'Weight-for-age': '+0.95', 'Length/height-for-age': '−3.50', 'Weight-for-length/height': '+4.13' } },
    { sex: 'M', weight: 15, height: 100, scores: { 'Weight-for-age': '+0.69', 'Length/height-for-age': '+1.70', 'Weight-for-length/height': '−0.29' } },
  ] as const).forEach(({ sex, weight, height, scores }) => {
    it(`gives the published WHO scores (${sex}), and does not draw an impossible weight`, () => {
      born(sex, AGE + 5);
      measured(5, weight, height);
      measured(3, 90, height);
      open();
      tab('Weight-for-age');
      cy.contains('WHO Child Growth Standards (2006), by sex.').should('exist');
      cy.contains('Measurements not drawn: 1. See the table view.').should('exist');
      cy.contains('The chart shows recorded measurements. It does not assess the child.').should('exist');

      tableView();
      Object.entries(scores).forEach(([indicator, score]) => {
        // The newest first: the impossible weight, then the example.
        rows(indicator).should(($rows) => {
          expect($rows.length, indicator).to.eq(2);
          const text = $rows.eq(1).text();
          expect(text, `${indicator}: the example`).to.contain(score).and.contain('32 months');
          if (indicator !== 'Length/height-for-age') expect($rows.eq(0).text(), `${indicator}: 90 kg`).to.contain('Check this value');
        });
      });
      tab('Head circumference-for-age');
      cy.contains('No head circumference recorded.').should('exist');
    });
  });

  it('explains an estimated birth date and a missing sex, and gives no score by age', () => {
    const person = (change: Record<string, unknown>) => cy.then(() => asAdmin('POST', `${REST}/person/${child.patient}`, change)).its('status').should('eq', 200);
    born('F', AGE + 5);
    measured(5, 15, 80);
    person({ birthdate: day(-AGE - 5), birthdateEstimated: true });
    open();
    cy.contains('The date of birth is an estimate', { timeout: 60000 }).should('exist');
    tableView();
    rows('Weight-for-age').should(($rows) => expect($rows.text()).to.contain('No z-score: date of birth is an estimate').and.contain('15'));

    person({ birthdate: day(-AGE - 5), birthdateEstimated: false, gender: 'U' });
    open();
    cy.contains('Sex is not recorded as male or female', { timeout: 60000 }).should('exist');
    tableView();
    rows('Weight-for-age').should(($rows) => expect($rows.text()).to.contain('No z-score: sex not recorded').and.contain('15'));
  });

  it('is not shown for a child of 5', () => {
    born('M', 1830);
    measured(1, 18, 109);
    open();
    cy.contains(/biometrics/i, { timeout: 60000 }).should('exist');
    cy.contains(/\b109\b/, { timeout: 60000 }).should('exist');
    cy.contains('Growth chart').should('not.exist');
  });
});
