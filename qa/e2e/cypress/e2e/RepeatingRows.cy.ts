import {
  answer, type Context, day, formSchema, type FormSchema, now, obs, type ObsPayload, patientWithVisit,
  question, savedObs, type SavedObs, valueOf, voidPatient,
} from '../support/clinical-api';
import { loginWithSession } from '../support/session';
import { asAdmin, REST } from '../support/users';

/**
 * LE-650: in a form with repeating rows, a blank answer in one row must stay blank when the visit is
 * reopened, and a correction in one row must never reach another row's record. The visits are stored
 * over REST exactly as the form engine writes them (row 2 of a question has the path `<id>_1`), then
 * reopened and corrected in the browser, and what the server holds is read back.
 */

const THIRD_STAGE = '3. Third Stage of Labor and Delivery';
const IMMUNIZATION = 'Immunization';

/** Every unvoided observation by its field path, with its uuid, so a changed record can be named. */
const byPath = (rows: Array<SavedObs>) =>
  Object.fromEntries(rows.filter((row) => row.formFieldPath).map((row) => [row.formFieldPath!, row]));

const group = (schema: FormSchema, id: string, row: number, groupMembers: Array<ObsPayload>): ObsPayload => {
  const { value: _none, ...rest } = obs(schema, id, undefined, row);
  return { ...rest, groupMembers };
};

const store = (schema: FormSchema, context: Context, observations: Array<ObsPayload>) =>
  asAdmin('POST', `${REST}/encounter`, {
    patient: context.patient, visit: context.visit, location: context.location,
    encounterType: schema.encounterType, form: schema.uuid, encounterDatetime: now(-30), obs: observations,
  }).then(({ status, body }) => {
    expect(status).to.eq(201);
    return body.uuid as string;
  });

/** Opens the patient's only encounter for editing, from the chart's All encounters table. */
const reopen = (patient: string) => {
  loginWithSession();
  cy.visit(`/openmrs/spa/patient/${patient}/chart/visits`);
  // The tab moves down while the widgets above it load.
  cy.contains('button[role="tab"]', /all encounters/i, { timeout: 60000 }).click({ timeout: 30000 });
  // The row's own menu shows on hover only; the expanded row has the same Edit button.
  cy.get('[role="tabpanel"]:not([hidden])', { timeout: 30000 }).should(($panel) => {
    expect($panel.find('tbody .cds--table-expand__button').length, `an encounter row in: ${$panel.text().slice(0, 400)}`).to.be.greaterThan(0);
  });
  cy.get('[role="tabpanel"]:not([hidden]) tbody .cds--table-expand__button').first().click();
  cy.contains('[role="tabpanel"]:not([hidden]) button', /edit this encounter/i, { timeout: 15000 }).click();
};

/** Waits for a field of the reopened form; a failure names the fields and messages that are there. */
const field = (id: string) =>
  cy.get('body', { timeout: 60000 }).should(($body) => {
    const ids = [...$body.find('form [id]')].map((element) => element.id).filter((name) => !/^(downshift|carbon|floating|:)/.test(name));
    expect($body.find(`#${id}`).length, `#${id} among: ${ids.slice(0, 60).join(' ')}`).to.be.greaterThan(0);
  }).then(() => cy.get(`#${id}`));

const save = (encounter: string) => {
  cy.intercept('POST', `**/ws/rest/v1/encounter/${encounter}**`).as('update');
  cy.contains('button', /^Save$/, { timeout: 20000 }).click();
  cy.get('body', { timeout: 30000 }).should(($body) => {
    const messages = [...$body.find('.cds--form-requirement, [class*="errorLabel"], [class*="notification"]')]
      .map((element) => element.textContent?.trim()).filter(Boolean);
    expect($body.find('button').filter((_, element) => element.textContent?.trim() === 'Save').length, `the form closes; it shows: ${messages.join(' | ')}`).to.eq(0);
  });
  cy.wait('@update', { timeout: 30000 }).its('response.statusCode').should('eq', 200);
};

