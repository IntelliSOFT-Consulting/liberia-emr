import { admin, api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * The SMS gateway over REST, no browser (LE-16, ADR 0017). It uses the provider "log", which sends nothing, so
 * no message can leave the server. +231 99 is in no published range of Liberian numbers.
 */

const SMS = `${REST}/liberiaemr/sms`;
const NUMBER = '0990000001';
const run = `${Date.now()}`;
const password = runPassword('Sms');
const ROLES = ['Nurse', 'Systems Administrator'];
const userFor = (role: string): Auth => ({ username: `e2e-sms-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });

const set = (name: string, value: string) => asAdmin('POST', `${REST}/systemsetting/liberiaemr.sms.${name}`, { value });

/** The admin's test request, which the server must answer with this status. */
const refused = (body: Record<string, string>, status: number) =>
  admin().then((auth) =>
    api(auth, 'POST', `${SMS}/test`, body, false).then((response) => {
      expect(response.status).to.eq(status);
      return response;
    }));

describe('The SMS gateway', () => {
  const shipped: Record<string, string> = {};

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    ['enabled', 'provider'].forEach((name) =>
      asAdmin('GET', `${REST}/systemsetting/liberiaemr.sms.${name}?v=full`).then(({ body }) => {
        shipped[name] = body.value ?? '';
      }));
  });

  after(() => {
    cy.then(() => set('enabled', shipped.enabled || 'false'));
    // An empty value may be refused; the gateway is off by now either way.
    admin().then((auth) => api(auth, 'POST', `${REST}/systemsetting/liberiaemr.sms.provider`, { value: shipped.provider }, false));
  });

  it('is off as shipped', () => {
    cy.then(() => expect(shipped).to.deep.equal({ enabled: 'false', provider: '' }));
    asAdmin('GET', `${SMS}/status`).its('body').should('include', { enabled: false, sendsNothing: true });
    asAdmin('GET', `${SMS}/status`).its('body.problems').should('have.length', 1);
    refused({ to: NUMBER }, 503).its('body.reason').should('eq', 'SWITCHED_OFF');
    asAdmin('GET', `${SMS}/reminders`).its('body').should('include', { enabled: false, sendsNothing: true, daysBefore: 1 });
    asAdmin('GET', `${SMS}/reminders`).its('body.days').should('have.length', 0);
  });

  it('records a test message through the log provider, and allows one a minute', () => {
    set('provider', 'log');
    set('enabled', 'true');
    refused({ to: NUMBER, text: 'my own words' }, 400);
    refused({ to: '12' }, 400).its('body.reason').should('eq', 'INVALID_NUMBER');
    asAdmin('POST', `${SMS}/test`, { to: NUMBER }).then(({ status, body }) => {
      expect(status).to.eq(200);
      expect(body).to.include({ status: 'ACCEPTED', provider: 'log', to: '+**********01' });
      asAdmin('GET', `${SMS}/messages?limit=1`).then(({ body: list }) => {
        expect(list.results[0]).to.include({ uuid: body.uuid, purpose: 'TEST', status: 'ACCEPTED', attempts: 1 });
        expect(JSON.stringify(list)).not.to.include('990000001');
      });
    });
    refused({ to: NUMBER }, 429).its('body.reason').should('eq', 'LIMIT_REACHED');
    asAdmin('GET', `${SMS}/status`).its('body').should('include', { enabled: true, sendsNothing: true });
  });

  ROLES.forEach((role) => {
    it(`${role}: refused`, () => {
      ['status', 'balance', 'messages', 'reminders'].forEach((path) =>
        api(userFor(role), 'GET', `${SMS}/${path}`, undefined, false).its('status').should('eq', 403));
      api(userFor(role), 'POST', `${SMS}/test`, { to: NUMBER }, false).its('status').should('eq', 403);
    });
  });
});
