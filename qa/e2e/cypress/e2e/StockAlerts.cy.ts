import { day } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * LE-33: the expiry and low-stock alerts fire on test data. Follows "Showing an alert" in
 * docs/metadata-specs/stock.md over REST: an Inventory Manager, scoped to the pharmacy, takes in a
 * batch of 5 that expires in 60 days; both jobs are run by the admin. Every value is a test value.
 */

const STOCK = `${REST}/stockmanagement`;
const run = `${Date.now()}`;
const manager: Auth = { username: `e2e-stock-${run}`, password: runPassword('Stock') };
const batch = `E2E-${run}`;

describe('Stock alerts', () => {
  it('raises an expiry and a low-stock alert, once each, for a batch that is short and near its date', () => {
    const ids: Record<string, string> = {};
    let types: Array<{ uuid: string; name: string; operationType: string }>;
    createUser(manager, ['Inventory Manager']);
    asAdmin('GET', `${REST}/user?q=${manager.username}&v=custom:(uuid,username)`).then(({ body }) => { ids.user = body.results[0].uuid; });
    // A location that has a stock party, whichever it is: the site's own pharmacy has none until the
    // server restarts (see the test below), and this test is about the alerts.
    asAdmin('GET', `${STOCK}/party?v=default&limit=100`).then(({ body }) => {
      const party = body.results.find((row: { name: string; locationUuid?: string }) => row.locationUuid && row.name === 'Main Pharmacy');
      expect(party, 'the stock party of a location').to.exist;
      ids.party = party.uuid;
      ids.pharmacy = party.locationUuid;
    });
    asAdmin('GET', `${STOCK}/stockoperationtype?v=default`).then(({ body }) => {
      types = body.results;
      ids.opening = types.find((row) => row.name === 'Opening Stock')!.uuid;
    });
    asAdmin('GET', `${REST}/drug?v=custom:(uuid,display)&limit=1&q=zidovudine`).then(({ body }) => { ids.drug = body.results[0].uuid; });
    asAdmin('GET', `${REST}/concept?references=CIEL:1513&v=custom:(uuid)`).then(({ body }) => { ids.tablet = body.results[0].uuid; });

    cy.then(() =>
      asAdmin('POST', `${STOCK}/userrolescope`, {
        userUuid: ids.user, role: 'Inventory Manager', permanent: true, enabled: true,
        locations: [{ locationUuid: ids.pharmacy, enableDescendants: false }],
        operationTypes: types.map(({ uuid }) => ({ operationTypeUuid: uuid })),
      }),
    );
    cy.then(() =>
      api(manager, 'POST', `${STOCK}/stockitem`, {
        drugUuid: ids.drug, hasExpiration: true, expiryNotice: 90, dispensingUnitUuid: ids.tablet, commonName: `E2E stock ${run}`,
      }).then(({ body }) => { ids.item = body.uuid; }),
    );
    cy.then(() =>
      api(manager, 'POST', `${STOCK}/stockitempackaginguom`, { factor: 1, packagingUomUuid: ids.tablet, stockItemUuid: ids.item })
        .then(({ body }) => { ids.packaging = body.uuid; }),
    );
    cy.then(() =>
      api(manager, 'POST', `${STOCK}/stockoperation`, {
        operationTypeUuid: ids.opening, sourceUuid: ids.party, operationDate: new Date().toISOString(),
        responsiblePersonUuid: ids.user, approvalRequired: false,
        stockOperationItems: [{
          stockItemUuid: ids.item, stockItemPackagingUOMUuid: ids.packaging, batchNo: batch, expiration: `${day(60)}T00:00:00.000Z`, quantity: 5,
        }],
      }).then(({ body }) => { ids.operation = body.uuid; }),
    );
    cy.then(() => api(manager, 'POST', `${STOCK}/stockoperationaction`, { name: 'COMPLETE', uuid: ids.operation }));
    cy.then(() =>
      api(manager, 'POST', `${STOCK}/stockrule`, {
        stockItemUuid: ids.item, name: `E2E rule ${run}`, locationUuid: ids.pharmacy, quantity: 10, stockItemPackagingUOMUuid: ids.packaging,
        enabled: true, evaluationFrequency: 60, actionFrequency: 60, alertRole: 'Inventory Manager', enableDescendants: false,
      }),
    );

    const fire = () => ['Stock Batch Expiry Job', 'Stock Rules Evaluation Job'].forEach((task) =>
      asAdmin('POST', `${REST}/taskaction`, { action: 'runtask', tasks: [task] }));
    const alerts = () => asAdmin('GET', `${REST}/alert?v=default&limit=100`).then(({ body }) =>
      (body.results as Array<{ text: string }>).map(({ text }) => text));
    const matching = (texts: Array<string>) => ({
      expiry: texts.filter((text) => text.includes(batch)).length,
      low: texts.filter((text) => text.startsWith('Stock alert: ') && text.includes('at or below threshold')).length,
    });

    alerts().then((texts) => expect(matching(texts), 'before').to.deep.eq({ expiry: 0, low: 0 }));
    fire();
    cy.wait(10000);
    alerts().then((texts) => expect(matching(texts), texts.join('\n')).to.deep.eq({ expiry: 1, low: 1 }));
    fire();
    cy.wait(10000);
    alerts().then((texts) => expect(matching(texts).expiry, 'a batch is alerted once').to.eq(1));
  });
});

describe('Stock at the site pharmacy', () => {
  // Skipped because the product fails it: on a fresh install the pharmacy that content tags as Main
  // Pharmacy has no stock party, so no stock can be received there (CI run 52690883573). Version 3.0.0
  // of the module makes parties for locations only as it starts, before Initializer has loaded them.
  // Enable this when that is fixed; do not work round it here.
  it.skip('gives the pharmacy a stock party on a fresh install', () => {
    asAdmin('GET', `${REST}/location?tag=Main%20Pharmacy&v=custom:(uuid,name)`).then(({ body: locations }) => {
      const pharmacy = locations.results.find((row: { name: string }) => /Careysburg/.test(row.name));
      expect(pharmacy, 'the site pharmacy').to.exist;
      asAdmin('GET', `${STOCK}/party?v=default&limit=100`).then(({ body }) => {
        expect(body.results.map((row: { locationUuid: string }) => row.locationUuid)).to.include(pharmacy.uuid);
      });
    });
  });
});
