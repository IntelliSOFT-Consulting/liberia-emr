import { answer, day, formSchema, type FormSchema, obs, type ObsPayload, patientWithVisit, saveAs, savedObs, valueOf, now } from '../support/clinical-api';
import { loginWithSession } from '../support/session';
import { admin, api, asAdmin, createUser, makeProvider, REST, runPassword } from '../support/users';

// Never merged: gathers facts and prints them by failing.
const row = (schema: FormSchema, i: number, vaccine: string, route?: string): ObsPayload => {
  const { value: _n, ...g } = obs(schema, 'vaccine_administration', undefined, i);
  return { ...g, groupMembers: [obs(schema, 'vaccine_name', answer(schema, 'vaccine_name', vaccine), i), ...(route ? [obs(schema, 'route', answer(schema, 'route', route), i)] : [])] };
};
[1, 2, 3].forEach((n) => it(`immunization rows shown on reopening, try ${n}`, () => {
  let s: FormSchema; let p = ''; let e = '';
  patientWithVisit('F', day(-3)).then((c) => {
    p = c.patient;
    formSchema('Immunization').then((schema) => { s = schema; admin().then((a) => saveAs(a, s, c, [row(s, 0, 'BCG', 'Intradermal'), row(s, 1, 'OPV0', 'Oral')])).then(({ body }) => { e = body.uuid; }); });
  });
  cy.then(() => savedObs(e)).then((rows) => cy.log(JSON.stringify(rows.map((r) => [r.formFieldPath, valueOf(r)]))));
  loginWithSession();
  cy.then(() => cy.visit(`/openmrs/spa/patient/${p}/chart/visits`));
  cy.contains('button[role="tab"]', /all encounters/i, { timeout: 60000 }).click();
  cy.get('[role="tabpanel"]:not([hidden]) tbody .cds--table-expand__button', { timeout: 30000 }).first().click();
  cy.contains('[role="tabpanel"]:not([hidden]) button', /edit this encounter/i, { timeout: 15000 }).click();
  cy.get('#vaccine_name', { timeout: 60000 }).should('exist');
  cy.wait(10000);
  cy.get('body').then(($b) => {
    const names = [...$b.find('[id^="vaccine_name"]')].map((x) => `${x.id}=${x.textContent}`);
    const routes = [...$b.find('[id^="route"]')].map((x) => `${x.id}=${x.textContent}`);
    throw new Error(`DIAG rows: ${names.join(' ; ')} || ${routes.join(' ; ')}`);
  });
}));
it('what each role reads of a result and of vitals', () => {
  const out: Array<string> = [];
  patientWithVisit('F', '1991-01-01').then((c) => {
    formSchema('Triage Form').then((t) => admin().then((a) => saveAs(a, t, c, [obs(t, 'temp', 38), obs(t, 'hr', 97)])).its('status').should('eq', 201));
    asAdmin('GET', `${REST}/concept?references=CIEL:5087&v=custom:(uuid)`).then(({ body }) => {
      ['Clinician', 'Nurse', 'Physician Assistant', 'Midwife', 'Lab Technician', 'Pharmacist'].forEach((role) => {
        const u = { username: `e2e-diag-${role.replace(/\W/g, '')}-${Date.now()}`, password: runPassword('Diag') };
        createUser(u, [role]); makeProvider(u);
        [`/openmrs/ws/fhir2/R4/Observation?subject:Patient=${c.patient}&code=${body.results[0].uuid}`, `/openmrs/ws/fhir2/R4/Observation?patient=${c.patient}`,
          `${REST}/obstree?patient=${c.patient}&concept=${body.results[0].uuid}`, `${REST}/obs?patient=${c.patient}`].forEach((url) =>
          api(u, 'GET', url, undefined, false).then(({ status, body: b }) => {
            out.push(`${role} ${url.slice(12, 34)} ${status} ${status >= 400 ? JSON.stringify(b).slice(0, 220) : (b.total ?? b.results?.length ?? b.obs?.length)}`);
          }));
      });
    });
  });
  cy.then(() => { expect(now()).to.be.a('string'); throw new Error(`DIAG reads:\n${out.join('\n')}`); });
});
