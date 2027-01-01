import AuthenticationPage from '../pages/AuthenticationPage';
import { type Context, patientWithVisit, voidPatient } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * The login app in the browser, without kept sessions: who is taken where after signing in (LE-683), and which characters a
 * password may hold (LE-688). The rules of the server are in PasswordChange.cy.ts.
 */

const WAIT = { timeout: 60000 };
const run = `${Date.now()}`;
const password = runPassword('Pages');
const userFor = (role: string, suffix = ''): Auth => ({ username: `e2e-pages-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}${suffix}-${run}`, password });

describe('After signing in (LE-683)', () => {
  const first = userFor('Nurse');
  const second = userFor('Clinician');
  const page = new AuthenticationPage();
  let client: Context;
  let name: string;
  const chart = () => `/openmrs/spa/patient/${client.patient}/chart/patient-summary`;

  before(() => {
    createUser(first, ['Nurse']);
    createUser(second, ['Clinician']);
    patientWithVisit('F', '1993-05-25').then((created) => { client = created; });
    cy.then(() => asAdmin('GET', `${REST}/person/${client.patient}?v=custom:(display)`)).then(({ body }) => { name = body.display; });
  });
  after(() => voidPatient(client?.patient));
  beforeEach(() => cy.clearCookies());

  /** Signs in on the login page that is open now. */
  const signIn = (user: Auth) => {
    page.verifyLoginPageLoaded();
    page.login(user.username, user.password);
  };
  const isSignedIn = (user: Auth) =>
    cy.window().then((browser) => cy.wrap(browser.fetch(`${REST}/session`).then((answer) => answer.json()), { timeout: 30000 }))
      .its('user.username').should('eq', user.username);
  const startPage = () => {
    cy.location('pathname', WAIT).should('match', /^\/openmrs\/spa\/home/);
    // Time to be taken elsewhere.
    cy.wait(5000);
    cy.location('pathname').should('match', /^\/openmrs\/spa\/home/);
    cy.then(() => cy.get('body').should('not.contain.text', name));
  };
  const openChart = () => {
    page.visitPage();
    signIn(first);
    cy.then(() => cy.visit(chart()));
    cy.then(() => cy.contains(name, WAIT).should('be.visible'));
  };
  type Marked = Cypress.AUTWindow & { e2eOldPage?: boolean };
  /** Leaves, and waits until the login page has loaded itself again, as it does once after a sign-out (LE-670). */
  const leaveBy = (leave: () => unknown) => {
    cy.window().then((browser) => { (browser as Marked).e2eOldPage = true; });
    leave();
    cy.location('pathname', WAIT).should('eq', '/openmrs/spa/login');
    cy.window(WAIT).should((browser) => expect((browser as Marked).e2eOldPage, 'the page that the first user left').to.eq(undefined));
  };
  const logOut = () => cy.window().then((browser) => browser.history.pushState({}, '', '/openmrs/spa/logout'));
  const goIdle = () => cy.window().then((browser) => {
    browser.localStorage.setItem('liberiaemr.lastHumanActivityAt', String(Date.now() - 60 * 60 * 1000));
    browser.dispatchEvent(new (browser as unknown as typeof globalThis).Event('focus'));
  });

  ([['signs out', logOut], ['is signed out as idle', goIdle]] as const).forEach(([what, leave]) => {
    it(`the next user gets the start page, not the chart that was open when the first user ${what}`, () => {
      openChart();
      leaveBy(leave);
      signIn(second);
      startPage();
      isSignedIn(second);
    });
  });

  it('the same user gets the chart back after an idle sign-out', () => {
    openChart();
    // An idle chart has no requests under way. One that the server refuses after the sign-out would itself lead to the login page.
    cy.wait(15000);
    leaveBy(goIdle);
    cy.window(WAIT).should((browser) => {
      const kept = JSON.stringify(browser.history.state);
      expect(browser.history.state?.usr?.referrer, `the page kept by the login page, in ${kept}`).to.contain(`/patient/${client.patient}/chart`);
      expect(browser.history.state?.usr?.owner, `whose page it is, in ${kept}`).to.match(/^[0-9a-f-]{36}$/);
    });
    signIn(first);
    cy.then(() => cy.location('pathname', WAIT).should('contain', `/patient/${client.patient}/chart`));
    cy.then(() => cy.contains(name, WAIT).should('be.visible'));
  });

  it('a user who opened a link before signing in gets that page', () => {
    cy.then(() => cy.visit(chart()));
    cy.location('pathname', WAIT).should('eq', '/openmrs/spa/login');
    signIn(second);
    cy.then(() => cy.location('pathname', WAIT).should('contain', `/patient/${client.patient}/chart`));
  });
});

describe('Characters of a password (LE-688)', () => {
  const COLON = 'Password must not contain a colon (:).';
  const page = new AuthenticationPage();

  it('a colon is refused on the page before anything is sent, and accents and other scripts sign in', () => {
    const user = userFor('Nurse', 'characters');
    const withColon = runPassword('Colon:');
    const special = `éñł-水-${runPassword('Word')}`;
    createUser(user, ['Nurse']);

    cy.clearCookies();
    page.visitPage();
    page.verifyLoginPageLoaded();
    page.login(user.username, user.password);
    cy.visit('/openmrs/spa/change-password');
    cy.intercept('POST', '**/ws/rest/v1/password**').as('change');
    const fill = (next: string) => {
      cy.get('#oldPassword', WAIT).clear().type(user.password, { log: false });
      cy.get('#newPassword').clear().type(next, { log: false });
      cy.get('#passwordConfirmation').clear().type(next, { log: false });
      cy.get('form').contains('button', 'Change password').click();
    };
    cy.contains('or a colon (:).', WAIT).should('exist');
    fill(withColon);
    cy.contains(COLON).should('be.visible');
    cy.wait(2000);
    cy.get('@change.all').should('have.length', 0);

    fill(special);
    cy.wait('@change', { timeout: 30000 }).its('response.statusCode').should('be.within', 200, 204);

    // The old password is gone, and the new one signs in on the login page.
    cy.then(() => api(user, 'GET', `${REST}/session`)).its('body.authenticated').should('eq', false);
    cy.clearCookies();
    cy.clearLocalStorage();
    page.visitPage();
    page.verifyLoginPageLoaded();
    page.login(user.username, special);
    cy.window().then((browser) => cy.wrap(browser.fetch(`${REST}/session`).then((answer) => answer.json()), { timeout: 30000 }))
      .its('user.username').should('eq', user.username);
  });
});
