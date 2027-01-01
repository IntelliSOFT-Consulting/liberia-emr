import { admin, api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/** A user who must change the password (LE-680). REST and FHIR, no browser. The accounts are made up for each run. */

const SETTING = 'liberiaemr.passwordChange.enforced';
const CODE = 'liberiaemr.passwordChangeRequired';
const LOCATIONS = '/openmrs/ws/fhir2/R4/Location?_count=1';
const PATIENTS = `${REST}/patient?q=e2e`;
const first = runPassword('First');
const second = runPassword('Second');

describe('A user who must change the password', () => {
  const user: Auth = { username: `e2e-password-${Date.now()}`, password: first };
  let uuid: string;
  let settingBefore: string;

  const enforce = (value: string) => asAdmin('POST', `${REST}/systemsetting/${SETTING}`, { value });
  const mark = () => asAdmin('POST', `${REST}/user/${uuid}`, { userProperties: { forcePassword: 'true' } });
  const change = (as: Auth, newPassword: string) =>
    api(as, 'POST', `${REST}/password`, { oldPassword: as.password, newPassword }, false);

  before(() => {
    asAdmin('GET', `${REST}/systemsetting/${SETTING}?v=full`).then(({ body }) => { settingBefore = body.value ?? 'false'; });
    createUser(user, ['Nurse']);
    asAdmin('GET', `${REST}/user?q=${user.username}&v=custom:(uuid,username)`).then(({ body }) => {
      uuid = body.results.find((row: { username: string }) => row.username === user.username).uuid;
    });
  });

  after(() => {
    enforce(settingBefore);
    asAdmin('DELETE', `${REST}/user/${uuid}?reason=e2e`);
  });

  it('is served after choosing another password', () => {
    enforce('true');
    mark();

    api(user, 'GET', `${REST}/session`).then(({ body }) => {
      expect(body.authenticated).to.eq(true);
      expect(body.user.userProperties.forcePassword).to.eq('true');
    });
    [PATIENTS, `${REST}/location`].forEach((url) =>
      api(user, 'GET', url, undefined, false).then(({ status, body }) => {
        expect(status, url).to.eq(403);
        expect(body.error.code, url).to.eq(CODE);
      }),
    );
    api(user, 'GET', LOCATIONS, undefined, false).then(({ status, body }) => {
      expect(status).to.eq(403);
      expect(body.issue[0].details.coding[0].code).to.eq(CODE);
    });

    change(user, first).its('status').should('eq', 400);
    change(user, 'short').its('status').should('eq', 400);
    api(user, 'GET', PATIENTS, undefined, false).its('status').should('eq', 403);

    change(user, second).its('status').should('eq', 200);
    cy.then(() => {
      const changed = { ...user, password: second };
      api(changed, 'GET', `${REST}/session`).its('body.user.userProperties').should('not.have.property', 'forcePassword');
      api(changed, 'GET', PATIENTS).its('status').should('eq', 200);
      api(changed, 'GET', LOCATIONS).its('status').should('eq', 200);
    });
  });

  it('is served as before while the setting is off', () => {
    enforce('false');
    mark();
    api({ ...user, password: second }, 'GET', PATIENTS).its('status').should('eq', 200);
  });

  it('is refused a colon in the password, and signs in with any other character', () => {
    const current = { ...user, password: second };
    const withColon = runPassword('Third:');
    const reason = /must not contain a colon/;

    change(current, withColon).then(({ status, body }) => {
      expect(status).to.eq(400);
      expect(body.error?.code, JSON.stringify(body)).to.eq('liberiaemr.passwordRefused');
      expect(body.error.message).to.match(reason);
    });
    admin().then((auth) => {
      api(auth, 'POST', `${REST}/password/${uuid}`, { newPassword: withColon }, false).then(({ status, body }) => {
        expect(status).to.be.at.least(400);
        expect(JSON.stringify(body)).to.match(reason);
      });
      api(auth, 'POST', `${REST}/user/${uuid}`, { password: withColon }, false).then(({ status, body }) => {
        expect(status).to.be.at.least(400);
        expect(JSON.stringify(body)).to.match(reason);
      });
    });
    cy.request({
      method: 'POST',
      url: '/openmrs/ws/liberiaemr/passwordReset/confirm',
      body: { token: 'made-up', newPassword: withColon },
      failOnStatusCode: false,
    }).then(({ status, body }) => {
      expect(status).to.eq(400);
      expect(body).to.match(reason);
    });

    const others = ` “é ñ ł 水 😀” ${runPassword('Fourth')} `;
    change(current, others).its('status').should('eq', 200);
    cy.then(() => {
      const changed = { ...user, password: others };
      api(changed, 'GET', `${REST}/session`).its('body.authenticated').should('eq', true);
      api(changed, 'GET', LOCATIONS).its('status').should('eq', 200);
      api(current, 'GET', `${REST}/session`).its('body.authenticated').should('eq', false);
    });
  });

  it('leaves other users alone', () => {
    enforce('true');
    admin().then((auth) => api(auth, 'GET', PATIENTS).its('status').should('eq', 200));
  });
});
