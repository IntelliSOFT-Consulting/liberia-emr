import { byName, type Context, formSchema, type FormSchema, now, obs, patientWithVisit, savedObs, valueOf, voidPatient } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * A Nurse opens a Triage form that they saved, changes an answer in the browser and saves it (LE-708). The form
 * engine needs to know who recorded the visit, and the recorder of the first save stays on record.
 */

const nurse: Auth = { username: `e2e-corrects-nurse-${Date.now()}`, password: runPassword('Corrects') };
const colleague: Auth = { username: `e2e-corrects-colleague-${Date.now()}`, password: nurse.password };
const VITALS = { temp: 37, hr: 78, rr: 18, sbp: 120, dbp: 80, spo2: 98, height: 170, weight: 70, pain_score: 1 };
const PANEL = '[role="tabpanel"]:not([hidden])';

describe('A Nurse corrects a saved Triage form', () => {
  let client: Context;
  let schema: FormSchema;
  let role: string;
  const providers: Record<string, string> = {};

  before(() => {
    [nurse, colleague].forEach((user) => {
      createUser(user, ['Nurse']);
      makeProvider(user).then((uuid) => { providers[user.username] = uuid; });
    });
    formSchema('Triage Form').then((loaded) => { schema = loaded; });
    asAdmin('GET', `${REST}/encounterrole?v=custom:(uuid,name)`).then(({ body }) => { role = byName(body.results, 'Clinician'); });
  });
  beforeEach(() => { patientWithVisit('F', '1990-04-12').then((created) => { client = created; }); });
  afterEach(() => voidPatient(client?.patient));

  /** Saves it over REST, as the form engine does for a new visit. */
  const save = (user: Auth): Cypress.Chainable<string> =>
    cy.then(() => api(user, 'POST', `${REST}/encounter`, {
      patient: client.patient, visit: client.visit, location: client.location, encounterType: schema.encounterType, form: schema.uuid,
      encounterDatetime: now(-30), encounterProviders: [{ provider: providers[user.username], encounterRole: role }],
      obs: Object.entries(VITALS).map(([id, value]) => obs(schema, id, value)),
    })).then(({ body }) => body.uuid as string);

  const correctPain = (encounter: string, value: number) => {
    loginAs(nurse, `corrects-${Cypress.currentTest.title}`);
    cy.visit(`/openmrs/spa/patient/${client.patient}/chart/visits`);
    cy.contains('button[role="tab"]', /all encounters/i, { timeout: 60000 }).click({ timeout: 30000 });
    cy.get(`${PANEL} tbody .cds--table-expand__button`, { timeout: 30000 }).should('have.length', 1).click();
    cy.contains(`${PANEL} button`, /edit this encounter/i, { timeout: 15000 }).click();
    cy.get('#pain_score', { timeout: 60000 }).should('have.value', String(VITALS.pain_score));
    cy.get('#pain_score').type(`{selectall}${value}`).should('have.value', String(value)).blur();
    cy.intercept('POST', `**/ws/rest/v1/encounter/${encounter}**`).as('update');
    cy.contains('button', /^Save$/, { timeout: 20000 }).click();
    cy.wait('@update', { timeout: 30000 }).then(({ response }) =>
      expect(response?.statusCode, JSON.stringify(response?.body?.error?.message ?? '')).to.eq(200));
  };

  const holds = (encounter: string, pain: number, recorders: Array<string>) => {
    savedObs(encounter).then((rows) => {
      const saved = rows.filter(({ formFieldPath }) => formFieldPath === 'rfe-forms-pain_score');
      expect(saved.map((row) => Number(valueOf(row))), 'the pain score').to.deep.eq([pain]);
    });
    asAdmin('GET', `${REST}/encounter/${encounter}?v=custom:(encounterProviders:(provider:(uuid)))`).then(({ body }) =>
      expect(body.encounterProviders.map((row: { provider: { uuid: string } }) => row.provider.uuid), 'who recorded it')
        .to.have.members(recorders));
  };

  it('keeps the first recorder, adds the one who corrects, and does not open the list of providers', () => {
    save(colleague).then((encounter) => {
      correctPain(encounter, 2);
      cy.then(() => holds(encounter, 2, [providers[colleague.username], providers[nurse.username]]));
    });
    api(nurse, 'GET', `${REST}/provider?q=e2e`, undefined, false).its('status').should('eq', 403);
  });

  it('opens and corrects their own', () => {
    save(nurse).then((encounter) => {
      correctPain(encounter, 3);
      cy.then(() => holds(encounter, 3, [providers[nurse.username]]));
    });
  });
});
