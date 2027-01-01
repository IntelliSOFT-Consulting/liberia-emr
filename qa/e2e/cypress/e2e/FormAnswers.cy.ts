import { byName, type Context, day, formSchema, type FormSchema, obs, patientWithVisit, savedObs, type SavedObs, valueOf, voidPatient } from '../support/clinical-api';
import { field, openForm, pick, refusedWith, saveForm, typeNumber } from '../support/chart-form';
import { mark, pickDay, reopenForm, showsDay, stopWatchingCalls } from '../support/reopen-form';
import { loginWithSession } from '../support/session';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * What a form shows is what the server holds: a number that was typed and cleared is no answer (LE-676),
 * an answer whose question was hidden is not saved (LE-677), and a picked day stays that day in every time zone (LE-684). The Nurse fills in the forms. The administrator corrects them, except in the last test, so that a fault in what the Nurse may
 * read does not hide the others.
 */

const nurse: Auth = { username: `e2e-answers-nurse-${Date.now()}`, password: runPassword('Answer') };
const MANDATORY = 'Field is mandatory';

describe('A saved form holds what it showed', () => {
  let client: Context;
  before(() => {
    createUser(nurse, ['Nurse']);
    makeProvider(nurse);
  });
  afterEach(() => voidPatient(client?.patient));

  // A new session for each test: one kept for 10 minutes counts as idle.
  const signIn = () => loginAs(nurse, `answers-${Cypress.currentTest.title}`);
  const open = (form: string, firstField: string) => {
    signIn();
    cy.then(() => openForm(client.patient, form, firstField));
    stopWatchingCalls();
  };
  const reopen = (firstField: string) => {
    loginWithSession();
    cy.then(() => reopenForm(client.patient, firstField));
  };
  const answers = (encounter: string) =>
    savedObs(encounter).then((rows) => Object.fromEntries(
      rows.filter(({ formFieldPath }) => formFieldPath).map((row) => [row.formFieldPath!.replace('rfe-forms-', ''), row] as [string, SavedObs])));
  const clear = (id: string) => field(id).clear().blur().should('have.value', '');

  describe('a number that is typed and cleared (LE-676)', () => {
    const vitals = { temp: 37, hr: 78, rr: 18, sbp: 120, dbp: 80, spo2: 98, height: 170 };

    it('is not saved, blocks the save when it is mandatory, and a typed 0 is kept', () => {
      patientWithVisit('F', '1990-04-12').then((created) => { client = created; });
      open('Triage Form', 'temp');
      Object.entries(vitals).forEach(([id, value]) => typeNumber(id, value));
      typeNumber('pain_score', 0);
      typeNumber('weight', 70);
      cy.get('#bmi').should(($bmi) => expect(Number($bmi.val())).to.be.closeTo(24.2, 0.1));
      typeNumber('muac', 28);
      clear('muac');
      clear('weight');
      cy.get('#bmi').should('have.value', '');
      refusedWith(MANDATORY);

      typeNumber('weight', 71);
      saveForm().then(answers).then((saved) => {
        expect(Number(valueOf(saved.weight)), 'weight').to.eq(71);
        expect(Number(valueOf(saved.pain_score)), 'pain score').to.eq(0);
        expect(saved.pain_score, 'a typed 0 is an answer').to.exist;
        expect(saved.muac, 'the cleared number').to.eq(undefined);
      });
    });

    it('is removed from a saved visit, and the other answers stay', () => {
      let encounter: string;
      let before: Record<string, SavedObs>;
      patientWithVisit('F', '1990-04-12').then((created) => { client = created; });
      open('Triage Form', 'temp');
      Object.entries({ ...vitals, weight: 70, muac: 28, pain_score: 3 }).forEach(([id, value]) => typeNumber(id, value));
      saveForm().then((uuid) => {
        encounter = uuid;
        answers(uuid).then((saved) => {
          before = saved;
          expect(Number(valueOf(saved.muac))).to.eq(28);
        });
      });

      reopen('muac');
      field('muac').should('have.value', '28');
      clear('muac');
      clear('weight');
      refusedWith(MANDATORY);
      typeNumber('weight', 70);
      saveForm().should((uuid) => expect(uuid).to.eq(encounter));
      cy.then(() => answers(encounter)).then((saved) => {
        expect(saved.muac, 'the cleared number').to.eq(undefined);
        expect(Number(valueOf(saved.weight))).to.eq(70);
        ['temp', 'hr', 'height', 'pain_score'].forEach((id) => expect(saved[id].uuid, id).to.eq(before[id].uuid));
      });

      reopen('muac');
      field('muac').should('have.value', '');
    });
  });

  describe('an answer whose question was hidden (LE-677)', () => {
    const START = 'date_tb_treatment_was_started';
    const treated = (answer: 'Yes' | 'No') => mark('previously_treated_for_tb', answer);

    it('TB screening: the treatment date is not saved, and is removed from a saved screening', () => {
      let encounter: string;
      patientWithVisit('M', '1988-01-20').then((created) => { client = created; });
      open('TB Screening', 'contact_of_tb_patient-No');
      ['contact_of_tb_patient', 'coughing_2_weeks_or_more', 'night_sweats', 'weight_loss', 'fever', 'swelling_in_any_part_of_the_body']
        .forEach((id) => mark(id, 'No'));
      pickDay('date_the_screening_was_conducted', day());
      field('result_of_the_sputum_test_or_other_diagnostic_evaluation').type('QA result');
      field('observation').type('QA observation');
      treated('Yes');
      pickDay(START, '2020-01-05');
      treated('No');
      cy.get(`#${START}`).should('not.exist');
      saveForm().then((uuid) => {
        encounter = uuid;
        answers(uuid).then((saved) => {
          expect(saved.previously_treated_for_tb, 'the answer that hid the question').to.exist;
          expect(saved[START], 'the hidden date').to.eq(undefined);
        });
      });

      reopen('contact_of_tb_patient-No');
      treated('Yes');
      pickDay(START, '2020-01-05');
      saveForm();
      cy.then(() => answers(encounter)).then((saved) => expect(String(valueOf(saved[START]))).to.match(/^2020-01-05/));

      reopen('contact_of_tb_patient-No');
      showsDay(START, '2020-01-05');
      treated('No');
      cy.get(`#${START}`).should('not.exist');
      saveForm();
      cy.then(() => answers(encounter)).then((saved) => {
        expect(saved.previously_treated_for_tb).to.exist;
        expect(saved[START], 'the hidden date').to.eq(undefined);
      });
    });

    it('OPD consultation: a finding, a follow-up date and a referral are not saved', () => {
      patientWithVisit('M', '1988-01-20').then((created) => { client = created; });
      open('OPD Consultation Form', 'presentingComplaint');
      field('presentingComplaint').type('QA complaint');
      typeNumber('temperature', 37);
      typeNumber('height', 165);
      typeNumber('pulse', 80);
      clear('pulse');
      mark('jaundice', 'Yes');
      field('jaundiceClinicalFindings').type('QA finding');
      mark('jaundice', 'No');
      mark('followupRequired', 'Yes');
      pickDay('followupDate', day(14));
      mark('followupRequired', 'No');
      pick('outcomeDisposition', 'Referred');
      field('referralDestination').type('QA hospital');
      field('referralReason').type('QA reason');
      pick('outcomeDisposition', 'Discharged');
      const hidden = ['jaundiceClinicalFindings', 'followupDate', 'referralDestination', 'referralReason'];
      hidden.forEach((id) => cy.get(`#${id}`).should('not.exist'));
      saveForm().then(answers).then((saved) => {
        ['presentingComplaint', 'temperature', 'jaundice', 'followupRequired', 'outcomeDisposition'].forEach((id) => expect(saved[id], id).to.exist);
        [...hidden, 'pulse'].forEach((id) => expect(saved[id], id).to.eq(undefined));
      });
    });
  });

  describe('a picked day, in another time zone than the server (LE-684)', () => {
    // A zone where it is another day than on the server at this hour: the fault showed only then.
    const otherDay = new Date().getUTCHours() >= 11 ? 'Pacific/Kiritimati' : 'Pacific/Pago_Pago';
    /** An empty name ends it. */
    const zone = (timezoneId: string) =>
      cy.then(() => Cypress.automation('remote:debugger:protocol', { command: 'Emulation.setTimezoneOverride', params: { timezoneId } }));
    // The form asks for a date answer up to the age of 18.
    const child = day(-1500);
    afterEach(() => zone(''));

    [otherDay, 'Africa/Nairobi'].forEach((name) => {
      it(`is saved and shown as that day in ${name === otherDay ? 'a zone that is on another day' : name}`, () => {
        const visited = day(-5);
        const received = day(-6);
        let schema: FormSchema;
        let encounter: string;
        let moment: string;
        const stored = () =>
          asAdmin('GET', `${REST}/encounter/${encounter}?v=custom:(encounterDatetime)`).then(({ body }) => body.encounterDatetime as string);
        const inZone = () => cy.window().then((page) => {
          const { Intl: intl, Date: PageDate } = page as unknown as typeof globalThis;
          expect(intl.DateTimeFormat().resolvedOptions().timeZone, 'the zone of the page').to.eq(name);
          if (name === otherDay) {
            expect(new PageDate().getDate(), 'the day on this computer is not the day on the server').not.to.eq(new Date().getUTCDate());
          }
        });
        patientWithVisit('F', child, 10 * 86400).then((created) => { client = created; });
        formSchema('Immunization').then((loaded) => { schema = loaded; });

        zone(name);
        open('Immunization', 'tdEncounterDate');
        inZone();
        field('parent_caregiver').type('Test caregiver');
        field('caregiver_phone_number').type('0770000000');
        pickDay('tdEncounterDate', visited);
        pick('supp_activities', 'Vit.-A.Red 200,000iu');
        pickDay('vitamin_a_date_received', received);
        mark('mnp_given', 'Yes');
        // The form reads the earlier doses first.
        cy.wait(4000);
        saveForm().then((uuid) => {
          encounter = uuid;
          stored().then((saved) => {
            moment = saved;
            expect(saved.slice(0, 10), 'the visit date on the server').to.eq(visited);
          });
          answers(uuid).then((saved) => {
            expect(saved.vitamin_a_date_received.concept.uuid).to.eq(obs(schema, 'vitamin_a_date_received', null).concept);
            expect(String(valueOf(saved.vitamin_a_date_received)).slice(0, 10), 'a date answer').to.eq(received);
          });
        });

        // Saved again without a change to the dates.
        reopen('tdEncounterDate');
        inZone();
        showsDay('tdEncounterDate', visited);
        showsDay('vitamin_a_date_received', received);
        mark('llin_given', 'No');
        cy.wait(4000);
        saveForm().should((uuid) => expect(uuid).to.eq(encounter));
        cy.then(stored).then((saved) => expect(saved, 'the saved moment').to.eq(moment));

        // A computer on the server's time shows the same days.
        zone('Africa/Monrovia');
        reopen('tdEncounterDate');
        showsDay('tdEncounterDate', visited);
        showsDay('vitamin_a_date_received', received);
      });
    });

    it('a visit saved late in the evening keeps its day and its moment when it is corrected in Nairobi', () => {
      let schema: FormSchema;
      let encounter: string;
      // 22:30 on the server: already the next day in Nairobi.
      const moment = `${day(-3)}T22:30:00.000+0000`;
      const stored = () => asAdmin('GET', `${REST}/encounter/${encounter}?v=custom:(encounterDatetime)`).its('body.encounterDatetime');
      patientWithVisit('F', child, 10 * 86400).then((created) => { client = created; });
      formSchema('Immunization').then((loaded) => { schema = loaded; });
      cy.then(() => asAdmin('POST', `${REST}/encounter`, {
        patient: client.patient, visit: client.visit, location: client.location, encounterType: schema.encounterType, form: schema.uuid,
        encounterDatetime: moment, obs: [
          obs(schema, 'parent_caregiver', 'Test caregiver'), obs(schema, 'caregiver_phone_number', '0770000000'),
        ],
      })).then(({ body }) => { encounter = body.uuid; });

      zone('Africa/Nairobi');
      reopen('tdEncounterDate');
      showsDay('tdEncounterDate', day(-3));
      mark('mnp_given', 'Yes');
      saveForm().should((uuid) => expect(uuid).to.eq(encounter));
      cy.then(stored).then((saved) => expect(saved).to.eq(moment));
    });
  });

  describe('a correction by the role that saved the form', () => {
    // Off for a known fault (run 53104461827): the server leaves the provider out for a role without Get Providers, and the form
    // engine then stops with "Cannot read properties of undefined (reading 'uuid')". Switch the three tests on with the fix.
    const refused = ['Nurse', 'Midwife'];
    ['Nurse', 'Midwife', 'Clinician', 'Lab Technician'].forEach((role) => {
      (refused.includes(role) ? it.skip : it)(`the ${role} reads who recorded a visit, as the form asks when it is reopened`, () => {
        const user: Auth = { ...nurse, username: `e2e-answers-${role.replace(' ', '').toLowerCase()}-reads-${Date.now()}` };
        patientWithVisit('F', '1990-04-12').then((created) => { client = created; });
        createUser(user, [role]);
        formSchema('Triage Form').then((schema) =>
          asAdmin('GET', `${REST}/encounterrole?v=custom:(uuid,name)`).then(({ body: roles }) =>
            makeProvider(user).then((provider) =>
              asAdmin('POST', `${REST}/encounter`, {
                patient: client.patient, visit: client.visit, location: client.location, encounterType: schema.encounterType, form: schema.uuid,
                encounterProviders: [{ provider, encounterRole: byName(roles.results, 'Clinician') }], obs: [obs(schema, 'temp', 37)],
              }).then(({ body: saved }) =>
                api(user, 'GET', `${REST}/encounter/${saved.uuid}?v=custom:(uuid,encounterProviders:(uuid,provider:(uuid,name),encounterRole:(uuid,name)))`)
                  .then(({ body }) => expect(body.encounterProviders[0]?.provider?.uuid, JSON.stringify(body.encounterProviders)).to.eq(provider))))));
      });
    });

    it.skip('the Nurse reopens a form that she saved, and corrects it', () => {
      let encounter: string;
      patientWithVisit('F', '1990-04-12').then((created) => { client = created; });
      open('Triage Form', 'temp');
      Object.entries({ temp: 37, hr: 78, rr: 18, sbp: 120, dbp: 80, spo2: 98, height: 170, weight: 70, pain_score: 1 }).forEach(([id, value]) => typeNumber(id, value));
      saveForm().then((uuid) => { encounter = uuid; });
      signIn();
      cy.then(() => reopenForm(client.patient, 'pain_score'));
      typeNumber('pain_score', 2);
      saveForm().should((uuid) => expect(uuid).to.eq(encounter));
      cy.then(() => answers(encounter)).then((saved) => expect(Number(valueOf(saved.pain_score))).to.eq(2));
    });
  });
});
