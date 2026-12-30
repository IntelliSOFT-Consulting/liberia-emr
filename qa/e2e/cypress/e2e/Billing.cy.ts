import { byName, type Context, patientWithVisit, voidPatient } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, makeProvider, REST, runPassword } from '../support/users';

/**
 * The cashier's work over REST (LE-34, LE-654), as a Finance user: a bill takes its price from the
 * price list whatever the request says, part payments in cash and mobile money settle it, and a
 * saved bill keeps its price when the list changes.
 */

const finance: Auth = { username: `e2e-finance-${Date.now()}`, password: runPassword('Bill') };
const BILLING = `${REST}/billing`;

/** The three messages of BillLinePriceInterceptor. */
const REFUSED = /not in the price list|quantity on a bill must be at least 1|needs a service or an item/;

type Price = { uuid: string; name: string; price: number; paymentMode: { uuid: string } };

describe('Bills', () => {
  let context: Context;
  let cashier: string;
  let cashPoint: string;
  let service: { uuid: string; servicePrices: Array<Price> };
  const modes: Record<string, string> = {};

  before(() => {
    createUser(finance, ['Finance']);
    makeProvider(finance).then((uuid) => { cashier = uuid; });
    patientWithVisit('F', '1988-11-02').then((created) => { context = created; });
    asAdmin('GET', `${BILLING}/cashPoint?v=default`).then(({ body }) => {
      cashPoint = body.results.find((row: { name: string }) => /Careysburg/.test(row.name)).uuid;
    });
    asAdmin('GET', `${BILLING}/paymentMode?v=default`).then(({ body }) => {
      ['Cash', 'Mobile Money'].forEach((name) => { modes[name] = byName(body.results, name); });
    });
    asAdmin('GET', `${BILLING}/billableService?v=custom:(uuid,name,servicePrices:(uuid,name,price,paymentMode))`).then(({ body }) => {
      service = body.results.find((row: { name: string }) => row.name === 'Registration');
      expect(service, 'Registration service').to.exist;
    });
  });

  after(() => voidPatient(context?.patient));

  const line = (overrides: Record<string, unknown> = {}) => ({
    quantity: 1, price: Number(service.servicePrices[0].price), lineItemOrder: 0, status: 'PENDING', billableService: service.uuid, ...overrides,
  });
  const bill = (lineItem: Record<string, unknown>) =>
    api(finance, 'POST', `${BILLING}/bill`, {
      cashPoint, cashier, patient: context.patient, visit: context.visit, status: 'PENDING', payments: [], lineItems: [lineItem],
    }, false);
  const bills = () => asAdmin('GET', `${BILLING}/bill?patient=${context.patient}&v=custom:(uuid)&limit=100`).its('body.results');

  it('refuses another price, a quantity below 1 and a line with no service, and stores no bill', () => {
    bills().then((before) => {
      const listed = Number(service.servicePrices[0].price);
      const { billableService: _none, ...unnamed } = line();
      [line({ price: listed - 1 }), line({ price: 0 }), line({ price: listed + 1 }), line({ quantity: 0 }), line({ quantity: -1 }), unnamed]
        .forEach((lineItem) => {
          bill(lineItem).then(({ status, body }) => {
            expect(status, JSON.stringify(lineItem)).to.be.at.least(400);
            expect(JSON.stringify(body), 'refused by the price rule, not for another reason').to.match(REFUSED);
          });
        });
      bills().should('have.length', before.length);
    });
  });

  it('bills a service at its listed price and settles it with cash and mobile money', () => {
    bill(line()).then(({ status, body }) => {
      expect(status, JSON.stringify(body.error?.message ?? '')).to.eq(201);
      const total = Number(service.servicePrices[0].price);
      const pay = (mode: string, amount: number) =>
        api(finance, 'POST', `${BILLING}/bill/${body.uuid}/payment`, { instanceType: modes[mode], amount, amountTendered: amount, attributes: [] }, false)
          .then((paid) => expect(paid.status, `${mode}: ${JSON.stringify(paid.body.error?.message ?? '')}`).to.be.oneOf([200, 201]));
      const stored = () => asAdmin('GET', `${BILLING}/bill/${body.uuid}?v=full`).its('body');
      stored().then((saved) => expect(Number(saved.lineItems[0].price)).to.eq(total));
      pay('Cash', total / 2);
      stored().then((saved) => expect(saved.status, 'part paid').not.to.eq('PAID'));
      pay('Mobile Money', total / 2);
      stored().then((saved) => {
        expect(saved.status, 'settled').to.eq('PAID');
        expect(saved.payments, 'two payments').to.have.length(2);
      });
    });
  });

  it('keeps a saved bill\'s price when the price list changes', () => {
    const listed = Number(service.servicePrices[0].price);
    const setPrice = (price: number) =>
      asAdmin('POST', `${BILLING}/billableService/${service.uuid}`, {
        servicePrices: service.servicePrices.map((row) => ({ uuid: row.uuid, name: row.name, price, paymentMode: row.paymentMode.uuid })),
      });
    bill(line()).then(({ status, body }) => {
      expect(status, JSON.stringify(body.error?.message ?? '')).to.eq(201);
      setPrice(listed + 50);
      asAdmin('GET', `${BILLING}/bill/${body.uuid}?v=full`).then(({ body: saved }) => {
        expect(Number(saved.lineItems[0].price), 'the saved bill').to.eq(listed);
      });
      bill(line({ price: listed })).then((old) => {
        expect(old.status, 'the old price').to.be.at.least(400);
        expect(JSON.stringify(old.body)).to.match(REFUSED);
      });
      bill(line({ price: listed + 50 })).its('status').should('eq', 201);
      setPrice(listed);
      bill(line({ price: listed })).its('status').should('eq', 201);
    });
  });
});
