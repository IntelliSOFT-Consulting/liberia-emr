import { answer, type Context, formSchema, type FormSchema, now, obs, type ObsPayload, patientWithVisit, voidPatient } from '../support/clinical-api';
import { loginWithSession } from '../support/session';
import { REST } from '../support/users';
import LabourDeliveryFormPage from '../pages/labourDeliveryForm';
import PartographPage from '../pages/partograph';

/**
 * LE-659: once a dilatation has crossed the alert or action line, an entry without a dilatation must not
 * turn the warning into "Labour Progress Normal". The entries are stored over REST with the times a labour
 * has; the open dashboard, which reads them again every few seconds, is what is checked.
 */

const SLOT = '[data-extension-slot-name="patient-chart-partograph-dashboard-slot"]';
const MINUTE = 60;
const NORMAL = 'Labour Progress Normal';

describe('A crossed line on the partograph stays until a new reading (LE-659)', () => {
  let context: Context;
  let admission: FormSchema;
  let partograph: FormSchema;
  let thirdStage: FormSchema;
  before(() => {
    formSchema(LabourDeliveryFormPage.formName).then((schema) => { admission = schema; });
    formSchema('2. Partograph').then((schema) => { partograph = schema; });
    formSchema('3. Third Stage of Labor and Delivery').then((schema) => { thirdStage = schema; });
  });
  afterEach(() => voidPatient(context?.patient));

  /** As the signed-in user, so that the open page keeps its session. */
  const store = (schema: FormSchema, minutesAgo: number, observations: Array<ObsPayload>) =>
    cy.then(() => cy.request('POST', `${REST}/encounter`, {
      patient: context.patient, visit: context.visit, location: context.location, encounterType: schema.encounterType,
      form: schema.uuid, encounterDatetime: now(-minutesAgo * MINUTE), obs: observations,
    })).its('status').should('eq', 201);
  const rows = (count: number) => cy.get(`${SLOT} tbody tr`, { timeout: 60000 }).should('have.length', count);

  // Admission at 4 cm, 6 hours ago. 50 minutes ago the alert line is at 9.2 cm and the action line at 5.2 cm.
  [
    { line: 'alert', reading: 6, title: 'Labour Progress Requires Review' },
    { line: 'action', reading: 5, title: 'Action Line Reached' },
  ].forEach(({ line, reading, title }) => {
    it(`keeps the ${line} line warning after a fetal heart rate alone, and clears it with a new reading and with delivery`, () => {
      patientWithVisit('F', '1996-04-04', 7 * 60 * MINUTE).then((created) => { context = created; });
      loginWithSession();
      cy.then(() => store(admission, 360, [
        obs(admission, 'gravida', 1),
        obs(admission, 'parity', 0),
        obs(partograph, 'cervical_dilatation', 4),
      ]));
      cy.then(() => store(partograph, 50, [obs(partograph, 'cervical_dilatation', reading)]));

      cy.then(() => cy.visit(`/openmrs/spa/patient/${context.patient}/chart/patient-summary`));
      new PartographPage().openDashboard();
      rows(2);
      cy.contains(title, { timeout: 30000 }).should('be.visible');

      cy.then(() => store(partograph, 20, [obs(partograph, 'fetal_heart_rate', 140)]));
      rows(3);
      cy.wait(4000);
      cy.contains(title).should('be.visible');
      cy.contains(`Last dilatation reading: ${reading} cm`).should('be.visible');
      cy.contains(NORMAL).should('not.exist');
      cy.contains('Partograph Update Due').should('not.exist');

      cy.then(() => store(partograph, 5, [obs(partograph, 'cervical_dilatation', 10)]));
      rows(4);
      cy.contains(NORMAL, { timeout: 30000 }).should('be.visible');
      cy.contains(title).should('not.exist');

      cy.then(() => store(thirdStage, 2, [obs(thirdStage, 'active_management', answer(thirdStage, 'active_management', 'No'))]));
      cy.contains('Labour Concluded', { timeout: 30000 }).should('be.visible');
      cy.contains(NORMAL).should('not.exist');
    });
  });
});
