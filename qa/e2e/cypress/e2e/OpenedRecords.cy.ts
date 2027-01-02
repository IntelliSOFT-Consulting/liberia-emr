import { day, now, patientWithVisit, voidPatient, type Context } from '../support/clinical-api';
import { loadLocalEsms } from '../support/local-esm';
import { api, asAdmin, type Auth, createUser, loginAs, REST, runPassword } from '../support/users';

/**
 * Who opened a client's record (LE-717): modules/liberiaemr's ViewLogFilter and /ws/rest/v1/liberiaemr/viewlog/search,
 * and the "Opened records" view of @liberiaemr/esm-liberia-audit-log-app.
 *
 * A Physician Assistant opens a synthetic client, and the client's HIV care visit, over REST. The ICT Auditor finds one
 * line for the sitting, with the role, and nothing about the HIV record. The admin, who may view it, finds its line too.
 */
const SEARCH = `${REST}/liberiaemr/viewlog/search`;
const run = `${Date.now()}`;
const password = runPassword('Opened');
const auditor = { username: `e2e-opened-auditor-${run}`, password };
const clinician = { username: `e2e-opened-pa-${run}`, password };

type Line = { user: { username: string }; patientUuid: string; encounterUuid: string | null; roles: string; ways: string[]; answers: number };

describe('Opened records', () => {
  let context: Context;
  let hiv: string;

  /** The line is written a moment after the answer. */
  const linesFor = (reader: Auth | null, enough: (lines: Line[]) => boolean, attempts = 20): Cypress.Chainable<Line[]> => {
    const body = { client: context.patient, user: clinician.username };
    return (reader ? api(reader, 'POST', SEARCH, body) : asAdmin('POST', SEARCH, body)).then(({ status, body: page }) => {
      expect(status).to.eq(200);
      if (enough(page.results) || attempts <= 1) {
        return cy.wrap(page.results as Line[], { log: false });
      }
      return cy.wait(1000, { log: false }).then(() => linesFor(reader, enough, attempts - 1));
    });
  };

  before(() => {
    createUser(auditor, ['ICT Auditor']);
    createUser(clinician, ['Physician Assistant']);
    patientWithVisit('F', day(-30 * 365)).then((made) => {
      context = made;
    });
    asAdmin('GET', `${REST}/encountertype?q=HIV%20Care%20Visit&v=custom:(uuid,name)`).then(({ body }) => {
      const type = body.results.find(({ name }: { name: string }) => name === 'HIV Care Visit');
      expect(type, 'the HIV care visit type').to.exist;
      asAdmin('POST', `${REST}/encounter`, {
        patient: context.patient,
        visit: context.visit,
        location: context.location,
        encounterType: type.uuid,
        encounterDatetime: now(-60),
      }).then(({ body: saved }) => {
        hiv = saved.uuid;
      });
    });
  });

  after(() => voidPatient(context?.patient));

  it('writes one line for a sitting, and one for a restricted record, each shown to those who may see it', () => {
    [`patient/${context.patient}`, `visit?patient=${context.patient}&v=default`, `encounter/${hiv}`].forEach((path) =>
      api(clinician, 'GET', `${REST}/${path}`).its('status').should('eq', 200),
    );

    linesFor(null, (lines) => lines.length >= 2).then((lines) => {
      expect(lines, 'the client and the HIV record').to.have.length(2);
      expect(lines.map((line) => line.encounterUuid)).to.have.members([null, hiv]);
      const client = lines.find((line) => !line.encounterUuid);
      expect(client?.roles).to.eq('Physician Assistant');
      expect(client?.ways).to.deep.eq(['REST']);
    });

    linesFor(auditor, (lines) => lines.length >= 1).then((lines) => {
      expect(lines, 'the client only').to.have.length(1);
      expect(JSON.stringify(lines)).not.to.contain(hiv).and.not.to.match(/HIV/);
    });

    api(clinician, 'POST', SEARCH, {}, false).its('status').should('eq', 403);
    api(auditor, 'GET', `${REST}/liberiaemr/auditlog?type=ViewLogRead&user=${auditor.username}`).then(({ body }) => {
      expect(body.results.map(({ identifier }: { identifier: string }) => identifier)).to.include(context.patient);
    });
  });

  it('shows the ICT Auditor the line on the page, after a search', () => {
    loginAs(auditor, 'opened-records');
    loadLocalEsms([
      { module: '@liberiaemr/esm-liberia-audit-log-app', dir: 'esm-liberia-audit-log-app', needs: 'opened-records' },
    ]);
    cy.visit('/openmrs/spa/audit-log');
    cy.contains('button', 'Opened records', { timeout: 30000 }).click();
    cy.get('[data-testid="opened-note"]').should('be.visible');
    cy.get('[data-testid="opened-row"]').should('not.exist');
    cy.get('#opened-client').type(context.patient);
    cy.get('#opened-user').type(clinician.username);
    cy.get('form[aria-label="Filters"]').contains('button', 'Search').click();
    cy.get('[data-testid="opened-row"]', { timeout: 30000 })
      .should('have.length', 1)
      .and('contain', clinician.username)
      .and('contain', 'Physician Assistant')
      .and('not.contain', 'HIV');
  });
});
