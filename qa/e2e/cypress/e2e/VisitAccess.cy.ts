import {
  answer, byName, type Context, formSchema, type FormSchema, now, obs, type ObsPayload, patientWithVisit, saveAs, savedObs, voidPatient,
} from '../support/clinical-api';
import { admin, api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * Who can read, write and be offered a visit, asked over HTTP as the real roles.
 *
 * - LE-657, LE-660: an HIV visit names a view privilege. A role without it must not see the visit, or an
 *   observation of it, on any path that serves encounters; a visit that names none is served as before.
 * - LE-662: the Physician Assistant and the Facility in-charge record antenatal visits, but do not enrol.
 */

const FHIR = '/openmrs/ws/fhir2/R4';
const HOLDERS = ['Nurse', 'Physician Assistant', 'Facility in-charge'];
// Each of these holds Get Encounters, so only the view privilege stands between it and the visit.
const OTHERS = ['Midwife', 'Clinician', 'Pharmacist', 'Lab Technician', 'Records Officer'];

const run = `${Date.now()}`;
const password = runPassword('Access');
const userFor = (role: string): Auth => ({ username: `e2e-access-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

before(() => [...HOLDERS, ...OTHERS].forEach((role) => createUser(userFor(role), [role])));

describe('A visit whose type names a view privilege (LE-657, LE-660)', () => {
  let woman: Context;
  let hiv: FormSchema;
  let hidden: string;
  let hiddenObs: Array<string>;
  let open: string;

  const hivAnswers = (): Array<ObsPayload> => [
    obs(hiv, 'consent', answer(hiv, 'consent', 'Yes')),
    obs(hiv, 'test_reason', answer(hiv, 'test_reason', 'Client asked for a test')),
    obs(hiv, 'test_result', answer(hiv, 'test_result', 'Negative')),
  ];

  before(() => {
    patientWithVisit('F', '1991-06-17').then((context) => { woman = context; });
    formSchema('HIV Testing').then((schema) => { hiv = schema; });
    cy.then(() => saveAs(userFor('Nurse'), hiv, woman, hivAnswers())).then(({ status, body }) => {
      expect(status, 'the Nurse records the test').to.eq(201);
      hidden = body.uuid;
      savedObs(hidden).then((rows) => { hiddenObs = rows.map(({ uuid }) => uuid); });
    });
    formSchema('Triage Form').then((triage) =>
      saveAs(userFor('Nurse'), triage, woman, [obs(triage, 'temp', 37)]).then(({ status, body }) => {
        expect(status, 'triage').to.eq(201);
        open = body.uuid;
      }));
  });
  after(() => voidPatient(woman?.patient));

  /** Lists that hold both visits. `names` says what an administrator finds there, so a wrong address cannot pass. */
  const lists = (): Array<{ url: string; names: 'visit' | 'observation' }> => [
    { url: `${REST}/encounter?patient=${woman.patient}&v=custom:(uuid,encounterType:(name),obs:(uuid,value))&limit=100`, names: 'visit' },
    { url: `${REST}/visit/${woman.visit}?v=custom:(uuid,encounters:(uuid,encounterType:(name),obs:(uuid,display)))`, names: 'visit' },
    { url: `${REST}/visit?patient=${woman.patient}&v=custom:(uuid,encounters:(uuid,obs:(uuid,display)))`, names: 'visit' },
    { url: `${REST}/obs?patient=${woman.patient}&v=custom:(uuid,display,encounter:(uuid))&limit=100`, names: 'observation' },
    { url: `${FHIR}/Encounter?patient=${woman.patient}&_count=100`, names: 'visit' },
    { url: `${FHIR}/Observation?patient=${woman.patient}&_count=100`, names: 'observation' },
  ];
  const found = (body: unknown) => {
    const text = typeof body === 'string' ? body : JSON.stringify(body);
    return { hidden: text.includes(hidden) || hiddenObs.some((uuid) => text.includes(uuid)), open: text.includes(open) };
  };

  it('is on every list for an administrator, so the checks below look in the right places', () => {
    cy.wrap(null).then(() => lists().forEach(({ url, names }) =>
      asAdmin('GET', url).then(({ body }) => {
        const text = JSON.stringify(body);
        expect(names === 'visit' ? text.includes(hidden) : hiddenObs.some((uuid) => text.includes(uuid)), url).to.eq(true);
      })));
  });

  HOLDERS.forEach((role) => {
    it(`is read by the ${role}`, () => {
      const user = userFor(role);
      cy.then(() => api(user, 'GET', `${REST}/encounter/${hidden}?v=custom:(uuid,obs:(uuid))`)).then(({ body }) => {
        expect(body.uuid).to.eq(hidden);
        expect(body.obs.map((row: { uuid: string }) => row.uuid).sort(), 'its answers').to.deep.eq([...hiddenObs].sort());
      });
      cy.then(() => api(user, 'GET', lists()[0].url)).then(({ body }) => expect(found(body).hidden, 'on the list').to.eq(true));
      cy.then(() => api(user, 'GET', lists()[1].url)).then(({ body }) => expect(found(body).hidden, 'in the visit').to.eq(true));
    });
  });

  OTHERS.forEach((role) => {
    it(`is hidden from the ${role} on every path, and other visits are not`, () => {
      const user = userFor(role);
      cy.then(() => {
        lists().forEach(({ url }) =>
          api(user, 'GET', url, undefined, false).then(({ status, body }) => {
            if (url.startsWith(REST)) expect(status, url).to.be.lessThan(500);
            expect(found(body).hidden, `${url} shows the visit`).to.eq(false);
          }));
        [`${REST}/encounter/${hidden}?v=full`, `${REST}/obs/${hiddenObs[0]}?v=full`, `${FHIR}/Encounter/${hidden}`, `${FHIR}/Observation/${hiddenObs[0]}`]
          .forEach((url) =>
            api(user, 'GET', url, undefined, false).then(({ status, body }) => {
              // The body of a refusal may repeat the address, so look for what the record holds.
              const text = JSON.stringify(body ?? '');
              expect(status < 300 && (text.includes(hidden) || text.includes(hiddenObs[0])), `${url} answers ${status}`).to.eq(false);
            }));
        api(user, 'GET', lists()[0].url).then(({ body }) => expect(found(body).open, 'the triage visit is still listed').to.eq(true));
      });
    });
  });

  it('cannot be written by the Clinician or the Midwife, and is not offered to the Midwife', () => {
    const stored = () => asAdmin('GET', `${REST}/encounter?patient=${woman.patient}&v=custom:(uuid)&limit=100`).its('body.results.length');
    cy.then(stored).then((before) => {
      ['Clinician', 'Midwife'].forEach((role) =>
        saveAs(userFor(role), hiv, woman, hivAnswers()).its('status').should('be.within', 400, 499));
      stored().should('eq', before);
    });
    const offered = (role: string) =>
      api(userFor(role), 'GET', `${REST}/liberiaemr/forms?patientUuid=${woman.patient}`)
        .then(({ body }) => (body.results as Array<{ name: string }>).map(({ name }) => name).filter((name) => /^HIV/.test(name)).sort());
    cy.then(() => offered('Nurse')).should('deep.eq', ['HIV Care Visit', 'HIV Testing']);
    cy.then(() => offered('Midwife')).should('deep.eq', []);
  });
});

describe('Antenatal visits by the Physician Assistant and the Facility in-charge (LE-662)', () => {
  ['Physician Assistant', 'Facility in-charge'].forEach((role) => {
    describe(role, () => {
      let woman: Context;
      let initial: FormSchema;
      let followUp: FormSchema;
      let programme: string;
      let nutrition: string;
      let enrolment: string;

      before(() => {
        patientWithVisit('F', '1997-09-09').then((context) => { woman = context; });
        formSchema('ANC Initial Visit').then((schema) => { initial = schema; });
        formSchema('ANC Follow-up Visit').then((schema) => { followUp = schema; });
        asAdmin('GET', `${REST}/program?v=custom:(uuid,name)&limit=100`).then(({ body }) => {
          programme = byName(body.results, 'Antenatal Care');
          nutrition = byName(body.results, 'Nutrition Treatment');
        });
      });
      after(() => voidPatient(woman?.patient));

      const offered = () =>
        api(userFor(role), 'GET', `${REST}/liberiaemr/forms?patientUuid=${woman.patient}`)
          .then(({ body }) => (body.results as Array<{ name: string }>).map(({ name }) => name).filter((name) => /^(ANC|Nutrition)/.test(name)).sort());

      it('is offered no antenatal form before the woman is enrolled, and cannot enrol her', () => {
        cy.then(offered).should('deep.eq', []);
        cy.then(() => api(userFor(role), 'POST', `${REST}/programenrollment`, {
          patient: woman.patient, program: programme, dateEnrolled: now(-60),
        }, false)).its('status').should('be.within', 400, 499);
        cy.then(() => asAdmin('GET', `${REST}/programenrollment?patient=${woman.patient}&v=custom:(uuid)`)).its('body.results').should('have.length', 0);
      });

      it('sees the enrolment, records the first visit and then a follow-up', () => {
        cy.then(() => asAdmin('POST', `${REST}/programenrollment`, { patient: woman.patient, program: programme, dateEnrolled: now(-90), location: woman.location }))
          .then(({ body }) => { enrolment = body.uuid; });
        cy.then(() => api(userFor(role), 'GET', `${REST}/programenrollment?patient=${woman.patient}&v=custom:(uuid)`))
          .then(({ body }) => expect(body.results.map((row: { uuid: string }) => row.uuid)).to.deep.eq([enrolment]));

        cy.then(offered).should('deep.eq', ['ANC Initial Visit']);
        cy.then(() => saveAs(userFor(role), initial, woman, [obs(initial, 'gravida', 1), obs(initial, 'gestationalAge', 12)])).its('status').should('eq', 201);
        cy.then(offered).should('deep.eq', ['ANC Follow-up Visit']);
        cy.then(() => saveAs(userFor(role), followUp, woman, [obs(followUp, 'gestationalAge', 20)])).its('status').should('eq', 201);
        cy.then(() => asAdmin('GET', `${REST}/encounter?patient=${woman.patient}&v=custom:(encounterType:(uuid))`)).then(({ body }) =>
          expect(body.results.map((row: { encounterType: { uuid: string } }) => row.encounterType.uuid).sort())
            .to.deep.eq([initial.encounterType, followUp.encounterType].sort()));
      });

      it('cannot end the enrolment, and is not offered the nutrition forms, whose save changes one', () => {
        cy.then(() => api(userFor(role), 'POST', `${REST}/programenrollment/${enrolment}`, { dateCompleted: now(-1) }, false))
          .its('status').should('be.within', 400, 499);
        cy.then(() => asAdmin('GET', `${REST}/programenrollment/${enrolment}?v=custom:(dateCompleted)`)).its('body.dateCompleted').should('eq', null);
        cy.then(() => asAdmin('POST', `${REST}/programenrollment`, { patient: woman.patient, program: nutrition, dateEnrolled: now(-60) }));
        cy.then(offered).should('deep.eq', ['ANC Follow-up Visit']);
      });
    });
  });

  it('shows the Physician Assistant the form in the chart', () => {
    let woman: Context;
    patientWithVisit('F', '1995-02-20').then((context) => { woman = context; });
    cy.then(() => asAdmin('GET', `${REST}/program?v=custom:(uuid,name)&limit=100`)).then(({ body }) =>
      asAdmin('POST', `${REST}/programenrollment`, { patient: woman.patient, program: byName(body.results, 'Antenatal Care'), dateEnrolled: now(-90) }));
    loginAs(userFor('Physician Assistant'), 'visit-access');
    cy.then(() => cy.visit(`/openmrs/spa/patient/${woman.patient}/chart/patient-summary`));
    cy.get('button[aria-label="Clinical forms"]', { timeout: 60000 }).should('be.visible').click();
    cy.contains('a.cds--link', /^ANC Initial Visit$/, { timeout: 60000 }).scrollIntoView().click();
    cy.get('#gestationalAge', { timeout: 60000 }).scrollIntoView().should('be.enabled');
    cy.then(() => voidPatient(woman.patient));
  });
});
