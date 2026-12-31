import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * Alerts over REST, no browser (LE-683): a user reads their own alerts, sees themself as the recipient, and finds
 * them counted and paged. An administrator reads all of them. The alerts are made here and deleted afterwards.
 */

const run = `${Date.now()}`;
const password = runPassword('Alerts');
const ROLES = ['Nurse', 'Pharmacist', 'Systems Administrator'];
const userFor = (role: string): Auth => ({ username: `e2e-alerts-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

type Recipient = { uuid: string; display: string };
type Alert = { uuid: string; text: string; recipients: Array<Recipient> };
type List = { results: Array<Alert>; totalCount?: number; links?: Array<{ rel: string }> };

/** The names in brackets: OpenMRS shows a user as "Given Family (username)". */
const usernames = (recipients: Array<Recipient>) => recipients.map(({ display }) => display.replace(/^.*\((.*)\)$/, '$1'));
const text = (name: string) => `E2E ${run} ${name}`;
const listed = (body: List) => body.results.map((alert) => alert.uuid);

describe('A user reads their own alerts', () => {
  const users: Record<string, string> = {};
  const alerts: Record<string, Alert> = {};

  const createAlert = (name: string, roles: Array<string>, dateToExpire?: string) =>
    cy.then(() =>
      asAdmin('POST', `${REST}/alert`, {
        text: text(name),
        recipients: roles.map((role) => ({ recipient: users[role] })),
        ...(dateToExpire ? { dateToExpire } : {}),
      }).then(({ body }) => { alerts[name] = body; }));

  before(() => {
    ROLES.forEach((role) => {
      const user = userFor(role);
      createUser(user, [role]);
      asAdmin('GET', `${REST}/user?q=${encodeURIComponent(user.username)}&v=custom:(uuid,username)`).then(({ body }) => {
        const found = body.results.find((row: { username: string }) => row.username === user.username);
        expect(found, user.username).to.exist;
        users[role] = found.uuid;
      });
    });
    ROLES.forEach((role) => createAlert(role, [role]));
    createAlert('shared', ROLES);
    createAlert('expired', ['Nurse'], '2020-01-01');
  });

  after(() => {
    Object.values(alerts).forEach(({ uuid }) => asAdmin('DELETE', `${REST}/alert/${uuid}?purge=true`));
  });

  ROLES.forEach((role) => {
    const user = userFor(role);

    it(`${role}: the list, its count and its pages`, () => {
      cy.then(() => api(user, 'GET', `${REST}/alert?totalCount=true`)).then(({ body }) => {
        expect(listed(body)).to.have.members([alerts[role].uuid, alerts.shared.uuid]);
        expect(body.totalCount).to.eq(2);
      });
      const found: Array<string> = [];
      [0, 1].forEach((startIndex) => {
        cy.then(() => api(user, 'GET', `${REST}/alert?totalCount=true&limit=1&startIndex=${startIndex}`)).then(({ body }) => {
          found.push(...listed(body));
          expect(body.results).to.have.length(1);
          expect(body.totalCount).to.eq(2);
          expect((body as List).links?.some(({ rel }) => rel === 'next') ?? false, 'a next page').to.eq(startIndex === 0);
        });
      });
      cy.then(() => expect(found).to.have.members([alerts[role].uuid, alerts.shared.uuid]));
      cy.then(() => api(user, 'GET', `${REST}/alert?includeExpired=true`)).then(({ body }) => {
        expect(listed(body)).to.have.members(
          [alerts[role].uuid, alerts.shared.uuid, ...(role === 'Nurse' ? [alerts.expired.uuid] : [])]);
      });
    });

    it(`${role}: one alert, and the user as its recipient`, () => {
      ['default', 'full'].forEach((representation) => {
        cy.then(() => api(user, 'GET', `${REST}/alert/${alerts.shared.uuid}?v=${representation}`)).then(({ body }) => {
          expect(body.text).to.eq(text('shared'));
          expect(usernames((body as Alert).recipients)).to.deep.eq([user.username]);
        });
      });
      cy.then(() => api(user, 'GET', `${REST}/alert/${alerts.shared.uuid}/recipient`)).then(({ body }) => {
        expect(usernames(body.results)).to.deep.eq([user.username]);
      });
    });

    it(`${role}: any other alert is not found`, () => {
      ROLES.filter((other) => other !== role).forEach((other) => {
        ['', '?v=full', '/recipient'].forEach((path) => {
          cy.then(() => api(user, 'GET', `${REST}/alert/${alerts[other].uuid}${path}`, undefined, false))
            .its('status').should('eq', 404);
        });
      });
      cy.then(() => api(user, 'GET', `${REST}/alert/00000000-0000-4000-8000-000000000000`, undefined, false))
        .its('status').should('eq', 404);
    });
  });

  it('gives an administrator every alert with all of its recipients', () => {
    cy.then(() => asAdmin('GET', `${REST}/alert/${alerts.shared.uuid}`)).then(({ body }) => {
      expect(usernames((body as Alert).recipients)).to.have.members(ROLES.map((role) => userFor(role).username));
    });
    ROLES.forEach((role) => {
      cy.then(() => asAdmin('GET', `${REST}/alert/${alerts[role].uuid}`)).its('body.text').should('eq', text(role));
    });
  });
});
