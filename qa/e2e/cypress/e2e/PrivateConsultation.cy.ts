import { answer, type Context, formSchema, obs, patientWithVisit, type FormSchema, saveAs, voidPatient } from '../support/clinical-api';
import { api, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * A private consultation (LE-351): a provider with the additional role records and reads one, and no other role sees
 * it in the chart, in a list, in a total, or on the forms menu. REST and FHIR, no browser.
 */

const FHIR = '/openmrs/ws/fhir2/R4';
const NAME = 'Private Consultation';
const ADDITIONAL = 'Private Consultation Provider';
const run = `${Date.now()}`;
const password = runPassword('Private');
const userFor = (role: string): Auth => ({ username: `e2e-private-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const provider = userFor('provider');

const OTHERS = ['Nurse', 'Midwife', 'Clinician', 'Physician Assistant', 'Facility in-charge', 'Systems Administrator', 'Pharmacist',
  'Lab Technician', 'Registrar', 'Records Officer', 'Finance', 'ICT Auditor', 'National Reporting Officer'];

describe('A private consultation', () => {
  let woman: Context;
  let schema: FormSchema;
  let encounter: string;
  const marker = `QA private ${run}`;
  const answers = () => [
    obs(schema, 'consent_examination', answer(schema, 'consent_examination', 'No')),
    obs(schema, 'care_pep', answer(schema, 'care_pep', 'Offered and declined')),
    obs(schema, 'care_notes', marker),
  ];

  before(() => {
    createUser(provider, ['Nurse', ADDITIONAL]);
    OTHERS.forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1994-07-02').then((context) => { woman = context; });
    formSchema(NAME).then((found) => { schema = found; });
    cy.then(() => saveAs(provider, schema, woman, answers())).then(({ status, body }) => {
      expect(status, JSON.stringify(body?.error?.message ?? '')).to.eq(201);
      encounter = body.uuid;
    });
  });
  after(() => voidPatient(woman?.patient));

  it('is read by the provider who holds the additional role', () => {
    cy.then(() => api(provider, 'GET', `${REST}/encounter/${encounter}?v=full`)).then(({ body }) => {
      expect(body.encounterType.display).to.eq(NAME);
      expect(JSON.stringify(body)).to.include(marker);
    });
    cy.then(() => api(provider, 'GET', `${REST}/liberiaemr/forms?patientUuid=${woman.patient}`))
      .its('body.results').should((forms) => expect(forms.map(({ name }: { name: string }) => name)).to.include(NAME));
  });

  OTHERS.forEach((role) => {
    it(`${role} sees nothing of it and cannot write one`, () => {
      const user = userFor(role);
      cy.then(() => {
        [
          `${REST}/encounter/${encounter}?v=full`,
          `${REST}/encounter?patient=${woman.patient}&v=full`,
          `${REST}/obs?patient=${woman.patient}&v=full`,
          `${REST}/visit/${woman.visit}?v=full`,
          `${REST}/visit?patient=${woman.patient}&v=custom:(uuid,encounters:(uuid,display,encounterType,form,obs:(uuid,display,value)))`,
          `${REST}/liberiaemr/forms?patientUuid=${woman.patient}`,
          `${FHIR}/Encounter/${encounter}`,
          `${FHIR}/Encounter?patient=${woman.patient}`,
          `${FHIR}/Observation?patient=${woman.patient}`,
        ].forEach((url) => {
          api(user, 'GET', url, undefined, false).then(({ body }) => {
            const text = typeof body === 'string' ? body : JSON.stringify(body);
            expect(text, url).not.to.include(NAME);
            expect(text, url).not.to.include(marker);
            // An error may repeat the address that was asked for.
            if (!url.includes(encounter)) expect(text, url).not.to.include(encounter);
          });
        });
        api(user, 'GET', `${FHIR}/Observation?patient=${woman.patient}&_summary=count`, undefined, false)
          .then(({ status, body }) => { if (status === 200) expect(body.total).to.eq(0); });
        saveAs(user, schema, woman, answers()).its('status').should('be.gte', 400);
      });
    });
  });
});
