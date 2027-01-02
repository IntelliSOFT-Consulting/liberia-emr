import { byName, type Context, day, now, patientWithVisit, voidPatient } from '../support/clinical-api';
import { loadLocalEsms } from '../support/local-esm';
import { api, asAdmin, type Auth, createUser, loginAs, makeProvider, REST, runPassword } from '../support/users';

/**
 * Critical laboratory results (LE-720), as the real roles: nothing while it is off, the alert of the person who ordered on the home
 * page and in the chart, two confirmations at the same moment, and a correction. The setting is put back at the end.
 */

const run = `${Date.now()}`;
const password = runPassword('Critical');
const ROLES = ['Physician Assistant', 'Lab Technician', 'Facility in-charge', 'Nurse'];
const userFor = (role: string): Auth => ({ username: `e2e-critical-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const SETTING = 'liberiaemr.criticalResults.from';

type Row = { uuid: string; patientUuid: string; test: string; value: number; level: string; mayConfirm: boolean; seenBy?: string; seenAt?: string };

describe('Critical laboratory results', () => {
  const meta: Record<string, string> = {};
  let client: Context;
  let previousSetting = '';
  const base = `${REST}/liberiaemr/criticalresults`;
  const setting = (value: string) => asAdmin('POST', `${REST}/systemsetting/${SETTING}`, { value });
  const chart = (role: string): Cypress.Chainable<Row[]> =>
    api(userFor(role), 'GET', `${base}/patient/${client.patient}`).then(({ body }) => (body.results ?? []) as Row[]);
  const waiting = (role: string): Cypress.Chainable<Row[]> =>
    api(userFor(role), 'GET', `${base}/open`).then(({ body }) => ((body.results ?? []) as Row[]).filter(({ patientUuid }) => patientUuid === client.patient));
  const confirm = (role: string, uuid: string) =>
    api(userFor(role), 'POST', `${base}/patient/${client.patient}/result/${uuid}/seen`, undefined, false);
  /** As the page of the laboratory saves it. */
  const result = (value: number) =>
    api(userFor('Lab Technician'), 'POST', `${REST}/encounter/${meta.encounter}`, {
      obs: [{ concept: meta.haemoglobin, value, order: meta.order, status: 'FINAL' }],
    }).its('status').should('be.oneOf', [200, 201]);

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    makeProvider(userFor('Physician Assistant')).then((uuid) => { meta.provider = uuid; });
    patientWithVisit('F', '1990-03-14').then((context) => { client = context; });
    asAdmin('GET', `${REST}/systemsetting/${SETTING}?v=full`).then(({ body }) => { previousSetting = body.value ?? ''; });
    asAdmin('GET', `${REST}/encountertype?v=custom:(uuid,name)&limit=100`).then(({ body }) => { meta.type = byName(body.results, 'Order'); });
    asAdmin('GET', `${REST}/caresetting?v=custom:(uuid,name)`).then(({ body }) => { meta.outpatient = byName(body.results, 'Outpatient'); });
    asAdmin('GET', `${REST}/concept?references=CIEL:21&v=custom:(uuid)`).then(({ body }) => {
      expect(body.results, 'CIEL 21').to.have.length(1);
      meta.haemoglobin = body.results[0].uuid;
    });
    cy.then(() => {
      api(userFor('Physician Assistant'), 'POST', `${REST}/encounter`, {
        patient: client.patient, visit: client.visit, location: client.location, encounterType: meta.type, encounterDatetime: now(-60),
        orders: [{ type: 'testorder', action: 'NEW', urgency: 'ROUTINE', patient: client.patient, careSetting: meta.outpatient, orderer: meta.provider, concept: meta.haemoglobin }],
      }, false).its('status').should('eq', 201);
      // Read as the admin: a role without Get Encounters is answered with an empty body.
      asAdmin('GET', `${REST}/order?patient=${client.patient}&careSetting=${meta.outpatient}&v=custom:(uuid,encounter:(uuid))`).then(({ body }) => {
        expect(body.results, 'the order').to.have.length(1);
        meta.order = body.results[0].uuid;
        meta.encounter = body.results[0].encounter.uuid;
      });
    });
  });

  after(() => {
    setting(previousSetting);
    voidPatient(client?.patient);
  });

  it('shows nothing while it is off', () => {
    setting('');
    result(5);
    api(userFor('Physician Assistant'), 'GET', `${base}/open`).its('body').should('deep.eq', { enabled: false });
    api(userFor('Physician Assistant'), 'GET', `${base}/patient/${client.patient}`).its('body').should('deep.eq', { enabled: false });
  });

  it('waits for the person who ordered, and for nobody else before the time', () => {
    setting(day(0));
    chart('Physician Assistant').then(([row]) => {
      expect(row, 'the result of the first test').to.include({ value: 5, level: 'LOW', mayConfirm: true });
      chart('Lab Technician').then(([seen]) => expect(seen.mayConfirm, 'Lab Technician').to.eq(false));
      confirm('Lab Technician', row.uuid).its('status').should('eq', 403);
      confirm('Facility in-charge', row.uuid).its('status').should('eq', 403);
    });
    chart('Nurse').should('have.length', 0);
    waiting('Facility in-charge').should('have.length', 0);
  });

  it('is confirmed on the page, from the home page', () => {
    loginAs(userFor('Physician Assistant'), 'critical-results');
    loadLocalEsms([
      { module: '@liberiaemr/esm-liberia-patient-chart-extension', dir: 'esm-liberia-patient-chart-extension', needs: 'liberia-open-critical-results' },
      { module: '@liberiaemr/esm-liberia-reports-app', dir: 'esm-liberia-reports-app', needs: 'critical-results-dashboard' },
    ]);
    cy.visit('/openmrs/spa/home/critical-results');
    cy.get(`main a[href*="/patient/${client.patient}/chart"]`, { timeout: 60000 }).first().click();
    cy.contains('Critical laboratory results', { timeout: 60000 }).should('be.visible');
    cy.contains('button', 'I have seen this result').click();
    cy.contains('Critical laboratory results').should('not.exist');
    chart('Physician Assistant').then(([row]) => expect(row.seenAt, 'the time is kept').to.be.a('string'));
    waiting('Physician Assistant').should('have.length', 0);
  });

  it('is confirmed again after a correction, and keeps the first of two at the same moment', () => {
    chart('Lab Technician').then(([row]) => {
      api(userFor('Lab Technician'), 'POST', `${REST}/obs/${row.uuid}`, { value: 4 }).its('status').should('be.oneOf', [200, 201]);
    });
    chart('Physician Assistant').then(([row]) => {
      expect(row).to.include({ value: 4, mayConfirm: true });
      loginAs(userFor('Physician Assistant'), 'critical-results');
      cy.visit('/openmrs/spa/home');
      cy.window().then({ timeout: 60000 }, (page) => {
        const send = () =>
          page.fetch(`${base}/patient/${client.patient}/result/${row.uuid}/seen`, { method: 'POST', credentials: 'same-origin', headers: { Accept: 'application/json' } })
            .then((answer) => answer.json().then((body) => ({ status: answer.status, seenAt: body.seenAt as string })));
        return Promise.all([send(), send()]);
      }).then(([one, two]) => {
        expect([one.status, two.status]).to.deep.eq([200, 200]);
        expect(one.seenAt).to.eq(two.seenAt);
      });
    });
  });
});
