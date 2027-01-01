import AuthenticationPage from '../pages/AuthenticationPage';
import { admin, api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * The ways back to an account, on the pages of the login app, with the setting that the distribution ships (LE-680):
 * "Forgot password?" with its mail, the link of docs/runbooks/deploy.md, and the page for a new password after signing in.
 * The mail goes to qa/api/mail-stub. The accounts are made up for each run.
 */

const SETTING = 'liberiaemr.passwordChange.enforced';
const PATIENTS = `${REST}/patient?q=e2e`;
const MAILS = 'http://127.0.0.1:18025/messages';
const LINK = /https:\/\/localhost\/openmrs\/spa\/login\/reset-password\?token=[\w-]+/;

type Mail = { subject: string; body: string };

describe('The ways back to an account that must change its password', () => {
  const made: Array<string> = [];

  before(() => {
    // The mails and the database are those of the local stack, so the accounts must be made there too.
    expect(Cypress.config('baseUrl'), 'base URL').to.match(/^https:\/\/localhost(\/|$)/);
  });

  /** An account that waits for a new password. Yields its uuid and system id. */
  const waiting = (name: string, role: string) => {
    const user: Auth = { username: `e2e-reset-${name}-${Date.now()}`, password: runPassword('First') };
    const email = `${user.username}@example.org`;
    createUser(user, [role]);
    return asAdmin('GET', `${REST}/user?q=${user.username}&v=custom:(uuid,username,systemId)`).then(({ body }) => {
      const { uuid, systemId } = body.results.find((row: { username: string }) => row.username === user.username);
      made.push(uuid);
      asAdmin('POST', `${REST}/user/${uuid}`, { email, userProperties: { forcePassword: 'true' } });
      api(user, 'GET', PATIENTS, undefined, false).its('status').should('eq', 403);
      return cy.wrap({ user, email, systemId: systemId as string }, { log: false });
    });
  };

  const chooseOnPage = (link: string, password: string) => {
    cy.clearCookies();
    cy.visit(link);
    cy.get('#password', { timeout: 30000 }).type(password, { log: false });
    cy.get('#confirmPassword').type(password, { log: false });
    cy.contains('button', 'Reset password').should('be.enabled').click();
    cy.contains('Password reset successful', { timeout: 30000 }).should('be.visible');
  };

  const worksWith = (user: Auth, password: string) => {
    const changed = { ...user, password };
    api(changed, 'GET', `${REST}/session`).then(({ body }) => {
      expect(body.authenticated, 'signs in with the new password').to.eq(true);
      expect(body.user.userProperties).not.to.have.property('forcePassword');
    });
    api(changed, 'GET', PATIENTS).its('status').should('eq', 200);
    api(user, 'GET', `${REST}/session`).its('body.authenticated').should('eq', false);
  };

  const mailsTo = (email: string) => cy.request<Array<Mail>>(`${MAILS}?to=${encodeURIComponent(email)}`).its('body');

  const refusesUsed = (link: string) =>
    cy
      .request({
        method: 'POST',
        url: '/openmrs/ws/liberiaemr/passwordReset/confirm',
        body: { token: new URL(link).searchParams.get('token'), newPassword: runPassword('Again') },
        failOnStatusCode: false,
      })
      .its('status')
      .should('eq', 400);

  after(() => made.forEach((uuid) => asAdmin('DELETE', `${REST}/user/${uuid}?reason=e2e`)));

  it('is on as the distribution ships it', () => {
    asAdmin('GET', `${REST}/systemsetting/${SETTING}?v=full`).its('body.value').should('eq', 'true');
  });

  it('sends a link by mail, which sets a new password once', () => {
    waiting('mail', 'Nurse').then(({ user, email }) => {
      cy.clearCookies();
      cy.visit('/openmrs/spa/login/forgot-password');
      cy.get('#email', { timeout: 30000 }).type(email);
      cy.contains('button', 'Send reset link').should('be.enabled').click();
      cy.contains('a reset link has been sent', { timeout: 30000 }).should('be.visible');

      mailsTo(email).then((mails) => {
        expect(mails, 'mails').to.have.length(1);
        expect(mails[0].subject).to.contain('Password Reset');
        const link = mails[0].body.match(LINK)?.[0];
        expect(Boolean(link), 'a link to this server in the mail').to.eq(true);
        const password = runPassword('Second');
        chooseOnPage(link as string, password);
        worksWith(user, password);
        refusesUsed(link as string);
      });
    });
  });

  it('says the same for an address that no account has, and sends nothing', () => {
    const email = `e2e-nobody-${Date.now()}@example.org`;
    cy.clearCookies();
    cy.visit('/openmrs/spa/login/forgot-password');
    cy.get('#email', { timeout: 30000 }).type(email);
    cy.contains('button', 'Send reset link').should('be.enabled').click();
    cy.contains('a reset link has been sent', { timeout: 30000 }).should('be.visible');
    mailsTo(email).should('have.length', 0);
  });

  it('opens an administrator account with the link that the runbook makes in the database', () => {
    waiting('runbook', 'System Developer').then(({ user, systemId }) => {
      cy.task<string>('runbookResetToken', systemId, { log: false }).then((token) => {
        const link = `https://localhost/openmrs/spa/login/reset-password?token=${token}`;
        const password = runPassword('Second');
        chooseOnPage(link, password);
        worksWith(user, password);
        refusesUsed(link);
      });
    });
  });

  it('asks for a new password after signing in, and then goes on', () => {
    waiting('page', 'Nurse').then(({ user }) => {
      const password = runPassword('Second');
      const page = new AuthenticationPage();
      cy.clearCookies();
      page.visitPage();
      page.verifyLoginPageLoaded();
      cy.get('#username').type(user.username);
      cy.get('#password').type(user.password, { log: false });
      cy.contains('button', 'Log in').should('be.enabled').click();

      cy.contains('Choose a new password', { timeout: 30000 }).should('be.visible');
      cy.location('pathname').should('match', /\/change-password$/);
      cy.visit('/openmrs/spa/home');
      cy.location('pathname', { timeout: 30000 }).should('match', /\/change-password$/);

      cy.get('#oldPassword', { timeout: 30000 }).type(user.password, { log: false });
      cy.get('#newPassword').type(password, { log: false });
      cy.get('#passwordConfirmation').type(password, { log: false });
      cy.contains('button', 'Change password').should('be.enabled').click();
      cy.location('pathname', { timeout: 30000 }).should('not.match', /\/change-password$/);
      cy.get('input[name="loginLocations"]', { timeout: 30000 }).should('have.length.greaterThan', 0);
      worksWith(user, password);
    });
  });

  /** An account with a password of its own, which is not marked. */
  const working = (name: string) => {
    const user: Auth = { username: `e2e-age-${name}-${Date.now()}`, password: runPassword('First') };
    createUser(user, ['Nurse']);
    return asAdmin('GET', `${REST}/user?q=${user.username}&v=custom:(uuid,username,systemId)`).then(({ body }) => {
      const { uuid, systemId } = body.results.find((row: { username: string }) => row.username === user.username);
      made.push(uuid);
      return cy.wrap({ user, uuid: uuid as string, systemId: systemId as string }, { log: false });
    });
  };
  const age = (user: Auth, days: number) =>
    cy.task<number>('agePassword', { username: user.username, days }, { log: false }).should('be.greaterThan', 0);

  it('asks for a new password when the present one is older than 90 days (LE-711)', () => {
    working('old').then(({ user, uuid }) => {
      api(user, 'GET', PATIENTS).its('status').should('eq', 200);
      age(user, 85);
      api(user, 'GET', `${REST}/session`).its('body.passwordDaysLeft').should('be.within', 4, 5);
      api(user, 'GET', PATIENTS).its('status').should('eq', 200);

      age(user, 91);
      api(user, 'GET', PATIENTS, undefined, false).then(({ status, body }) => {
        expect(status).to.eq(403);
        expect(body.error.code).to.eq('liberiaemr.passwordChangeRequired');
      });
      api(user, 'GET', `${REST}/session`).its('body.passwordTooOld').should('eq', true);
      asAdmin('GET', `${REST}/liberiaemr/passwordaccounts`).then(({ body }) => {
        expect(body.expiryDays).to.eq(90);
        const account = body.accounts.find((row: { uuid: string }) => row.uuid === uuid);
        expect(account.daysLeft).to.eq(0);
        expect(account.serviceAccount).to.eq(false);
      });

      const password = runPassword('Second');
      const page = new AuthenticationPage();
      cy.clearCookies();
      page.visitPage();
      page.verifyLoginPageLoaded();
      cy.get('#username').type(user.username);
      cy.get('#password').type(user.password, { log: false });
      cy.contains('button', 'Log in').should('be.enabled').click();
      cy.contains('Choose a new password', { timeout: 30000 }).should('be.visible');
      cy.get('#oldPassword').type(user.password, { log: false });
      cy.get('#newPassword').type(password, { log: false });
      cy.get('#passwordConfirmation').type(password, { log: false });
      cy.contains('button', 'Change password').should('be.enabled').click();
      cy.location('pathname', { timeout: 30000 }).should('not.match', /\/change-password$/);
      worksWith(user, password);
      api({ ...user, password }, 'GET', `${REST}/session`).its('body').should('not.have.property', 'passwordTooOld');
    });
  });

  it('refuses one of the last three passwords, and says why (LE-711)', () => {
    const reason = /one of your last 3 passwords/;
    working('used').then(({ user, uuid, systemId }) => {
      const second = runPassword('Second');
      const change = (from: string, to: string) =>
        api({ ...user, password: from }, 'POST', `${REST}/password`, { oldPassword: from, newPassword: to }, false);
      change(user.password, second).its('status').should('eq', 200);
      change(second, user.password).then(({ status, body }) => {
        expect(status).to.eq(400);
        expect(body.error.code).to.eq('liberiaemr.passwordRefused');
        expect(body.error.message).to.match(reason);
      });
      [
        { url: `${REST}/password/${uuid}`, body: { newPassword: user.password } },
        { url: `${REST}/user/${uuid}`, body: { password: user.password } },
      ].forEach(({ url, body }) =>
        admin().then((auth) =>
          api(auth, 'POST', url, body, false).then((answer) => {
            // REST has no status of its own for this refusal.
            expect(answer.status, url).to.eq(500);
            expect(JSON.stringify(answer.body), url).to.match(reason);
          }),
        ),
      );
      cy.task<string>('runbookResetToken', systemId, { log: false }).then((token) => {
        const confirm = (newPassword: string) =>
          cy.request({
            method: 'POST',
            url: '/openmrs/ws/liberiaemr/passwordReset/confirm',
            body: { token, newPassword },
            failOnStatusCode: false,
          });
        confirm(user.password).then(({ status, body }) => {
          expect(status).to.eq(400);
          expect(body.error.message).to.match(reason);
        });
        // Each refusal left the password as it was.
        api({ ...user, password: second }, 'GET', `${REST}/session`).its('body.authenticated').should('eq', true);
        api({ ...user, password: second }, 'GET', PATIENTS).its('status').should('eq', 200);
        const third = runPassword('Third');
        confirm(third).its('status').should('eq', 200);
        worksWith({ ...user, password: second }, third);
      });
    });
  });
});
