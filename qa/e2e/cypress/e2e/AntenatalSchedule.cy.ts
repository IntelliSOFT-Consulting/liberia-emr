import {
  answer, byName, type Context, day, formSchema, type FormSchema, now, obs, patientWithVisit, savedObs, valueOf, voidPatient,
} from '../support/clinical-api';
import { choose, field, openForm, pick, pickDate, refusedWith, saveForm, typeNumber } from '../support/chart-form';
import { asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * The antenatal forms in the chart, as the Midwife: the contact schedule and danger signs (LE-664) and the
 * tetanus doses already on file (LE-346). The first visit of the second test is stored over REST.
 */

const DAY = 86400;
/** As the form writes a date: "17 Sept 2026". */
const shown = (offset: number) =>
  new Date(`${day(offset)}T00:00:00Z`).toLocaleDateString('en-GB', { day: 'numeric', month: 'short', year: 'numeric', timeZone: 'UTC' });
const on = (offset: number) => new Date(Date.now() + offset * DAY * 1000);

const midwife: Auth = { username: `e2e-schedule-midwife-${Date.now()}`, password: runPassword('Sched') };

describe('Antenatal visits in the chart (LE-664, LE-346)', () => {
  let woman: Context;
  before(() => {
    createUser(midwife, ['Midwife']);
    makeProvider(midwife);
  });
  afterEach(() => voidPatient(woman?.patient));

  const enrolled = (daysAgo: number) => {
    patientWithVisit('F', '1996-08-15', (daysAgo + 1) * DAY).then((created) => { woman = created; });
    asAdmin('GET', `${REST}/program?v=custom:(uuid,name)&limit=100`).then(({ body }) =>
      asAdmin('POST', `${REST}/programenrollment`, {
        patient: woman.patient, program: byName(body.results, 'Antenatal Care'), dateEnrolled: now(-daysAgo * DAY - 3600), location: woman.location,
      }));
  };
  const schedule = (...lines: Array<string>) =>
    field('ancSchedule').should(($text) => lines.forEach((line) => expect(String($text.val())).to.contain(line)));
  const examination = (weeks: number, trimester: string) => {
    typeNumber('systolicBloodPressure', 120);
    typeNumber('diastolicBloodPressure', 80);
    typeNumber('weight', 65);
    typeNumber('gestationalAge', weeks);
    pick('pregnancyTrimester', trimester);
    choose('womanReceivingIpt', 'No');
  };

  it('says the gestational age is not known, then shows a late first contact and the next one', () => {
    enrolled(0);
    loginAs(midwife, 'antenatal-schedule');
    cy.then(() => openForm(woman.patient, 'ANC Initial Visit', 'gestationalAge'));
    schedule('Gestational age at this visit: not known', 'Next contact due: not known without a gestational age.');
    cy.contains('Danger signs are not recorded yet').should('exist');

    typeNumber('gestationalAge', 20);
    // 20 weeks and 1 day.
    pickDate('lmp', on(-141));
    schedule(
      'Gestational age at this visit: 20 weeks, as entered on this form.',
      'ANC visits already recorded in this pregnancy: none.',
      'First contact recorded at 20 weeks (this visit), after the 12-week contact.',
      `Next contact due: 26 weeks, on ${shown(41)}.`,
    );
  });

  it('shows the visit on file, the missed contact and the tetanus dose, and saves the provider\'s own return date', () => {
    let initial: FormSchema;
    let followUp: FormSchema;
    enrolled(106);
    formSchema('ANC Initial Visit').then((schema) => { initial = schema; });
    formSchema('ANC Follow-up Visit').then((schema) => { followUp = schema; });
    // The LMP gives 12 weeks at the first visit, 105 days ago, and 27 weeks today.
    cy.then(() => asAdmin('POST', `${REST}/encounter`, {
      patient: woman.patient, visit: woman.visit, location: woman.location, encounterType: initial.encounterType, form: initial.uuid,
      encounterDatetime: now(-105 * DAY),
      obs: [obs(initial, 'gestationalAge', 12), obs(initial, 'lmp', day(-191)), obs(initial, 'tt1', day(-105))],
    })).its('status').should('eq', 201);

    loginAs(midwife, 'antenatal-schedule');
    cy.then(() => openForm(woman.patient, 'ANC Follow-up Visit', 'gestationalAge'));
    examination(27, '3rd trimester');
    schedule(
      `- ${shown(-105)}, 12 weeks`,
      'No visit recorded here for: 20 weeks',
      `Next contact due: 30 weeks, on ${shown(19)}.`,
    );

    cy.contains('A danger sign needs urgent care and referral.').should('not.exist');
    cy.contains('label', /^Vaginal bleeding$/).scrollIntoView().click();
    cy.contains('A danger sign needs urgent care and referral.').should('exist');

    field('ttRecorded').should(($text) => expect(String($text.val())).to.contain(shown(-105)));
    pickDate('returnDate', on(7));
    pickDate('tt1', on(-50));
    cy.wait(4000);
    refusedWith('Date of TT1 does not match a Td dose already recorded for this patient.');
    pickDate('tt1', on(-105));
    cy.wait(4000);
    saveForm().then((encounter) => savedObs(encounter)).then((rows) => {
      const saved = (id: string) => valueOf(rows.find(({ formFieldPath }) => formFieldPath === `rfe-forms-${id}`));
      expect(String(saved('returnDate')).slice(0, 10), 'return date').to.eq(day(7));
      expect(Number(saved('gestationalAge'))).to.eq(27);
      expect(rows.map(valueOf), 'the danger sign').to.include(answer(followUp, 'ancDangerSigns', 'Vaginal bleeding'));
      expect(rows.some(({ formFieldPath }) => /ancSchedule|ttRecorded|_gate/.test(formFieldPath ?? '')), 'helper text is not saved').to.eq(false);
    });

    // LE-346: the reading is saved where the chart's vitals look for it.
    loginAs(midwife, 'antenatal-schedule');
    cy.then(() => cy.visit(`/openmrs/spa/patient/${woman.patient}/chart/vitals-and-biometrics`));
    cy.contains(/\b120\s*\/\s*80\b/, { timeout: 60000 }).should('exist');
  });
});
