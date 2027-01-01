import { api, asAdmin, type Auth, REST } from './users';

/**
 * Synthetic patients, form metadata and encounters over REST, for the specs that check what the
 * server stores (ClinicalFormsApi, RepeatingRows, RoleWorkflows, Billing, Appointments).
 * Everything is looked up by name or read from the form itself: no UUID is written here.
 */

export type Question = {
  id: string;
  label?: string;
  type: string;
  required?: boolean | string;
  questionOptions: {
    rendering?: string;
    concept?: string;
    min?: string | number;
    max?: string | number;
    answers?: Array<{ concept: string; label: string }>;
  };
  questions?: Array<Question>;
};

export type FormSchema = {
  uuid: string;
  name: string;
  version: string;
  encounterType: string | { uuid: string };
  pages: Array<{ sections?: Array<{ questions: Array<Question> }> }>;
};

export type ObsPayload = {
  concept: string;
  value?: unknown;
  formFieldNamespace?: string;
  formFieldPath?: string;
  groupMembers?: Array<ObsPayload>;
};

export type Context = { patient: string; visit: string; location: string };

type Named = { uuid: string; name?: string; display?: string };

export const byName = (results: Array<Named>, name: string) => {
  const matches = results.filter((row) => (row.name ?? row.display) === name);
  expect(matches, `exactly one "${name}"`).to.have.length(1);
  return matches[0].uuid;
};

/** OpenMRS answers with whole seconds; a few seconds back keeps an encounter inside its visit. */
export const now = (offsetSeconds = 0) =>
  new Date(Date.now() + offsetSeconds * 1000).toISOString().replace(/\.\d+Z$/, '.000+0000');

export const day = (offsetDays = 0) => {
  const date = new Date(Date.now() + offsetDays * 86400000);
  return date.toISOString().slice(0, 10);
};

/** A synthetic patient with an active visit at a location tagged for login, begun this many seconds ago. */
export const patientWithVisit = (gender: 'M' | 'F', birthdate: string, begunSecondsAgo = 120): Cypress.Chainable<Context> => {
  const found: Record<string, string> = {};
  const identifiers: Array<Record<string, unknown>> = [];
  asAdmin('GET', `${REST}/location?tag=Login%20Location&v=custom:(uuid,name)&limit=100`).then(({ body }) => {
    const opd = body.results.find((row: Named) => /OPD/.test(row.name ?? '')) ?? body.results[0];
    found.location = opd.uuid;
  });
  asAdmin('GET', `${REST}/patientidentifiertype?v=custom:(uuid,name)&limit=50`).then(({ body }) => {
    found.openmrsId = byName(body.results, 'OpenMRS ID');
    found.mohId = byName(body.results, 'MOH Health Record Number');
  });
  asAdmin('GET', `${REST}/idgen/identifiersource?v=custom:(uuid,name)&limit=50`).then(({ body }) => {
    found.openmrsSource = byName(body.results, 'Generator for OpenMRS ID');
    found.mohSource = byName(body.results, 'MOH ID Gen');
  });
  asAdmin('GET', `${REST}/visittype?v=custom:(uuid,name)&limit=50`).then(({ body }) => {
    found.visitType = body.results[0].uuid;
  });
  [
    { source: 'openmrsSource', type: 'openmrsId', preferred: true },
    { source: 'mohSource', type: 'mohId', preferred: false },
  ].forEach(({ source, type, preferred }) => {
    cy.then(() =>
      asAdmin('POST', `${REST}/idgen/identifiersource/${found[source]}/identifier`, { comment: 'E2E' }).then(({ body }) => {
        identifiers.push({
          identifier: body.identifier,
          identifierType: found[type],
          location: found.location,
          preferred,
        });
      }),
    );
  });
  cy.then(() =>
    asAdmin('POST', `${REST}/patient`, {
      person: {
        names: [{ givenName: 'Synthetic', familyName: `Clinical${Cypress._.sample('ABCDEFGHJKLMNP'.split(''))}` }],
        gender,
        birthdate,
      },
      identifiers,
    }).then(({ body }) => {
      found.patient = body.uuid;
    }),
  );
  return cy.then(() =>
    asAdmin('POST', `${REST}/visit`, {
      patient: found.patient,
      visitType: found.visitType,
      location: found.location,
      startDatetime: now(-begunSecondsAgo),
    }).then(({ body }) => ({ patient: found.patient, visit: body.uuid as string, location: found.location })),
  );
};

