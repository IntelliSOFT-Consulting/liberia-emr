import { asAdmin, REST } from '../support/users';

/**
 * LE-679. The gateway passes on only the addresses that the system needs. The complete tables run
 * against a stub in qa/gateway/verify-addresses.sh; here a sample of them meets the real server.
 * This stack leaves LEGACY_ADMIN_UI unset, as production does.
 */

const MISSING = '00000000-0000-4000-8000-000000000000';

const get = (url: string, options: Partial<Cypress.RequestOptions> = {}) =>
  cy.request({ url, failOnStatusCode: false, followRedirect: false, ...options });

/** The gateway's own 404, not one from the backend. */
const refused = (response: Cypress.Response<unknown>, address: string) => {
  expect(response.status, address).to.eq(404);
  expect(String(response.body), `${address}: answered by the gateway`).to.match(/<center>nginx/);
};

describe('Addresses the gateway passes on (LE-679)', () => {
  it('opens the application from the bare address', () => {
    ['/openmrs', '/openmrs/'].forEach((address) => {
      get(address).then((response) => {
        expect(response.status, address).to.eq(302);
        expect(response.redirectedToUrl, address).to.match(/\/openmrs\/spa\/$/);
      });
    });
    get('/openmrs/spa/').its('status').should('eq', 200);
  });

  it('answers on the needed addresses', () => {
    get('/openmrs/health/started').its('status').should('eq', 200);
    asAdmin('GET', `${REST}/session`).its('body.authenticated').should('eq', true);
    asAdmin('GET', `${REST}/systemsetting/locale.allowed.list?v=full`).its('body.property').should('eq', 'locale.allowed.list');
    asAdmin('GET', `${REST}/module?v=custom:(uuid,started)`).its('body.results').should('not.be.empty');
    asAdmin('GET', '/openmrs/ws/fhir2/R4/metadata').its('body.resourceType').should('eq', 'CapabilityStatement');
  });

  it('serves the address fields of the registration form', () => {
    const ajax = '/openmrs/module/addresshierarchy/ajax';
    asAdmin('GET', `${ajax}/getOrderedAddressHierarchyLevels.form`).its('body').should('be.an', 'array').and('not.be.empty');
    asAdmin('GET', `${ajax}/getChildAddressHierarchyEntries.form?searchString=`).its('status').should('eq', 200);
    asAdmin('GET', `${ajax}/getPossibleFullAddresses.form?separator=${encodeURIComponent(' > ')}&searchString=a`)
      .its('status').should('eq', 200);
  });

  it('serves the logo of printed stock documents', () => {
    get('/openmrs/moduleResources/stockmanagement/assets/print-logo.svg').then(({ status, body }) => {
      expect(status).to.eq(200);
      expect(String(body)).to.contain('<svg');
    });
  });

  it('passes on a password reset, an attachment and a report download, and the server answers', () => {
    // Nothing exists under these names, so the server refuses each in its own words.
    cy.request({ method: 'POST', url: '/openmrs/ws/liberiaemr/passwordReset/confirm', body: {}, failOnStatusCode: false })
      .then(({ body }) => expect(JSON.stringify(body)).not.to.match(/<center>nginx/));
    [`${REST}/attachment/${MISSING}/bytes`, `${REST}/reportingrest/downloadReport?reportRequestUuid=${MISSING}`].forEach((address) => {
      get(address).then(({ body }) => expect(JSON.stringify(body), address).not.to.match(/<center>nginx/));
    });
  });

  it('answers 404 for any other address, to an administrator too', () => {
    [
      '/openmrs/admin/index.htm', '/openmrs/login.htm', '/openmrs/index.htm', '/openmrs/ms/other', '/openmrs/module/other/other.form',
      '/openmrs/moduleResources/other/other.js', '/openmrs/ws/other.form', '/openmrs/ws/liberiaemr/health', `${REST}/other.portlet`,
      `${REST}/session;a=b`,
    ].forEach((address) => {
      get(address).then((response) => refused(response, address));
      asAdmin('GET', `${REST}/session`);
      get(address).then((response) => refused(response, `${address}, signed in`));
    });
  });
});
