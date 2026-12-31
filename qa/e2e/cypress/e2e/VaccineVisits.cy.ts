import {
  answer, type Context, day, formSchema, type FormSchema, obs, type ObsPayload, patientWithVisit, question, savedObs, type SavedObs,
  saveAs, valueOf, voidPatient,
} from '../support/clinical-api';
import { field, openForm, pick, pickDate, refusedWith, saveForm } from '../support/chart-form';
import { loginWithSession } from '../support/session';
import { admin } from '../support/users';

/**
 * The Immunization form in the browser against the running server.
 *
 * - LE-661: every Td dose, and every HPV dose for girls, was refused because the checks could not read the
 *   visit date. An eligible dose is saved; one that is not is refused with its own reason.
 * - LE-663: a visit with several vaccines can be reopened, a vaccine removed and another added.
 */

const FORM = 'Immunization';
const DAY = 86400000;
const later = (days: number) => new Date(Date.now() + days * DAY);
const yearsAgo = (years: number) => `${new Date().getUTCFullYear() - years}${day(-30).slice(4)}`;

describe('Immunization visits in the chart', () => {
  let context: Context;
  let schema: FormSchema;
  before(() => formSchema(FORM).then((loaded) => { schema = loaded; }));
  afterEach(() => {
    voidPatient(context?.patient);
  });

  const patient = (gender: 'F' | 'M', birthdate: string) =>
    patientWithVisit(gender, birthdate).then((created) => { context = created; });

  const open = () => {
    loginWithSession();
    cy.then(() => openForm(context.patient, FORM, 'vaccine_name'));
    field('vaccine_name').should('be.visible');
  };

  const vaccine = (name: string, suffix = '', route = 'Intramuscular') => {
    pick(`vaccine_name${suffix}`, name);
    pick(`route${suffix}`, route);
    pickDate(`return_date${suffix}`, later(200));
    // The checks read the patient's history after the vaccine is chosen; Save before that is refused by design.
    cy.wait(4000);
  };

  const caregiver = () => {
    field('parent_caregiver').type('Test caregiver');
    field('caregiver_phone_number').type('0770000000');
  };

  const vaccines = (encounter: string) =>
    savedObs(encounter).then((rows) =>
      rows.filter((row) => row.concept.uuid === question(schema, 'vaccine_name').questionOptions.concept).map(valueOf).sort());
  const named = (...names: Array<string>) => names.map((name) => answer(schema, 'vaccine_name', name)).sort();

  it('saves Td for a pregnant woman, then refuses the same dose and one that is too soon (LE-661)', () => {
    patient('F', yearsAgo(27));
    formSchema('ANC Initial Visit').then((anc) =>
      admin().then((auth) => saveAs(auth, anc, context, [
        obs(anc, 'pregnancyTrimester', answer(anc, 'pregnancyTrimester', '2nd trimester')),
      ])).its('status').should('eq', 201));

    open();
    vaccine('TD');
    saveForm().then((encounter) => vaccines(encounter)).then((stored) => expect(stored).to.deep.eq(named('TD')));

    open();
    vaccine('TD');
    refusedWith('This Td dose is already recorded.');
    vaccine('TD2');
    refusedWith('This Td dose is not due yet. The previous tetanus dose and the required interval have not been met.');
  });

  it('refuses Td when no pregnancy is recorded (LE-661)', () => {
    patient('F', yearsAgo(27));
    open();
    vaccine('TD');
    refusedWith('Confirm the current pregnancy before giving Td. Pregnancy status is not recorded.');
  });

  it('saves HPV1 for a girl of 10, lets the visit be corrected, and refuses the dose twice (LE-661)', () => {
    patient('F', yearsAgo(10));
    open();
    caregiver();
    vaccine('HPV1');
    saveForm().then((encounter) => {
      vaccines(encounter).then((stored) => expect(stored).to.deep.eq(named('HPV1')));
      reopen();
      pick('route', 'Sub-cutaneous');
      cy.wait(4000);
      saveForm().should('eq', encounter);
      savedObs(encounter).then((rows) => {
        const routes = rows.filter((row) => row.concept.uuid === question(schema, 'route').questionOptions.concept);
        expect(routes.map(valueOf), 'one route, the corrected one').to.deep.eq([answer(schema, 'route', 'Sub-cutaneous')]);
      });
    });

    open();
    caregiver();
    vaccine('HPV1');
    refusedWith('HPV1 is already given.');
  });

  it('does not offer HPV1 to a girl of 7 or a boy of 10 (LE-661)', () => {
    [['F', 7], ['M', 10]].forEach(([gender, age]) => {
      patient(gender as 'F' | 'M', yearsAgo(age as number));
      open();
      field('vaccine_name').find('button[role="combobox"]').click();
      cy.get('#vaccine_name').contains('[role="option"], .cds--list-box__menu-item', /^\s*MCV1\s*$/, { timeout: 15000 }).should('exist');
      cy.get('#vaccine_name').contains('[role="option"], .cds--list-box__menu-item', /HPV/).should('not.exist');
      cy.then(() => voidPatient(context.patient));
    });
  });

  /** Opens the patient's only encounter for editing, from the chart's All encounters table. */
  const reopen = () => {
    loginWithSession();
    cy.then(() => cy.visit(`/openmrs/spa/patient/${context.patient}/chart/visits`));
    cy.contains('button[role="tab"]', /all encounters/i, { timeout: 60000 }).click();
    cy.get('[role="tabpanel"]:not([hidden]) tbody .cds--table-expand__button', { timeout: 30000 }).first().click();
    cy.contains('[role="tabpanel"]:not([hidden]) button', /edit this encounter/i, { timeout: 15000 }).click();
    field('vaccine_name').should('be.visible');
  };

  it('reopens three vaccines, removes one and adds another, and leaves the rest as saved (LE-663)', () => {
    patient('F', day(-45));
    let encounter: string;
    let before: Array<SavedObs>;
    const row = (index: number, name: string, route: string): ObsPayload => {
      const { value: _none, ...group } = obs(schema, 'vaccine_administration', undefined, index);
      return {
        ...group,
        groupMembers: [
          obs(schema, 'vaccine_name', answer(schema, 'vaccine_name', name), index),
          obs(schema, 'route', answer(schema, 'route', route), index),
          obs(schema, 'return_date', day(28), index),
        ],
      };
    };
    cy.then(() => admin()).then((auth) => saveAs(auth, schema, context, [
      obs(schema, 'parent_caregiver', 'Test caregiver'),
      obs(schema, 'caregiver_phone_number', '0770000000'),
      row(0, 'OPV1', 'Oral'), row(1, 'Penta 1', 'Intramuscular'), row(2, 'Pneumo 1', 'Intramuscular'),
    ])).then(({ status, body }) => {
      expect(status).to.eq(201);
      encounter = body.uuid;
      savedObs(encounter).then((rows) => { before = rows; });
    });

    reopen();
    // The server does not promise the order of the rows, so read which vaccine each one holds.
    const saved = ['OPV1', 'Penta 1', 'Pneumo 1'];
    const shown: Record<string, string> = {};
    const rowIds = '.cds--dropdown[id^="vaccine_name"]';
    let kept: Array<string> = [];
    let removed = '';
    ['', '_1', '_2'].forEach((suffix) =>
      field(`vaccine_name${suffix}`).should(($row) => expect(saved.filter((name) => $row.text().includes(name)), $row.text()).to.have.length(1))
        .then(($row) => { shown[`vaccine_name${suffix}`] = saved.find((name) => $row.text().includes(name))!; }));
    cy.then(() => expect(Object.values(shown).sort(), 'each vaccine once').to.deep.eq(saved));
    // A danger button also holds the word "danger" for screen readers.
    cy.get('button').filter((_, element) => /Remove$/.test(element.textContent?.trim() ?? '')).should('have.length', 2).last().scrollIntoView().click();
    // The chart asks before it removes a row.
    cy.contains('Are you sure you want to delete this question?', { timeout: 15000 }).should('be.visible');
    cy.contains('button', 'Delete question').click();
    // The rows need not be drawn in the order of their numbers, so see which one went.
    cy.get(rowIds).should(($rows) => expect([...$rows].map(({ id }) => id), 'two rows left').to.have.length(2)).then(($rows) => {
      kept = [...$rows].map(({ id }) => shown[id]);
      removed = saved.find((name) => !kept.includes(name))!;
    });
    cy.contains('button', 'Add Another Vaccine').scrollIntoView().click();
    // The new row takes a number that no saved row has had, and starts empty.
    cy.get('#vaccine_name_3', { timeout: 15000 }).should(($row) => saved.forEach((name) => expect($row.text()).not.to.contain(name)));
    vaccine('Rota 1', '_3', 'Oral');
    saveForm().then((uuid) => expect(uuid).to.eq(encounter));

    cy.then(() => vaccines(encounter)).then((stored) => expect(stored).to.deep.eq(named(...kept, 'Rota 1')));
    cy.then(() => savedObs(encounter)).then((rows) => {
      const after = rows.map(({ uuid }) => uuid);
      const groupOf = (name: string) =>
        before.find((item) => item.groupMembers?.some((member) => valueOf(member) === answer(schema, 'vaccine_name', name)))!.groupMembers!;
      kept.forEach((name) => {
        expect(groupOf(name)).to.have.length(3);
        groupOf(name).forEach(({ uuid }) => expect(after, `${name} keeps the records first saved`).to.include(uuid));
      });
      groupOf(removed).forEach(({ uuid }) => expect(after, `${removed} is gone`).not.to.include(uuid));
      const routes = rows.filter((item) => item.concept.uuid === question(schema, 'route').questionOptions.concept);
      expect(routes, 'one route for each vaccine').to.have.length(3);
    });
  });
});
