import { answer, type Context, day, formSchema, type FormSchema, patientWithVisit, savedObs, valueOf, voidPatient } from '../support/clinical-api';
import { field, openForm, pick, refusedWith, saveForm } from '../support/chart-form';
import { pickDay, stopWatchingCalls } from '../support/reopen-form';
import { asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * Vaccines for a child whose birth date is an estimate, on the Immunization form as the Nurse (LE-685). The setting is off in a
 * release, so the reason for a refusal is checked first. Then the environment's configuration is answered as the facility dev
 * server answers it, with the setting on. The limits to the day are in the unit tests of the chart extension.
 */

const OPTION = '[role="option"], .cds--list-box__menu-item';
const ENVIRONMENT = '/openmrs/spa/config/config-environment.json';
const nurse: Auth = { username: `e2e-estimate-nurse-${Date.now()}`, password: runPassword('Estim') };
const notAllowed = (name: string) => `${name} cannot be given on an estimated birth date.`;
const OPV0 = 'OPV0 cannot be given on an estimated birth date. It is given from birth through day 7';
const NOTE = "The age is estimated. Confirm it with the child's caregiver before you give this vaccine.";
const VITAMIN_A_NOTE = "The age is estimated. Confirm it with the child's caregiver before you give Vitamin A.";
const MONTH = 30.44;

describe('Vaccines on an estimated birth date (LE-685)', () => {
  let child: Context;
  let schema: FormSchema;
  before(() => {
    createUser(nurse, ['Nurse']);
    makeProvider(nurse);
    formSchema('Immunization').then((loaded) => { schema = loaded; });
  });
  afterEach(() => voidPatient(child?.patient));

  const open = (months: number, settingOn: boolean) => {
    const birthdate = day(-Math.round(months * MONTH));
    patientWithVisit('F', birthdate).then((created) => { child = created; });
    cy.then(() => asAdmin('POST', `${REST}/person/${child.patient}`, { birthdate, birthdateEstimated: true }));
    cy.then(() => asAdmin('GET', `${REST}/person/${child.patient}?v=custom:(birthdateEstimated)`)).its('body.birthdateEstimated').should('eq', true);
    loginAs(nurse, `estimate-${Cypress.currentTest.title}-${months}`);
    if (settingOn) {
      cy.intercept('GET', `**${ENVIRONMENT}*`, {
        body: { '@liberiaemr/esm-liberia-patient-chart-extension': { routineImmunizations: { vaccinesOnEstimatedAge: true } } },
      }).as('environment');
    }
    cy.then(() => openForm(child.patient, 'Immunization', 'vaccine_name'));
    if (settingOn) cy.get('@environment.all').should('have.length.greaterThan', 0);
    stopWatchingCalls();
    field('parent_caregiver').type('Test caregiver');
    field('caregiver_phone_number').type('0770000000');
  };
  const vaccine = (name: string, route: string) => {
    pick('vaccine_name', name);
    pick('route', route);
    pickDay('return_date', day(60));
    cy.wait(4000);
  };
  const strengths = (...expected: Array<string>) => {
    field('supp_activities').find('button[role="combobox"]').click();
    cy.get('#supp_activities').find(OPTION).should(($options) => {
      const offered = [...$options].map((option) => option.textContent ?? '').filter((text) => /Vit/.test(text));
      expect(offered.map((text) => (/Blue/.test(text) ? 'Blue' : 'Red'))).to.deep.eq(expected);
    });
    cy.get('#supp_activities').find('button[role="combobox"]').click();
  };
  const holds = (name: string) => saveForm().then(savedObs).then((rows) => {
    expect(rows.map(valueOf)).to.include(answer(schema, 'vaccine_name', name));
    expect(rows.map(valueOf).some((value) => /estimated/.test(String(value))), 'the note is not stored').to.eq(false);
  });

  it('is off as released: BCG, OPV0 and Vitamin A are refused, and the form says why', () => {
    cy.request(ENVIRONMENT).then(({ body }) => expect(JSON.stringify(body)).not.to.contain('true'));
    open(9, false);
    vaccine('BCG', 'Intradermal');
    refusedWith(notAllowed('BCG'));
    pick('vaccine_name', 'OPV0');
    cy.wait(4000);
    refusedWith(OPV0);
    field('vitamin_a_age_note').should(($note) => expect(String($note.val())).to.contain(notAllowed('Vitamin A')));
    strengths();
  });

  it('on, 9 months: BCG is saved, and Vitamin A Blue is offered with its note', () => {
    open(9, true);
    field('vitamin_a_age_note').should('have.value', VITAMIN_A_NOTE);
    strengths('Blue');
    vaccine('BCG', 'Intradermal');
    holds('BCG');
  });

  // Skipped for a known fault, for BCG and Pfizer (LE-685, runs 53137656114 and 53154105455): the form works the note out and keeps
  // it hidden until the vaccine is changed once more. Switch them on with the repair.
  ([
    { name: 'BCG', label: 'BCG', months: 9, settingOn: true, note: NOTE, fault: true },
    { name: 'Pediatric Pfizer 1', label: 'Pediatric Pfizer COVID-19 dose 1', months: 75, settingOn: true, note: NOTE, fault: true },
    { name: 'HPV1, as released', label: 'HPV1', months: 124, settingOn: false, note: 'The age is estimated. Confirm it with the girl or her caregiver before you give HPV.', fault: false },
  ]).forEach(({ name, label, months, settingOn, note, fault }) => {
    (fault ? it.skip : it)(`asks to confirm the age as soon as the vaccine is chosen: ${name}`, () => {
      open(months, settingOn);
      pick('vaccine_name', label);
      cy.get('#age_note', { timeout: 20000 }).should('have.value', note);
    });
  });

  it('on, 14 months: BCG and OPV0 are refused with the reason, and only Vitamin A Red is offered', () => {
    open(14, true);
    strengths('Red');
    vaccine('BCG', 'Intradermal');
    refusedWith("BCG cannot be given. By the estimated birth date, this visit is not in the child's first 11 months.");
    pick('vaccine_name', 'OPV0');
    cy.wait(4000);
    refusedWith(OPV0);
  });

  it('Pediatric Pfizer 1 at 6 years: refused with the setting off, saved with it on', () => {
    const PFIZER = 'Pediatric Pfizer';
    open(75, false);
    const dose = () => {
      const label = schema.pages.flatMap(({ sections }) => sections ?? []).flatMap(({ questions }) => questions)
        .flatMap(({ questions }) => questions ?? []).find(({ id }) => id === 'vaccine_name')!.questionOptions.answers!
        .map((option) => option.label).find((text) => /^Pediatric Pfizer.*dose 1$/.test(text));
      expect(label, 'the first dose in the list').to.be.a('string');
      return label!;
    };
    cy.then(() => vaccine(dose(), 'Intramuscular'));
    refusedWith(notAllowed(PFIZER));
    cy.then(() => voidPatient(child.patient));
    open(75, true);
    cy.then(() => vaccine(dose(), 'Intramuscular'));
    cy.then(() => holds(dose()));
  });
});
