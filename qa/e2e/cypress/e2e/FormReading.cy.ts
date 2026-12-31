import {
  type Context, formSchema, type FormSchema, now, obs, patientWithVisit, saveAs, savedObs, voidPatient,
} from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * What the Physician Assistant and the Facility in-charge read when the chart opens a form, asked over HTTP
 * with the requests of the form engine and of the vitals widget (LE-662, LE-645). Both read the answers of the
 * encounters in their modules. The Physician Assistant also reads the vitals. Neither reads anything else.
 */

const FHIR = '/openmrs/ws/fhir2/R4';
/** `encounterRepresentation` of the pinned form engine. */
const ENGINE =
  'custom:(uuid,encounterDatetime,encounterType:(uuid,name,description),location:(uuid,name),' +
  'patient:(uuid,display),encounterProviders:(uuid,provider:(uuid,name),encounterRole:(uuid,name)),' +
  'orders:(uuid,display,concept:(uuid,display),voided),' +
  'diagnoses:(uuid,certainty,condition,formFieldPath,formFieldNamespace,display,rank,voided,diagnosis:(coded:(uuid,display))),' +
  'obs:(uuid,obsDatetime,comment,voided,groupMembers,formFieldNamespace,formFieldPath,concept:(uuid,name:(uuid,name)),value:(uuid,name:(uuid,name),' +
  'names:(uuid,conceptNameType,name))))';

