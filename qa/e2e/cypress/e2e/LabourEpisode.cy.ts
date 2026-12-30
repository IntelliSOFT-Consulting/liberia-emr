import { answer, type Context, formSchema, type FormSchema, obs, patientWithVisit, saveAs, voidPatient } from '../support/clinical-api';
import { loginWithSession } from '../support/session';
import { admin } from '../support/users';
import LabourDeliveryFormPage from '../pages/labourDeliveryForm';
import PartographPage from '../pages/partograph';

/**
 * LE-345: the partograph read any form whose name starts with "3." as the Third Stage, so a visit on
 * "3. Family Planning" ended the labour and emptied the chart. The record is stored over REST; the
 * dashboard is read in the browser.
 */
describe('A labour episode and a Family Planning visit', () => {
  let context: Context;
  const partograph = new PartographPage();
  after(() => voidPatient(context?.patient));

  it('keeps monitoring open after a Family Planning visit in the same episode', () => {
    let admission: FormSchema;
    let planning: FormSchema;
    patientWithVisit('F', '1998-05-05').then((created) => { context = created; });
    formSchema(LabourDeliveryFormPage.formName).then((schema) => { admission = schema; });
    formSchema('3. Family Planning').then((schema) => { planning = schema; });

    cy.then(() => admin()).then((auth) =>
      saveAs(auth, admission, context, [
        obs(admission, 'gravida', 2),
        obs(admission, 'parity', 1),
        obs(admission, 'delivery_method', answer(admission, 'delivery_method', 'Spontaneous vaginal delivery (SVD)')),
      ]),
    ).then(({ status, body }) => {
      expect(status, 'admission').to.eq(201);
      partograph.seedAdmissionDilation(body.uuid, context.patient, 4);
    });

    loginWithSession();
    cy.then(() => cy.visit(`/openmrs/spa/patient/${context.patient}/chart/patient-summary`));
    partograph.openDashboard();
    partograph.verifyActiveMonitoring(4);

    cy.then(() => admin()).then((auth) =>
      saveAs(auth, planning, context, [
        obs(planning, 'familyPlanningClientType', answer(planning, 'familyPlanningClientType', 'New Family Planning Client')),
        obs(planning, 'counsellingDone', answer(planning, 'counsellingDone', 'No')),
      ]),
    ).its('status').should('eq', 201);

    loginWithSession();
    cy.then(() => cy.visit(`/openmrs/spa/patient/${context.patient}/chart/patient-summary`));
    partograph.openDashboard();
    partograph.verifyActiveMonitoring(4);
  });
});
