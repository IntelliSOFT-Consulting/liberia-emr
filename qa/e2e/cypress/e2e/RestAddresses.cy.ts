import { admin, api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * Who may use REST addresses, no browser (LE-687). A visitor reads the session. A user reads the schema of a form,
 * and an administrator writes it with the calls of the form builder. The form is made here and deleted afterwards.
 */

const run = `${Date.now()}`;
const password = runPassword('Rest');
const READERS = ['Nurse', 'Clinician', 'Pharmacist'];
const ROLES = [...READERS, 'Sync Receiver', 'Inventory Reporting'];
const userFor = (role: string): Auth => ({ username: `e2e-rest-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const SCHEMA = JSON.stringify({ name: `E2E ${run}`, pages: [] });
const CREDENTIAL = 'liberiaemr.email.password';

const asVisitor = (method: string, url: string) =>
  cy.clearCookies().then(() => cy.request({ method, url, failOnStatusCode: false, headers: { Accept: 'application/json' } }));

/** As the form builder sends it: one part, named "file". The answer is in the message when it is not the expected one. */
const upload = (expected: number, auth?: Auth) =>
  cy.clearCookies().then(() =>
    cy.request({
      method: 'POST',
      url: `${REST}/clobdata`,
      auth,
      failOnStatusCode: false,
      headers: { 'Content-Type': 'multipart/form-data; boundary=e2e' },
      body: `--e2e\r\nContent-Disposition: form-data; name="file"; filename="blob"\r\nContent-Type: application/json\r\n\r\n${SCHEMA}\r\n--e2e--\r\n`,
    })).then(({ body, status }) => {
      expect(status, `upload: ${(typeof body === 'string' ? body : JSON.stringify(body)).slice(0, 4000)}`).to.eq(expected);
      return String(body);
    });

describe('Who may use REST addresses', () => {
  let form = '';
  let resource = '';
  let clob = '';

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    asAdmin('POST', `${REST}/form`, { name: `E2E ${run}`, version: '1.0', description: 'E2E' }).then(({ body }) => { form = body.uuid; });
    admin().then((auth) => upload(201, auth)).then((uuid) => { clob = uuid; });
    cy.then(() => asAdmin('POST', `${REST}/form/${form}/resource`, { name: 'JSON schema', dataType: 'AmpathJsonSchema', valueReference: clob }))
      .then(({ body }) => { resource = body.uuid; });
  });

  it('a visitor reads the session, and signs in for anything else', () => {
    asVisitor('GET', `${REST}/session`).then(({ status, body }) => {
      expect(status).to.eq(200);
      expect(body.authenticated).to.eq(false);
    });
    cy.then(() => {
      [
        ['GET', `clobdata/${clob}`], ['DELETE', `clobdata/${clob}`], ['GET', `form/${form}/resource/${resource}`],
        ['GET', `form/${form}/resource/${resource}/value`], ['DELETE', `form/${form}/resource/${resource}`], ['GET', 'form'],
        ['GET', 'providerattributetype'], ['POST', 'cleardbcache'], ['POST', 'searchindexupdate'], ['GET', 'databasechange'],
        ['GET', 'systemsetting'], ['GET', 'taskdefinition'], ['GET', 'module'], ['GET', 'location'], ['GET', 'patient'],
      ].forEach(([method, address]) => asVisitor(method, `${REST}/${address}`).its('status').should('eq', 401));
    });
    upload(401);
  });

  it('addresses below the value of a form resource are not served', () => {
    cy.then(() => {
      const value = `${REST}/form/${form}/resource/${resource}/value`;
      ['patient', 'obs', 'taskdefinition', 'user'].forEach((address) => {
        asVisitor('GET', `${value}/${address}`).its('status').should('eq', 404);
        admin().then((auth) => api(auth, 'GET', `${value}/${address}`, undefined, false)).its('status').should('eq', 404);
      });
      asAdmin('GET', value).its('status').should('eq', 200);
    });
  });

  READERS.forEach((role) => {
    it(`${role}: reads the schema of a form, and does not write it`, () => {
      const user = userFor(role);
      cy.then(() => {
        api(user, 'GET', `${REST}/clobdata/${clob}`).then(({ body }) =>
          expect(typeof body === 'string' ? JSON.parse(body) : body).to.deep.eq(JSON.parse(SCHEMA)));
        api(user, 'GET', `${REST}/form/${form}/resource/${resource}`).its('body.valueReference').should('eq', clob);
        [`clobdata/${clob}`, `form/${form}/resource/${resource}`, `form/${form}/resource/${resource}?purge=true`].forEach((address) =>
          api(user, 'DELETE', `${REST}/${address}`, undefined, false).its('status').should('eq', 403));
        api(user, 'POST', `${REST}/form/${form}/resource`, { name: 'another' }, false).its('status').should('eq', 403);
        api(user, 'POST', `${REST}/providerattributetype`, { name: 'another' }, false).its('status').should('eq', 403);
        api(user, 'POST', `${REST}/cleardbcache`, undefined, false).its('status').should('eq', 403);
      });
      upload(403, user);
      cy.then(() => asAdmin('GET', `${REST}/clobdata/${clob}`)).its('status').should('eq', 200);
    });
  });

  it('the sync receiver updates the cache and the search index', () => {
    const user = userFor('Sync Receiver');
    asAdmin('GET', `${REST}/user?q=${encodeURIComponent(user.username)}&v=custom:(username,person:(uuid,preferredName:(uuid)))`).then(({ body }) => {
      const found = body.results.find((row: { username: string }) => row.username === user.username);
      const name = { resource: 'person', subResource: 'name', uuid: found.person.preferredName.uuid };
      ['cleardbcache', 'searchindexupdate'].forEach((address) =>
        api(user, 'POST', `${REST}/${address}`, name).its('status').should('eq', 204));
    });
  });

  it('settings and scheduled tasks', () => {
    const nurse = userFor('Nurse');
    api(nurse, 'GET', `${REST}/systemsetting/visits.enabled`).its('body.property').should('eq', 'visits.enabled');
    api(nurse, 'GET', `${REST}/systemsetting/${CREDENTIAL}`, undefined, false).its('status').should('eq', 404);
    api(nurse, 'GET', `${REST}/systemsetting?q=liberiaemr.email&v=full`).then(({ body }) => {
      const names = body.results.map((row: { property: string }) => row.property);
      expect(names).to.include('liberiaemr.email.host').and.not.include(CREDENTIAL);
    });
    asAdmin('GET', `${REST}/systemsetting/${CREDENTIAL}?v=custom:(property)`).its('body.property').should('eq', CREDENTIAL);
    api(userFor('Inventory Reporting'), 'GET', `${REST}/taskdefinition`, undefined, false).its('status').should('eq', 403);
    asAdmin('GET', `${REST}/taskdefinition`).its('status').should('eq', 200);
  });

  it('an administrator removes the schema as the form builder does', () => {
    cy.then(() => asAdmin('DELETE', `${REST}/form/${form}/resource/${resource}`)).its('status').should('eq', 204);
    cy.then(() => asAdmin('DELETE', `${REST}/clobdata/${clob}`)).its('status').should('eq', 200);
    cy.then(() => asAdmin('DELETE', `${REST}/form/${form}?purge=true`)).its('status').should('eq', 204);
  });
});