const run = `${Date.now()}`;
const password = runPassword('Reads');
const userFor = (role: string): Auth => ({ username: `e2e-reads-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

// `outside` is a form of a module that the role does not hold; the Facility in-charge holds them all.
const READERS = [
  { role: 'Physician Assistant', vitals: true, outside: true },
  { role: 'Facility in-charge', vitals: false, outside: false },
];

type Row = { uuid: string };
type Bundle = { total?: number; entry?: Array<{ resource: { id: string } }> };
const uuids = (rows?: Array<Row>) => (rows ?? []).map(({ uuid }) => uuid);
const ids = (bundle: Bundle) => (bundle.entry ?? []).map(({ resource }) => resource.id);

describe('Reading what the forms saved, as the roles that open them', () => {
  let woman: Context;
  let consultation: FormSchema;
  const saved: Record<'consultation' | 'screening' | 'triage', string> = { consultation: '', screening: '', triage: '' };
  const answers: Record<string, Array<string>> = {};

  before(() => {
    [...READERS.map(({ role }) => role), 'Nurse', 'Pharmacist'].forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1988-11-02').then((context) => { woman = context; });
    const store = (key: keyof typeof saved, name: string, question: string, value: unknown) =>
      formSchema(name).then((schema) => {
        if (key === 'consultation') consultation = schema;
        saveAs(userFor('Nurse'), schema, woman, [obs(schema, question, value)]).then(({ status, body }) => {
          expect(status, `${name}: ${JSON.stringify(body?.error?.message ?? '')}`).to.eq(201);
          saved[key] = body.uuid;
          savedObs(body.uuid).then((rows) => { answers[key] = uuids(rows); });
        });
      });
    store('consultation', 'OPD Consultation Form', 'presentingComplaint', 'QA complaint');
    store('triage', 'Triage Form', 'temp', 37.5);
    // Family Planning owns it, which the Physician Assistant does not hold.
    formSchema('Cervical and Breast Cancer Screening').then((schema) => {
      const questions = schema.pages.flatMap((page) => (page.sections ?? []).flatMap((section) => section.questions));
      const coded = questions.find((item) => item.type === 'obs' && item.questionOptions.answers?.length)!;
      store('screening', schema.name, coded.id, coded.questionOptions.answers![0].concept);
    });
  });
  after(() => voidPatient(woman?.patient));

  READERS.forEach(({ role, vitals, outside }) => {
    describe(role, () => {
      const user = userFor(role);

      it('is answered every request the form engine makes before it shows a form', () => {
        api(user, 'GET', `${REST}/encounterrole?v=custom:(uuid,display,name)`).its('body.results').should('have.length.greaterThan', 0);
        cy.then(() => api(user, 'GET', `${REST}/o3/forms/${consultation.uuid}`)).its('status').should('eq', 200);
        cy.then(() => api(user, 'GET', `${REST}/programenrollment?patient=${woman.patient}&v=custom:(uuid,display)`)).its('status').should('eq', 200);
        cy.then(() => api(user, 'GET', `${FHIR}/Encounter?patient=${woman.patient}&_sort=-date&_count=1&type=${consultation.encounterType as string}`))
          .then(({ body }) => expect(ids(body), 'the previous encounter').to.deep.eq([saved.consultation]));
      });

      it('reads the saved answers in the encounter and in the visit', () => {
        cy.then(() => api(user, 'GET', `${REST}/encounter/${saved.consultation}?v=${ENGINE}`)).then(({ body }) => {
          expect(uuids(body.obs)).to.deep.eq(answers.consultation);
          expect([body.orders, body.diagnoses], 'lists, although empty').to.deep.eq([[], []]);
        });
        cy.then(() => api(user, 'GET', `${REST}/visit/${woman.visit}?v=custom:(uuid,encounters:(uuid,encounterType:(uuid),obs:(uuid)))`)).then(({ body }) => {
          const listed = body.encounters as Array<{ uuid: string; obs: Array<Row> }>;
          expect(uuids(listed.find(({ uuid }) => uuid === saved.consultation)?.obs)).to.deep.eq(answers.consultation);
          expect(uuids(listed).includes(saved.screening), 'the screening').to.eq(!outside);
          expect(uuids(listed), 'triage belongs to no module').not.to.include(saved.triage);
        });
      });

      it('saves a form and is answered with what was saved', () => {
        cy.then(() => api(user, 'POST', `${REST}/encounter?v=${ENGINE}`, {
          patient: woman.patient, visit: woman.visit, location: woman.location, encounterType: consultation.encounterType as string,
          form: consultation.uuid, encounterDatetime: now(-15), obs: [obs(consultation, 'presentingComplaint', 'QA follow-up')],
        } as Cypress.RequestBody, false)).then(({ status, body }) => {
          expect(status, JSON.stringify(body?.error?.message ?? '')).to.eq(201);
          expect(body.obs).to.have.length(1);
          expect(body.orders, 'the engine reads this list after a save').to.deep.eq([]);
          asAdmin('DELETE', `${REST}/encounter/${body.uuid}?reason=e2e-cleanup`);
        });
      });

      it(vitals ? 'reads the vitals' : 'does not read the vitals', () => {
        cy.then(() => api(user, 'GET', `${REST}/obs?patient=${woman.patient}&v=custom:(uuid)&limit=100`)).then(({ body }) =>
          expect(uuids(body.results).includes(answers.triage[0])).to.eq(vitals));
        cy.then(() => api(user, 'GET', `${FHIR}/Observation?subject:Patient=${woman.patient}&_summary=data&_sort=-date&_count=100`, undefined, false))
          .then(({ status, body }) => {
            if (!vitals) { expect(status).to.be.at.least(400); return; }
            expect(status).to.eq(200);
            expect(ids(body)).to.include.members([...answers.triage, ...answers.consultation]);
          });
      });

      it('is answered in full when the chart asks for the visit many times at once', () => {
        const url = () => `${REST}/visit/${woman.visit}?v=custom:(uuid,encounters:(uuid,obs:(uuid)))`;
        loginAs(user, 'form-reading');
        cy.visit('/openmrs/spa/home');
        cy.window().then({ timeout: 120000 }, (page) => {
          const ask = (address: string) =>
            page.fetch(address, { headers: { Accept: 'application/json' }, credentials: 'same-origin' }).then((answer) => answer.json());
          const other = `${REST}/encounter?patient=${woman.patient}&v=default&limit=50`;
          const round = () => Promise.all(Array.from({ length: 6 }, () => [ask(url()), ask(other)]).flat()).then((all) => all.filter((_, index) => index % 2 === 0));
          return round().then((first) => round().then((second) => [...first, ...second]));
        }).then((visits) => {
          visits.forEach((visit: { encounters?: Array<{ uuid: string; obs?: Array<Row> }> }, index: number) => {
            const encounter = (visit.encounters ?? []).find(({ uuid }) => uuid === saved.consultation);
            expect(uuids(encounter?.obs), `answer ${index + 1}`).to.deep.eq(answers.consultation);
          });
        });
      });

      it('cannot record vitals', () => {
        formSchema('Triage Form').then((triage) =>
          saveAs(user, triage, woman, [obs(triage, 'temp', 38)]).its('status').should('be.at.least', 400));
      });
    });
  });

  it('gives the Physician Assistant no answer, and no count, of a record outside the role\'s modules', () => {
    const user = userFor('Physician Assistant');
    const holds = (body: unknown) => {
      const text = JSON.stringify(body ?? '');
      return [saved.screening, ...answers.screening].some((uuid) => text.includes(uuid));
    };
    cy.then(() => {
      const observations = `patient=${woman.patient}`;
      const paths = [
        `${REST}/encounter?patient=${woman.patient}&v=full&limit=100`, `${REST}/visit?patient=${woman.patient}&v=full`,
        `${REST}/obs?patient=${woman.patient}&v=full&limit=100`,
        `${FHIR}/Encounter?patient=${woman.patient}&_count=100`, `${FHIR}/Observation?${observations}&_count=100`,
      ];
      paths.forEach((path) => {
        asAdmin('GET', path).then(({ body }) => expect(holds(body), `an administrator finds it at ${path}`).to.eq(true));
        api(user, 'GET', path).then(({ body }) => expect(holds(body), path).to.eq(false));
      });
      asAdmin('GET', `${REST}/obs/${answers.screening[0]}?v=custom:(concept:(uuid))`).then(({ body }) =>
        api(user, 'GET', `${FHIR}/Observation?${observations}&code=${body.concept.uuid}`).then(({ body: bundle }) =>
          expect([bundle.total, ids(bundle)]).to.deep.eq([0, []])));
    });
  });

  it('refuses a custom representation that is a path through a record, for every role', () => {
    ['Physician Assistant', 'Facility in-charge', 'Nurse', 'Pharmacist'].forEach((role) => {
      cy.then(() => [
        `${REST}/visit/${woman.visit}?v=custom:(uuid,nonVoidedEncounters%5B0%5D.diagnoses:(display))`,
        `${REST}/visit/${woman.visit}?v=custom:(nonVoidedEncounters%5B0%5D.encounterType.name)`,
        `${REST}/encounter/${saved.consultation}?v=custom:(uuid,visit:(nonVoidedEncounters%5B0%5D.diagnoses:(display)))`,
      ].forEach((path) => api(userFor(role), 'GET', path, undefined, false).its('status').should('eq', 400)));
    });
  });

  it('changes nothing for the Pharmacist', () => {
    api(userFor('Pharmacist'), 'GET', `${REST}/encounterrole?v=custom:(uuid)`, undefined, false).its('status').should('eq', 403);
  });
});
