import { answer, type Context, day, formSchema, type FormSchema, obs, patientWithVisit, saveAs } from '../support/clinical-api';
import { admin, api, asAdmin, type Auth, REST } from '../support/users';

// Never merged: how long a follow-up date takes to move its appointment, and whether a move is ever lost.
const out: Array<string> = [];
let s: FormSchema; let a: Auth;
const days = (p: string): Cypress.Chainable<Array<string>> =>
  asAdmin('POST', `${REST}/appointments/search`, { patientUuid: p, startDate: `${day(-1)}T00:00:00.000Z` })
    .then(({ body }) => (body as Array<{ startDateTime: number }>).map((r) => new Date(r.startDateTime).toISOString().slice(0, 10)).sort());
const until = (p: string, want: string, t0 = Date.now()): Cypress.Chainable<string> =>
  days(p).then((d): Cypress.Chainable<string> => {
    if (d.length === 1 && d[0] === want) return cy.wrap(`${Date.now() - t0}ms`);
    if (Date.now() - t0 > 30000) return cy.wrap(`NEVER, has [${d}]`);
    return cy.wait(100).then(() => until(p, want, t0));
  }) as Cypress.Chainable<string>;
before(() => { admin().then((x) => { a = x; }); formSchema('OPD Consultation Form').then((x) => { s = x; }); });
const run = (label: string, waitFirst: boolean) => {
  let c: Context; let e = '';
  patientWithVisit('F', '1992-01-15').then((x) => { c = x; });
  cy.then(() => saveAs(a, s, c, [obs(s, 'presentingComplaint', 'QA'), obs(s, 'followupRequired', answer(s, 'followupRequired', 'Yes')), obs(s, 'followupDate', day(14))])).then(({ body }) => { e = body.uuid; });
  if (waitFirst) cy.then(() => until(c.patient, day(14))).then((r) => { out.push(`${label} booked ${r}`); });
  cy.then(() => asAdmin('GET', `${REST}/encounter/${e}?v=custom:(obs:(uuid,formFieldPath))`)).then(({ body }) => {
    const date = body.obs.find((r: { formFieldPath: string }) => r.formFieldPath === 'rfe-forms-followupDate');
    api(a, 'POST', `${REST}/encounter/${e}`, { obs: [{ ...obs(s, 'followupDate', day(21)), uuid: date.uuid }] }).its('status').should('eq', 200);
  });
  cy.then(() => until(c.patient, day(21))).then((r) => { out.push(`${label} moved ${r}`); });
};
Cypress._.times(60, (n) => it(`edit after booking ${n}`, () => run(`W${n}`, true)));
Cypress._.times(40, (n) => it(`edit at once ${n}`, () => run(`N${n}`, false)));
it('summary', () => { throw new Error(`DIAG ${out.join(' ; ')}`); });
