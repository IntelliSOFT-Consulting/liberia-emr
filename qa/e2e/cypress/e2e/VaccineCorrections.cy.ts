import {
  answer, type Context, day, formSchema, type FormSchema, obs, type ObsPayload, patientWithVisit, savedObs, type SavedObs, valueOf, voidPatient,
} from '../support/clinical-api';
import { field, openForm, pick, refusedWith, saveForm } from '../support/chart-form';
import { pickDay, reopenForm, stopWatchingCalls } from '../support/reopen-form';
import { asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * Corrections on the Immunization form in the chart, as the Nurse: a route chosen while the vaccine was refused (LE-675),
 * the same vaccine (LE-672) or Vitamin A dose (LE-682) saved by mistake in two visits, and HPV on an estimated birth date
 * (LE-681). The mistakes are stored over REST, because the form refuses them.
 */

const FORM = 'Immunization';
const DAY = 86400;
const nurse: Auth = { username: `e2e-corrections-nurse-${Date.now()}`, password: runPassword('Correct') };
/** This age, and 30 days. */
const yearsAgo = (years: number) => `${Number(day(-30).slice(0, 4)) - years}${day(-30).slice(4)}`;
const GIVEN = 'This vaccine has already been recorded for this patient.';
/** The checks read the history after an answer changes; Save before that is refused by design. */
const historyRead = () => cy.wait(4000);

describe('Corrections on the Immunization form', () => {
  let client: Context;
  let schema: FormSchema;
  const EARLIER = day(-40);
  const LATER = day(-10);

  before(() => {
    createUser(nurse, ['Nurse']);
    makeProvider(nurse);
    formSchema(FORM).then((loaded) => { schema = loaded; });
  });
  afterEach(() => voidPatient(client?.patient));

  const born = (birthdate: string, begunDaysAgo = 60) => patientWithVisit('F', birthdate, begunDaysAgo * DAY).then((created) => { client = created; });
  // A new session for each test: one kept for 10 minutes counts as idle.
  const signIn = () => loginAs(nurse, `corrections-${Cypress.currentTest.title}`);
  const open = () => {
    signIn();
    cy.then(() => openForm(client.patient, FORM, 'vaccine_name'));
    stopWatchingCalls();
  };
  const reopen = (date: string) => {
    signIn();
    cy.then(() => reopenForm(client.patient, 'vaccine_name', date));
    historyRead();
  };
  const caregiver = () => {
    field('parent_caregiver').type('Test caregiver');
    field('caregiver_phone_number').type('0770000000');
  };
  const store = (date: string, observations: Array<ObsPayload>) =>
    cy.then(() => asAdmin('POST', `${REST}/encounter`, {
      patient: client.patient, visit: client.visit, location: client.location, encounterType: schema.encounterType, form: schema.uuid,
      encounterDatetime: `${date}T10:00:00.000+0000`,
      obs: [obs(schema, 'parent_caregiver', 'Test caregiver'), obs(schema, 'caregiver_phone_number', '0770000000'), ...observations],
    })).then(({ status, body }) => {
      expect(status).to.eq(201);
      return body.uuid as string;
    });
  const row = (index: number, members: Array<ObsPayload>): ObsPayload => {
    const { value: _none, ...group } = obs(schema, 'vaccine_administration', undefined, index);
    return { ...group, groupMembers: members };
  };
  const dose = (index: number, vaccine: string, route: string) => row(index, [
    obs(schema, 'vaccine_name', answer(schema, 'vaccine_name', vaccine), index),
    obs(schema, 'route', answer(schema, 'route', route), index),
    obs(schema, 'return_date', day(60), index),
  ]);
  /** The records of one vaccine, in the group that holds it. */
  const groupOf = (rows: Array<SavedObs>, vaccine: string) =>
    rows.find((item) => item.groupMembers?.some((member) => valueOf(member) === answer(schema, 'vaccine_name', vaccine)))?.groupMembers ?? [];
  const uuids = (rows: Array<SavedObs>) => rows.map(({ uuid }) => uuid).sort();
  /** The server does not promise the order of the rows: yields the suffix of the row that shows this vaccine. */
  const rowOf = (vaccine: string, count: number) =>
    cy.get('.cds--dropdown[id^="vaccine_name"]', { timeout: 60000 }).should(($rows) => {
      expect($rows.length, 'rows').to.eq(count);
      expect([...$rows].filter((element) => element.textContent?.includes(vaccine)), `rows with ${vaccine}`).to.have.length(1);
    }).then(($rows) => [...$rows].find((element) => element.textContent?.includes(vaccine))!.id.replace('vaccine_name', ''));

  it('saves the vaccine, route and return date that the form shows after a refused vaccine is changed (LE-675)', () => {
    const due = day(45);
    born(day(-50), 20);
    cy.then(() => store(LATER, [dose(0, 'OPV1', 'Oral')]));

    open();
    caregiver();
    pick('vaccine_name', 'OPV1');
    pick('route', 'Intradermal');
    pickDay('return_date', due);
    historyRead();
    refusedWith(GIVEN);

    pick('vaccine_name', 'BCG');
    historyRead();
    cy.get('#route').should('contain.text', 'Intradermal');
    saveForm().then(savedObs).then((rows) => {
      const values = groupOf(rows, 'BCG').map(valueOf);
      expect(values, 'vaccine, route and return date').to.have.length(3);
      expect(values).to.include(answer(schema, 'route', 'Intradermal'));
      expect(values.map((value) => String(value).slice(0, 10))).to.include(due);
      expect(groupOf(rows, 'OPV1'), 'the refused vaccine').to.have.length(0);
    });
  });

  describe('the same vaccine in two visits (LE-672)', () => {
    let first: string;
    let second: string;
    beforeEach(() => {
      born(day(-100));
      cy.then(() => store(EARLIER, [dose(0, 'OPV1', 'Oral'), dose(1, 'Penta 1', 'Intramuscular')])).then((uuid) => { first = uuid; });
      cy.then(() => store(LATER, [dose(0, 'OPV1', 'Oral'), dose(1, 'Pneumo 1', 'Intramuscular')])).then((uuid) => { second = uuid; });
    });

    it('lets the other vaccine of each visit be corrected, and leaves the duplicate as it was', () => {
      [
        { date: LATER, other: 'Pneumo 1', encounter: () => second },
        { date: EARLIER, other: 'Penta 1', encounter: () => first },
      ].forEach(({ date, other, encounter }) => {
        let duplicate: Array<string>;
        cy.then(() => savedObs(encounter())).then((rows) => { duplicate = uuids(groupOf(rows, 'OPV1')); });
        reopen(date);
        rowOf(other, 2).then((suffix) => pick(`route${suffix}`, 'Sub-cutaneous'));
        historyRead();
        saveForm().should((uuid) => expect(uuid).to.eq(encounter()));
        cy.then(() => savedObs(encounter())).then((rows) => {
          expect(groupOf(rows, other).map(valueOf), `${other} has the new route`).to.include(answer(schema, 'route', 'Sub-cutaneous'));
          expect(groupOf(rows, other), 'one vaccine, route and return date').to.have.length(3);
          expect(duplicate).to.have.length(3);
          expect(uuids(groupOf(rows, 'OPV1')), 'the records of OPV1').to.deep.eq(duplicate);
        });
      });
    });

    it('names the other date and how to remove a record, and the wrong one can be removed', () => {
      reopen(LATER);
      rowOf('Pneumo 1', 2).then((suffix) => cy.get(`#dose_note${suffix}`).should('not.exist'));
      rowOf('OPV1', 2).then((suffix) => {
        field(`dose_note${suffix}`).should(($note) => {
          const note = String($note.val());
          const [year, , date] = EARLIER.split('-');
          expect(note).to.match(new RegExp(`This dose is also recorded on ${Number(date)} \\w+ ${year} \\(Immunization form\\)`));
          expect(note, 'how to remove it').to.contain('Remove');
        });
        if (suffix) {
          cy.get('button').filter((_, element) => /Remove$/.test(element.textContent?.trim() ?? '')).should('have.length', 1).scrollIntoView().click();
          cy.contains('button', 'Delete question', { timeout: 15000 }).click();
        } else {
          pick('vaccine_name', 'Choose an option');
        }
      });
      historyRead();
      saveForm().should((uuid) => expect(uuid).to.eq(second));
      cy.then(() => savedObs(second)).then((rows) => {
        expect(groupOf(rows, 'OPV1'), 'the removed record').to.have.length(0);
        expect(groupOf(rows, 'Pneumo 1'), 'the other vaccine').to.have.length(3);
      });

      reopen(EARLIER);
      rowOf('OPV1', 2).then((suffix) => cy.get(`#dose_note${suffix}`).should('not.exist'));
    });

    it('still refuses a new duplicate', () => {
      // A dose that is on two dates has no single date to compare with, so it is refused with another message.
      const TWO_DATES = 'Immunization history could not be checked. This vaccine cannot be recorded until the history is available.';
      [['OPV1', TWO_DATES], ['Penta 1', GIVEN]].forEach(([vaccine, message]) => {
        open();
        caregiver();
        pick('vaccine_name', vaccine);
        pick('route', 'Oral');
        pickDay('return_date', day(60));
        historyRead();
        refusedWith(message);
      });
    });
  });

  describe('the same Vitamin A dose in two visits (LE-682)', () => {
    const BLUE = 'Vit.-A.Blue 100,000iu';
    let first: string;
    let second: string;
    const vitaminA = (date: string) => [
      obs(schema, 'supp_activities', answer(schema, 'supp_activities', BLUE)),
      obs(schema, 'administration_context', answer(schema, 'administration_context', 'Supplementary immunization activity')),
      obs(schema, 'vitamin_a_date_received', date),
      row(0, [obs(schema, 'route', answer(schema, 'route', 'Oral')), obs(schema, 'return_date', day(150))]),
    ];
    beforeEach(() => {
      // 7 months old at the first visit, and under 12 months today.
      born(day(-270));
      cy.then(() => store(EARLIER, vitaminA(EARLIER))).then((uuid) => { first = uuid; });
      cy.then(() => store(LATER, vitaminA(LATER))).then((uuid) => { second = uuid; });
    });

    it('lets each visit be corrected, and leaves the dose as it was', () => {
      [{ date: LATER, encounter: () => second }, { date: EARLIER, encounter: () => first }].forEach(({ date, encounter }) => {
        const DOSE = ['supp_activities', 'administration_context', 'vitamin_a_date_received'].map((id) => `rfe-forms-${id}`);
        const ofDose = (rows: Array<SavedObs>) => rows.filter(({ formFieldPath }) => DOSE.includes(formFieldPath ?? ''));
        let before: Array<string>;
        cy.then(() => savedObs(encounter())).then((rows) => { before = uuids(ofDose(rows)); });
        reopen(date);
        field('supp_activities').should('contain.text', BLUE);
        field('parent_caregiver').type('{selectall}Corrected caregiver').blur();
        saveForm().should((uuid) => expect(uuid).to.eq(encounter()));
        cy.then(() => savedObs(encounter())).then((rows) => {
          expect(rows.map(valueOf)).to.include('Corrected caregiver');
          expect(before).to.have.length(3);
          expect(uuids(ofDose(rows)), 'the records of the dose').to.deep.eq(before);
        });
      });
    });

    it('still refuses a new duplicate', () => {
      open();
      caregiver();
      pick('supp_activities', BLUE);
      pickDay('vitamin_a_date_received', day());
      historyRead();
      refusedWith('Vitamin A Blue can be given only once from the 6-month birthday until the 12-month birthday.');
    });
  });

  describe('HPV on an estimated birth date (LE-681)', () => {
    const NOTE = 'The age is estimated. Confirm it with the girl or her caregiver before you give HPV.';
    const birthDate = (birthdate: string, birthdateEstimated: boolean) =>
      cy.then(() => asAdmin('POST', `${REST}/person/${client.patient}`, { birthdate, birthdateEstimated }))
        .then(() => asAdmin('GET', `${REST}/person/${client.patient}?v=custom:(birthdate,birthdateEstimated)`))
        .then(({ body }) => expect([body.birthdate.slice(0, 10), body.birthdateEstimated]).to.deep.eq([birthdate, birthdateEstimated]));
    const hpv1 = () => {
      open();
      caregiver();
      pick('vaccine_name', 'HPV1');
      pick('route', 'Intramuscular');
      pickDay('return_date', day(200));
      historyRead();
    };

    it('is saved for a girl of 10, with a note to confirm the age that is not stored', () => {
      born(yearsAgo(10));
      birthDate(yearsAgo(10), true);
      hpv1();
      field('hpv_age_note').should('have.value', NOTE);
      saveForm().then(savedObs).then((rows) => {
        expect(groupOf(rows, 'HPV1')).to.have.length(3);
        expect(rows.map(valueOf), 'the note').not.to.include(NOTE);
      });
    });

    it('is refused at 7, with the reason, and saved without the note once the birth date is corrected', () => {
      born(yearsAgo(7));
      birthDate(yearsAgo(7), true);
      hpv1();
      refusedWith('HPV cannot be given. By the estimated birth date, the patient is under 9 years.');

      birthDate(yearsAgo(10), false);
      hpv1();
      cy.get('#hpv_age_note').should('not.exist');
      saveForm().then(savedObs).then((rows) => expect(groupOf(rows, 'HPV1')).to.have.length(3));
    });
  });
});
