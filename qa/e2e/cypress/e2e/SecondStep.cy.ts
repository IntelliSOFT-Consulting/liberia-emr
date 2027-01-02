import AuthenticationPage from '../pages/AuthenticationPage';
import { loadLocalEsms } from '../support/local-esm';
import { admin, api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * A code of an authenticator app after the password (LE-712). Off as shipped; on for this spec, and put back. The accounts are
 * made up for each run, and the codes are computed here from the secret that the server gives.
 */

const SETTING = 'liberiaemr.secondStep.enabled';
const ROLES = 'liberiaemr.secondStep.roles';
const SERVICES = 'liberiaemr.password.serviceAccounts';
const REQUIRED = 'liberiaemr.secondStepRequired';
const STEP = `${REST}/liberiaemr/secondstep`;
const PATIENTS = `${REST}/patient?q=e2e`;
const FHIR = '/openmrs/ws/fhir2/R4/Location?_count=1';

describe('A code after the password', () => {
  const made: Array<string> = [];
  const shipped: Record<string, string> = {};

  const set = (setting: string, value: string) => asAdmin('POST', `${REST}/systemsetting/${setting}`, { value });
  const turn = (value: string) => set(SETTING, value);
  const loadPages = () =>
    loadLocalEsms([{ module: '@liberiaemr/esm-liberia-login-app', dir: 'esm-liberia-login-app', needs: 'second-step-link' }]);
  const codeOf = (secret: string, away: number) => cy.task<string>('authenticatorCode', { secret, away }, { log: false });

  const account = (name: string, role = 'Nurse') => {
    const user: Auth = { username: `e2e-step-${name}-${Date.now()}`, password: runPassword('First') };
    createUser(user, [role]);
    return asAdmin('GET', `${REST}/user?q=${user.username}&v=custom:(uuid,username,systemId)`).then(({ body }) => {
      const { uuid, systemId } = body.results.find((row: { username: string }) => row.username === user.username);
      made.push(uuid);
      return cy.wrap({ user, uuid: uuid as string, systemId: systemId as string }, { log: false });
    });
  };

  /** A request with the password and this code, in no session. */
  const withCode = (auth: Auth, url: string, code: string) =>
    cy
      .clearCookie('JSESSIONID')
      .then(() => cy.request({ url, auth, failOnStatusCode: false, headers: { Accept: 'application/json', 'X-Totp-Code': code } }));

  /** Over REST, with the code of now. Yields the secret and the recovery codes. */
  const enrol = (user: Auth) =>
    api(user, 'POST', `${STEP}/start`, { password: user.password }).then(({ body: offer }) => {
      expect(offer.qrCodeUri).to.match(/^data:image\/png;base64,/);
      return codeOf(offer.secret, 0).then((code) =>
        // In the session of the first request, which holds the secret.
        cy.request({ method: 'POST', url: `${STEP}/confirm`, body: { code } }).then(({ body }) => {
          expect(body.recoveryCodes).to.have.length(10);
          expect(body.recoveryCodes[0]).to.match(/^(\w{4}-){3}\w{4}$/);
          return cy.wrap({ secret: offer.secret as string, recoveryCodes: body.recoveryCodes as Array<string> }, { log: false });
        }),
      );
    });

  const outcome = (user: Auth) => api(user, 'GET', `${REST}/session`).its('body.secondStep.outcome');
  const worksWithPassword = (user: Auth) => api(user, 'GET', PATIENTS).its('status').should('eq', 200);

  before(() => {
    // The database is that of the local stack, so the accounts must be made there too.
    expect(Cypress.config('baseUrl'), 'base URL').to.match(/^https:\/\/localhost(\/|$)/);
    [SETTING, ROLES, SERVICES].forEach((setting) =>
      asAdmin('GET', `${REST}/systemsetting/${setting}?v=full`).then(({ body }) => {
        shipped[setting] = body.value ?? '';
      }),
    );
  });

  after(() => {
    Object.entries(shipped).forEach(([setting, value]) => set(setting, value));
    made.forEach((uuid) => asAdmin('DELETE', `${REST}/user/${uuid}?reason=e2e`));
  });

  it('is off as the distribution ships it', () => {
    expect(shipped[SETTING]).to.eq('false');
    expect(shipped[ROLES]).to.eq('');
    account('off').then(({ user }) => {
      api(user, 'POST', `${STEP}/start`, {}, false).its('status').should('eq', 503);
      api(user, 'GET', `${REST}/session`).its('body').should('not.have.property', 'secondStep');
    });
  });

  it('changes nothing for visitors and for users who have not set it up', () => {
    const addresses = [
      '/openmrs/ws/rest/v1/session',
      '/openmrs/ws/liberiaemr/health',
      '/openmrs/health/started',
      '/openmrs/ws/fhir2/R4/metadata',
      PATIENTS,
      FHIR,
    ];
    const visit = () => {
      const answers: Record<string, number> = {};
      addresses.forEach((url) =>
        cy
          .clearCookies()
          .then(() => cy.request({ url, failOnStatusCode: false, followRedirect: false }))
          .then(({ status }) => {
            answers[url] = status;
          }),
      );
      return cy.then(() => answers);
    };
    account('without').then(({ user }) => {
      turn('false');
      visit().then((off) => {
        turn('true');
        visit().should('deep.equal', off);
      });
      worksWithPassword(user);
      api(user, 'GET', FHIR).its('status').should('eq', 200);
      admin().then((auth) => api(auth, 'GET', `${REST}/session`).its('body.authenticated').should('eq', true));
    });
  });

  it('asks REST and FHIR for a code, which works once', () => {
    turn('true');
    account('rest').then(({ user }) => {
      enrol(user).then(({ secret, recoveryCodes }) => {
        outcome(user).should('eq', 'required');
        [PATIENTS, FHIR].forEach((url) =>
          api(user, 'GET', url, undefined, false).its('status').should('be.oneOf', [401, 403]),
        );
        codeOf(secret, 1).then((code) => {
          withCode(user, FHIR, code).its('status').should('eq', 200);
          withCode(user, `${REST}/session`, code).its('body.secondStep.outcome').should('eq', 'used');
        });
        codeOf(secret, 2).then((code) => withCode(user, PATIENTS, code).its('status').should('eq', 200));
        codeOf(secret, -12).then((code) =>
          withCode(user, `${REST}/session`, code).its('body.secondStep.outcome').should('eq', 'late'),
        );
        withCode(user, `${REST}/session`, recoveryCodes[0]).its('body.authenticated').should('eq', true);
        withCode(user, `${REST}/session`, recoveryCodes[0]).its('body.secondStep.outcome').should('eq', 'wrong');
      });
    });
  });

  it('needs the password for a first phone, and a code for another one', () => {
    turn('true');
    account('proof').then(({ user }) => {
      const start = (body: Cypress.RequestBody) => api(user, 'POST', `${STEP}/start`, body, false);
      start({}).its('body.outcome').should('eq', 'passwordRequired');
      start({ password: 'made-up' }).its('body.outcome').should('eq', 'passwordWrong');
      enrol(user).then(({ secret }) =>
        codeOf(secret, 1).then((code) => {
          cy.clearCookie('JSESSIONID');
          cy.request({
            method: 'POST',
            url: `${STEP}/start`,
            auth: user,
            headers: { 'X-Totp-Code': code },
            body: { password: user.password },
            failOnStatusCode: false,
          })
            .its('body.outcome')
            .should('eq', 'required');
        }),
      );
    });
  });

  it('is taken away by an administrator', () => {
    turn('true');
    account('reset').then(({ user, uuid }) => {
      enrol(user);
      outcome(user).should('eq', 'required');
      account('clerk').then(({ user: clerk }) =>
        api(clerk, 'DELETE', `${STEP}/${uuid}`, undefined, false).its('status').should('eq', 403),
      );
      asAdmin('DELETE', `${STEP}/${uuid}`).its('status').should('eq', 204);
      worksWithPassword(user);
    });
  });

  it('is taken away from an administrator with the statements of the runbook', () => {
    turn('true');
    account('runbook', 'System Developer').then(({ user, systemId }) => {
      enrol(user);
      outcome(user).should('eq', 'required');
      cy.task<number>('runbookSecondStep', systemId, { log: false }).should('eq', 1);
      worksWithPassword(user);
    });
  });

  it('comes before anything else for a role that must have it, and not for a service', () => {
    const page = new AuthenticationPage();
    turn('true');
    set(ROLES, 'Pharmacist');
    account('role', 'Pharmacist').then(({ user }) => {
      api(user, 'GET', `${REST}/session`).its('body.secondStep.required').should('eq', true);
      api(user, 'GET', PATIENTS, undefined, false).then(({ status, body }) => {
        expect(status).to.eq(403);
        expect(body.error.code).to.eq(REQUIRED);
      });
      api(user, 'GET', FHIR, undefined, false).then(({ status, body }) => {
        expect(status).to.eq(403);
        expect(body.issue[0].details.coding[0].code).to.eq(REQUIRED);
      });
      enrol(user).then(({ secret }) =>
        codeOf(secret, 1).then((code) => withCode(user, PATIENTS, code).its('status').should('eq', 200)),
      );
    });
    account('service', 'Pharmacist').then(({ user }) => {
      set(SERVICES, [shipped[SERVICES], user.username].filter(Boolean).join(', '));
      worksWithPassword(user);
    });
    account('other').then(({ user }) => worksWithPassword(user));

    // The page comes last, with its own account: an open page shares its session cookie with the requests of the test.
    account('role-page', 'Pharmacist').then(({ user }) => {
      loadPages();
      cy.clearCookies();
      page.visitPage();
      page.verifyLoginPageLoaded();
      cy.get('#username').type(user.username);
      cy.get('#password').type(user.password, { log: false });
      cy.contains('button', 'Log in').should('be.enabled').click();
      cy.contains('You must set up an authenticator app', { timeout: 30000 }).should('be.visible');
      cy.visit('/openmrs/spa/home');
      cy.location('pathname', { timeout: 30000 }).should('match', /\/two-factor-auth$/);
      cy.contains('You must set up an authenticator app', { timeout: 30000 }).should('be.visible');
    });
    cy.then(() => set(ROLES, shipped[ROLES]));
  });

  it('is set up on its page, and asked for on the login page', () => {
    const page = new AuthenticationPage();
    turn('true');
    account('page').then(({ user }) => {
      loadPages();
      cy.clearCookies();
      page.visitPage();
      page.verifyLoginPageLoaded();
      page.login(user.username, user.password);
      cy.location('pathname', { timeout: 30000 }).should('match', /\/home/);

      cy.visit('/openmrs/spa/two-factor-auth');
      cy.contains('button', 'Set up', { timeout: 30000 }).click();
      cy.get('#present-password', { timeout: 30000 }).type(user.password, { log: false });
      cy.contains('button', 'Continue').should('be.enabled').click();
      cy.get('img[alt="Scan the QR Code"]', { timeout: 30000 }).should('be.visible');
      cy.contains('code', /^[A-Z2-7 ]{16,}$/)
        .invoke('text')
        .then((text) => {
          const secret = text.replace(/\s/g, '');
          codeOf(secret, 0).then((code) => cy.get('#verification-code').type(code, { log: false }));
          cy.contains('button', 'Confirm and enable').should('be.enabled').click();
          cy.contains('They are not shown again', { timeout: 30000 }).should('be.visible');
          cy.contains('label', 'I have written the codes down').click();
          cy.contains('button', 'Done').should('be.enabled').click();
          cy.contains('button', 'Use another phone', { timeout: 30000 }).should('be.visible');

          cy.clearCookies();
          page.visitPage();
          page.verifyLoginPageLoaded();
          cy.get('#username').type(user.username);
          cy.get('#password').type(user.password, { log: false });
          cy.contains('button', 'Log in').should('be.enabled').click();
          cy.get('#code', { timeout: 30000 }).type('AAAAA-AAAAA');
          cy.contains('button:visible', 'Log in').click();
          cy.contains('This code is not right', { timeout: 30000 }).should('be.visible');
          codeOf(secret, 1).then((code) => cy.get('#code').type(code, { log: false }));
          cy.contains('button:visible', 'Log in').click();
          cy.get('input[name="loginLocations"]', { timeout: 30000 }).should('have.length.greaterThan', 0);
        });
    });
  });
});