describe('Repeating rows keep their own answers (LE-650)', () => {
  let context: Context;
  afterEach(() => voidPatient(context?.patient));

  it('twins: a blank length stays blank on reopening, and correcting it leaves the other baby alone', () => {
    let schema: FormSchema;
    let encounter: string;
    let before: Record<string, SavedObs>;
    patientWithVisit('F', '1994-02-03').then((created) => { context = created; });
    formSchema(THIRD_STAGE).then((loaded) => { schema = loaded; });

    cy.then(() => {
      const pick = (id: string, label: string) => answer(schema, id, label);
      const baby = (row: number, sex: string, weight: number, length?: number) =>
        group(schema, 'baby', row, [
          obs(schema, 'birth_outcome', pick('birth_outcome', 'Live birth'), row),
          obs(schema, 'time_at_which_baby_delivered', '08:30', row),
          obs(schema, 'sex', pick('sex', sex), row),
          obs(schema, 'birth_weight', weight, row),
          ...(length === undefined ? [] : [obs(schema, 'length', length, row)]),
          obs(schema, 'baby_presentation', pick('baby_presentation', 'Vertex'), row),
          obs(schema, 'assessment_time', pick('assessment_time', '1 Minute'), row),
          ...['colour_appearance', 'heart_rate_pulse', 'muscle_tone_activity', 'reflex_irritability_grimace', 'respiration_breathing']
            .map((id) => obs(schema, id, 2, row)),
        ]);
      store(schema, context, [
        obs(schema, 'active_management', pick('active_management', 'No')),
        obs(schema, 'placenta_delivery_time', '08:50'),
        obs(schema, 'placenta_status', pick('placenta_status', 'Complete')),
        obs(schema, 'blood_loss_amount', question(schema, 'blood_loss_amount').questionOptions.answers![0].concept),
        baby(0, 'Male', 3),
        baby(1, 'Female', 2, 41),
      ]).then((uuid) => { encounter = uuid; });
    });
    cy.then(() => savedObs(encounter)).then((rows) => {
      before = byPath(rows);
      expect(before['rfe-forms-length'], 'baby 1 has no length').to.eq(undefined);
      expect(Number(valueOf(before['rfe-forms-length_1'])), 'baby 2 length').to.eq(41);
    });

    cy.then(() => reopen(context.patient));
    field('length_1').scrollIntoView().should('have.value', '41');
    cy.get('#length').should('have.value', '');
    cy.get('#birth_weight').should('have.value', '3');
    cy.get('#birth_weight_1').should('have.value', '2');

    cy.get('#length').scrollIntoView().type('{selectall}50').should('have.value', '50').blur();
    cy.get('#length_1').should('have.value', '41');
    cy.then(() => save(encounter));

    cy.then(() => savedObs(encounter)).then((rows) => {
      const lengths = rows.filter((row) => row.concept.uuid === question(schema, 'length').questionOptions.concept);
      expect(lengths.map((row) => Number(valueOf(row))).sort(), 'one length per baby').to.deep.eq([41, 50]);
      const second = lengths.find((row) => Number(valueOf(row)) === 41)!;
      expect(second.uuid, 'baby 2\'s record is the one first saved').to.eq(before['rfe-forms-length_1'].uuid);
    });
  });

  // LE-663: the second vaccine was often missing on reopening, and its checks were never made.
  it('Immunization: a blank route stays blank, and changing one vaccine leaves the other alone', () => {
    let schema: FormSchema;
    let encounter: string;
    let before: Record<string, SavedObs>;
    patientWithVisit('F', day(-3)).then((created) => { context = created; });
    formSchema(IMMUNIZATION).then((loaded) => { schema = loaded; });

    cy.then(() =>
      store(schema, context, [
        // Required up to the age of 18.
        obs(schema, 'parent_caregiver', 'Test caregiver'),
        obs(schema, 'caregiver_phone_number', '0770000000'),
        group(schema, 'vaccine_administration', 0, [obs(schema, 'vaccine_name', answer(schema, 'vaccine_name', 'BCG')), obs(schema, 'return_date', day(20))]),
        group(schema, 'vaccine_administration', 1, [
          obs(schema, 'vaccine_name', answer(schema, 'vaccine_name', 'OPV0'), 1),
          obs(schema, 'route', answer(schema, 'route', 'Oral'), 1),
          obs(schema, 'return_date', day(28), 1),
        ]),
      ]).then((uuid) => { encounter = uuid; }),
    );
    cy.then(() => savedObs(encounter)).then((rows) => { before = byPath(rows); });

    cy.then(() => reopen(context.patient));
    field('vaccine_name').should('contain.text', 'BCG');
    field('route_1').scrollIntoView().should('contain.text', 'Oral');
    cy.get('#route').should('not.contain.text', 'Oral');
    cy.get('#route').scrollIntoView().find('button[role="combobox"]').click();
    cy.get('#route').contains('[role="option"], .cds--list-box__menu-item', 'Intradermal', { timeout: 15000 }).click();
    cy.get('#route').should('contain.text', 'Intradermal');
    cy.get('#route_1').should('contain.text', 'Oral');
    cy.then(() => save(encounter));

    cy.then(() => savedObs(encounter)).then((rows) => {
      const routes = rows.filter((row) => row.concept.uuid === question(schema, 'route').questionOptions.concept);
      expect(routes.map(valueOf).sort(), 'one route per vaccine').to.deep.eq(
        [answer(schema, 'route', 'Oral'), answer(schema, 'route', 'Intradermal')].sort(),
      );
      const oral = routes.find((row) => valueOf(row) === answer(schema, 'route', 'Oral'))!;
      expect(oral.uuid, 'the second vaccine\'s record is the one first saved').to.eq(before['rfe-forms-route_1'].uuid);
    });
  });

  // LE-663: later rows of a reopened form were often missing, on every form with repeating rows.
  it('Inpatient Admission: every other diagnosis is there on reopening, and stays after another answer is corrected', () => {
    let schema: FormSchema;
    let encounter: string;
    let picks: Array<{ uuid: string; display: string }>;
    const FIELDS = ['admittingDiagnosis', 'otherAdmittingDiagnosis', 'otherAdmittingDiagnosis_1'];
    const stored = () =>
      asAdmin('GET', `${REST}/encounter/${encounter}?v=custom:(diagnoses:(uuid,rank,voided,diagnosis:(coded:(uuid))))`).then(({ body }) =>
        (body.diagnoses as Array<{ uuid: string; rank: number; voided: boolean; diagnosis: { coded: { uuid: string } } }>)
          .filter(({ voided }) => !voided).map(({ uuid, rank, diagnosis }) => [uuid, rank, diagnosis.coded.uuid]).sort());
    patientWithVisit('F', '1985-05-05').then((created) => { context = created; });
    formSchema('Inpatient Admission Form').then((loaded) => { schema = loaded; });
    asAdmin('GET', `${REST}/concept?q=malaria&v=custom:(uuid,display,conceptClass:(display))&limit=50`).then(({ body }) => {
      picks = body.results.filter((row: { conceptClass: { display: string } }) => row.conceptClass.display === 'Diagnosis').slice(0, 3);
      expect(picks, 'three diagnoses in the dictionary').to.have.length(3);
    });
    cy.then(() =>
      asAdmin('POST', `${REST}/encounter`, {
        patient: context.patient, visit: context.visit, location: context.location, encounterType: schema.encounterType, form: schema.uuid,
        encounterDatetime: now(-30), obs: [obs(schema, 'admissionReason', 'QA admission')],
        diagnoses: picks.map(({ uuid }, index) => ({
          patient: context.patient, diagnosis: { coded: uuid }, certainty: 'PROVISIONAL', rank: index ? 2 : 1,
          formFieldNamespace: 'rfe-forms', formFieldPath: `rfe-forms-${FIELDS[index]}`,
        })),
      })).then(({ body }) => { encounter = body.uuid; });

    cy.then(stored).then((before) => {
      expect(before).to.have.length(3);
      reopen(context.patient);
      // The box is replaced while its name loads, so look for it afresh until it shows the diagnosis.
      FIELDS.forEach((id, index) => {
        field(id);
        cy.get(`#${id}`, { timeout: 30000 }).should('have.value', picks[index].display);
      });
      cy.get('#admissionReason').scrollIntoView().type('{selectall}QA admission, corrected').blur();
      cy.then(() => save(encounter));
      cy.then(stored).then((after) => expect(after, 'the same three records').to.deep.eq(before));
      cy.then(() => savedObs(encounter)).then((rows) => expect(rows.map(valueOf)).to.include('QA admission, corrected'));
    });
  });
});