export const voidPatient = (patient?: string) => {
  if (patient) {
    asAdmin('DELETE', `${REST}/patient/${patient}?reason=e2e-cleanup`);
  }
};

/** The one published, unretired form of this name, as the form engine loads it. */
export const formSchema = (name: string): Cypress.Chainable<FormSchema> =>
  asAdmin('GET', `${REST}/form?q=${encodeURIComponent(name)}&v=custom:(uuid,name,version,published,retired,encounterType:(uuid))&limit=100`)
    .then(({ body }) => {
      const live = body.results.filter(
        (form: { name: string; published: boolean; retired: boolean }) =>
          form.name === name && form.published && !form.retired,
      );
      expect(live, `one live version of "${name}"`).to.have.length(1);
      return asAdmin('GET', `${REST}/o3/forms/${live[0].uuid}`).then(({ body: schema }) => ({
        ...schema,
        uuid: live[0].uuid,
        name,
        version: live[0].version,
        encounterType: live[0].encounterType.uuid,
      }));
    });

export const questionsOf = (schema: FormSchema): Array<Question> =>
  schema.pages.flatMap((page) => (page.sections ?? []).flatMap((section) => section.questions));

export const flatten = (questions: Array<Question>): Array<Question> =>
  questions.flatMap((question) => [question, ...flatten(question.questions ?? [])]);

export const question = (schema: FormSchema, id: string) => {
  const match = flatten(questionsOf(schema)).find((candidate) => candidate.id === id);
  expect(match, `question ${id} on ${schema.name}`).to.exist;
  return match!;
};

export const answer = (schema: FormSchema, id: string, label: string) => {
  const match = question(schema, id).questionOptions.answers?.find((candidate) => candidate.label === label);
  expect(match, `answer "${label}" of ${id}`).to.exist;
  return match!.concept;
};

/** One observation as the form engine sends it. `row` numbers a repeated group: 0 is the first. */
export const obs = (schema: FormSchema, id: string, value: unknown, row = 0): ObsPayload => ({
  concept: question(schema, id).questionOptions.concept!,
  value,
  formFieldNamespace: 'rfe-forms',
  formFieldPath: `rfe-forms-${id}${row ? `_${row}` : ''}`,
});

export const encounterPayload = (schema: FormSchema, context: Context, observations: Array<ObsPayload>) => ({
  patient: context.patient,
  visit: context.visit,
  location: context.location,
  encounterType: schema.encounterType,
  form: schema.uuid,
  encounterDatetime: now(-30),
  obs: observations,
});

/** Saves as this user; `failOnStatusCode` false, so a refusal can be asserted. */
export const saveAs = (user: Auth, schema: FormSchema, context: Context, observations: Array<ObsPayload>) =>
  api(user, 'POST', `${REST}/encounter`, encounterPayload(schema, context, observations), false);

export type SavedObs = {
  uuid: string;
  concept: { uuid: string };
  value: unknown;
  formFieldPath: string | null;
  groupMembers: Array<SavedObs> | null;
};

const member = 'uuid,voided,concept:(uuid),value,formFieldPath';

/** Every unvoided observation of a stored encounter, groups and members in one flat list. */
export const savedObs = (encounter: string): Cypress.Chainable<Array<SavedObs>> =>
  asAdmin('GET', `${REST}/encounter/${encounter}?v=custom:(uuid,obs:(${member},groupMembers:(${member})))`).then(
    ({ body }) =>
      (body.obs as Array<SavedObs>).flatMap((row) => [row, ...(row.groupMembers ?? [])]),
  );

export const valueOf = (row?: SavedObs) => {
  const value = row?.value;
  return typeof value === 'object' && value !== null ? (value as { uuid: string }).uuid : value;
};
