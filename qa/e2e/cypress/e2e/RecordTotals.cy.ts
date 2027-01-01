import { type Context, formSchema, obs, patientWithVisit, questionsOf, saveAs, savedObs, voidPatient } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * The totals, pages, and links of FHIR searches, and the totalCount of REST, for each role that works with the
 * chart (LE-678): they hold what the role may read, and every record in them can be opened.
 */

const FHIR = '/openmrs/ws/fhir2/R4';
const run = `${Date.now()}`;
const password = runPassword('Counts');
const userFor = (role: string): Auth => ({ username: `e2e-counts-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

const FORMS = {
  consultation: 'OPD Consultation Form',
  triage: 'Triage Form',
  screening: 'Cervical and Breast Cancer Screening',
  srh: 'SRH Visit',
};
type Kind = keyof typeof FORMS;

// What roles-common.csv and the encounter types give each role. The Physician Assistant reads vitals, not triage encounters.
const READERS: Array<{ role: string; encounters: Array<Kind>; observations: Array<Kind> }> = [
  { role: 'Nurse', encounters: ['consultation', 'triage', 'screening', 'srh'], observations: ['consultation', 'triage', 'screening', 'srh'] },
  { role: 'Midwife', encounters: ['triage', 'screening'], observations: ['triage', 'screening'] },
  { role: 'Lab Technician', encounters: ['triage'], observations: ['triage'] },
  { role: 'Clinician', encounters: ['consultation', 'triage', 'screening'], observations: ['consultation', 'triage', 'screening'] },
  { role: 'Physician Assistant', encounters: ['consultation', 'srh'], observations: ['consultation', 'triage', 'srh'] },
];

type Entry = { resource?: { id: string; resourceType: string } };
type Bundle = { total?: number; entry?: Array<Entry>; link?: Array<{ relation: string; url: string }> };

/** Every page, by the links that the server gives. */
const pages = (user: Auth, url: string, before: Array<Bundle> = []): Cypress.Chainable<Array<Bundle>> =>
  api(user, 'GET', url).then(({ body }) => {
    const found = [...before, body as Bundle];
    expect(found.length, 'pages').to.be.lessThan(50);
    const next = (body as Bundle).link?.find(({ relation }) => relation === 'next')?.url;
    return next ? pages(user, `${FHIR}${next.slice(next.indexOf('?'))}`, found) : cy.wrap(found, { log: false });
  });

describe('Totals and pages hold what the role reads', () => {
  let woman: Context;
  const encounters = {} as Record<Kind, string>;
  const observations = {} as Record<Kind, Array<string>>;

  before(() => {
    READERS.forEach(({ role }) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1990-03-14').then((context) => { woman = context; });
    (Object.keys(FORMS) as Array<Kind>).forEach((kind) => {
      formSchema(FORMS[kind]).then((schema) => {
        const values: Partial<Record<Kind, [string, unknown]>> = { consultation: ['presentingComplaint', 'QA complaint'], triage: ['temp', 37.5] };
        const coded = questionsOf(schema).find((item) => item.type === 'obs' && item.questionOptions.answers?.length);
        const [question, value] = values[kind] ?? [coded!.id, coded!.questionOptions.answers![0].concept];
        saveAs(userFor('Nurse'), schema, woman, [obs(schema, question, value)]).then(({ status, body }) => {
          expect(status, `${kind}: ${JSON.stringify(body?.error?.message ?? '')}`).to.eq(201);
          encounters[kind] = body.uuid;
          savedObs(body.uuid).then((rows) => { observations[kind] = rows.map(({ uuid }) => uuid); });
        });
      });
    });
  });
  after(() => voidPatient(woman?.patient));

  READERS.forEach((reader) => {
    const user = userFor(reader.role);
    const expected = {
      Encounter: () => reader.encounters.map((kind) => encounters[kind]),
      Observation: () => reader.observations.flatMap((kind) => observations[kind]),
    };

    (['Encounter', 'Observation'] as const).forEach((resource) => {
      it(`${reader.role}: FHIR ${resource}`, () => {
        // FHIR lists a visit as an Encounter too, unless the search names the tag. Users outside the matrix are given it.
        const search = () => `${FHIR}/${resource}?patient=${woman.patient}` +
          (resource === 'Encounter' ? `&_tag=${encodeURIComponent('http://fhir.openmrs.org/ext/encounter-tag|encounter')}` : '');
        cy.then(() => pages(user, `${search()}&_count=2`)).then((found) => {
          const ids = found.flatMap(({ entry }) => (entry ?? []).map((item) => item.resource?.id));
          expect(ids, 'each record once, over all pages').to.have.members(expected[resource]());
          expect(ids).to.have.length(expected[resource]().length);
          found.forEach(({ total }) => expect(total, 'the total on each page').to.eq(ids.length));
          found.slice(0, -1).forEach(({ entry }) => expect(entry, 'a page before the last is full').to.have.length(2));
          ids.forEach((id) => api(user, 'GET', `${FHIR}/${resource}/${id}`).its('body.id').should('eq', id));
        });
        ['&_summary=count', '&_count=0'].forEach((count) => {
          cy.then(() => api(user, 'GET', `${search()}${count}`)).then(({ body }) => {
            expect(body.total, count).to.eq(expected[resource]().length);
            expect(body.entry ?? [], count).to.deep.eq([]);
          });
        });
      });
    });

    it(`${reader.role}: REST totalCount`, () => {
      ([['encounter', expected.Encounter], ['obs', expected.Observation]] as const).forEach(([resource, uuids]) => {
        cy.then(() => api(user, 'GET', `${REST}/${resource}?patient=${woman.patient}&totalCount=true&limit=1&v=custom:(uuid)`))
          .its('body.totalCount').should((total) => expect(total, resource).to.eq(uuids().length));
      });
    });
  });

  it('a search names one patient, and the pages keep their lists (LE-699)', () => {
    const statusOf = (role: string, method: string, url: string) => api(userFor(role), method, url, undefined, false).its('status');
    READERS.forEach(({ role }) => {
      ['Observation', 'Encounter', 'Condition', 'ServiceRequest', 'DiagnosticReport', 'MedicationDispense', 'MedicationRequest?code=a',
        'Observation?patient.name=a', 'Patient?_revinclude=Observation:patient'].forEach((search) =>
        statusOf(role, 'GET', `${FHIR}/${search}`).should('eq', 403));
      statusOf(role, 'POST', `${FHIR}/Observation/_search`).should('eq', 403);
      ['obs', 'obs?q=E2E', 'encounter?q=E2E', 'order', 'visit?v=full'].forEach((search) => statusOf(role, 'GET', `${REST}/${search}`).should('eq', 403));
      const visits = '&v=custom:(uuid,encounters:(encounterDatetime,obs:(uuid,concept:(uuid,display),value)))&limit=1';
      statusOf(role, 'GET', `${REST}/visit?includeInactive=false${visits}`).should('eq', 200);
      statusOf(role, 'GET', `${REST}/visit?includeInactive=true${visits}`).should('eq', 403);
      statusOf(role, 'GET', `${REST}/queue-entry?isEnded=false&limit=1&v=custom:(uuid,visit:(uuid,encounters:(uuid,diagnoses,obs)))`).should('eq', 200);
    });
    statusOf('Lab Technician', 'GET', `${REST}/order?orderTypes=52a447d3-a64a-11e3-9aeb-50e549534c5e&v=custom:(uuid,encounter:(uuid,display))` +
      '&activatedOnOrAfterDate=2026-01-01T00:00:00.000Z&limit=1').should('eq', 200);
    statusOf('Nurse', 'GET', `${FHIR}/MedicationRequest?_revinclude=MedicationDispense:prescription&_getpagesoffset=0&_count=1`).should('eq', 200);
  });

  it('gives an administrator every record, visits included', () => {
    cy.then(() => asAdmin('GET', `${FHIR}/Encounter?patient=${woman.patient}&_count=50`)).then(({ body }) => {
      const ids = (body as Bundle).entry!.map(({ resource }) => resource?.id);
      expect(ids).to.include.members([woman.visit, ...Object.values(encounters)]);
      expect(body.total).to.eq(ids.length);
    });
  });

  it('describes the FHIR server to a visitor and to every user, as JSON and as XML', () => {
    const describes = (options: Partial<Cypress.RequestOptions>) => {
      ['json', 'xml'].forEach((format) => {
        cy.clearCookie('JSESSIONID');
        cy.request({ url: `${FHIR}/metadata?_format=${format}`, ...options }).then(({ status, body }) => {
          expect(status).to.eq(200);
          expect(typeof body === 'string' ? body : JSON.stringify(body), format).to.include('CapabilityStatement');
        });
      });
    };
    describes({});
    READERS.forEach(({ role }) => describes({ auth: userFor(role) }));
  });
});
