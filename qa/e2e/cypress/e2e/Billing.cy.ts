import { byName, type Context, patientWithVisit, voidPatient } from '../support/clinical-api';
import { api, asAdmin, type Auth, createUser, makeProvider, REST, runPassword } from '../support/users';

/**
 * The cashier's work over REST (LE-34, LE-654), as a Finance user: a bill takes its price from the
 * price list whatever the request says, part payments in cash and mobile money settle it, and a
 * saved bill keeps its price when the list changes. At the end of the day a cashier reads their own
 * takings, and the Facility in-charge everyone's. A saved payment stays, and only the Facility in-charge
 * cancels one, with a reason (LE-693).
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
  const pay = (billUuid: string, mode: string, amount: number) =>
    api(finance, 'POST', `${BILLING}/bill/${billUuid}/payment`, { instanceType: modes[mode], amount, amountTendered: amount, attributes: [] }, false)
      .then((paid) => expect(paid.status, `${mode}: ${JSON.stringify(paid.body.error?.message ?? '')}`).to.be.oneOf([200, 201]));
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
      const stored = () => asAdmin('GET', `${BILLING}/bill/${body.uuid}?v=full`).its('body');
      stored().then((saved) => expect(Number(saved.lineItems[0].price)).to.eq(total));
      pay(body.uuid, 'Cash', total / 2);
      stored().then((saved) => expect(saved.status, 'part paid').not.to.eq('PAID'));
      pay(body.uuid, 'Mobile Money', total / 2);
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

  it('keeps a saved payment, and lets only the Facility in-charge cancel it, with a reason', () => {
    const TAKINGS = `${REST}/liberiaemr/takings`;
    const [head, other] = ['Facility in-charge', 'Systems Administrator'].map((role, index) => {
      const user: Auth = { username: `e2e-cancel${index}-${Date.now()}`, password: runPassword('Void') };
      createUser(user, [role]);
      return user;
    });
    bill(line()).then(({ status, body }) => {
      expect(status, JSON.stringify(body.error?.message ?? '')).to.eq(201);
      const total = Number(service.servicePrices[0].price);
      pay(body.uuid, 'Cash', total);
      const stored = () => asAdmin('GET', `${BILLING}/bill/${body.uuid}?v=full`).its('body');
      stored().then((paid) => {
        const payment = paid.payments[0].uuid;
        const url = `${BILLING}/bill/${body.uuid}/payment/${payment}`;
        const refused = (user: Auth, method: string, path: string, content?: unknown) => {
          api(user, method, path, content, false).its('status').should('be.at.least', 400);
          stored().then((now) => {
            expect(now.status, `${method} ${path}`).to.eq('PAID');
            expect(now.payments.map((row: { uuid: string; voided: boolean }) => [row.uuid, row.voided])).to.deep.eq([[payment, false]]);
          });
        };
        [finance, other].forEach((user) => refused(user, 'DELETE', `${url}?reason=Entered%20twice`));
        [finance, other, head].forEach((user) => {
          refused(user, 'DELETE', `${url}?purge=true`);
          refused(user, 'DELETE', `${BILLING}/bill/${body.uuid}?purge=true`);
          refused(user, 'POST', `${BILLING}/bill/${body.uuid}`, { payments: [] });
          refused(user, 'POST', `${BILLING}/bill/${body.uuid}/payment`, { instanceType: modes.Cash, amount: total, amountTendered: -total, attributes: [] });
        });
        refused(head, 'DELETE', url);
        refused(head, 'DELETE', `${url}?reason=%20`);

        api(finance, 'GET', TAKINGS).then(({ body: before }) => {
          api(head, 'DELETE', `${url}?reason=Entered%20twice`).its('status').should('eq', 204);
          stored().then((now) => {
            expect(now.status, 'the bill waits for payment again').to.eq('POSTED');
            expect(now.payments[0].voided).to.eq(true);
          });
          api(finance, 'GET', TAKINGS).then(({ body: after }) => {
            expect(after.mayCancel).to.eq(false);
            expect(after.total).to.deep.eq({ count: before.total.count - 1, amount: before.total.amount - total });
            const cancelled = after.voided.find((row: { uuid: string }) => row.uuid === payment);
            expect(cancelled.voidReason).to.eq('Entered twice');
            expect(cancelled.voidedBy).to.contain(head.username);
          });
          api(head, 'GET', TAKINGS).its('body.mayCancel').should('eq', true);
        });
        pay(body.uuid, 'Mobile Money', total);
        stored().its('status').should('eq', 'PAID');
      });
    });
  });

  it('gives each cashier their own takings of the day, the Facility in-charge all of them, and a nurse none', () => {
    const TAKINGS = `${REST}/liberiaemr/takings`;
    const [other, head, nurse] = ['Finance', 'Facility in-charge', 'Nurse'].map((role, index) => {
      const user: Auth = { username: `e2e-takings${index}-${Date.now()}`, password: runPassword('Take') };
      createUser(user, [role]);
      return user;
    });
    bill(line()).then(({ status, body }) => {
      expect(status, JSON.stringify(body.error?.message ?? '')).to.eq(201);
      const half = Number(service.servicePrices[0].price) / 2;
      pay(body.uuid, 'Cash', half);
      pay(body.uuid, 'Mobile Money', half);
      asAdmin('GET', `${BILLING}/bill/${body.uuid}?v=full`).then(({ body: saved }) => {
        const receipt = saved.receiptNumber;
        type Row = { receiptNumber: string; mode: string; amount: number };
        const ofBill = (day: { payments: Array<Row> }) =>
          day.payments.filter((row) => row.receiptNumber === receipt).map(({ mode, amount }) => [mode, amount]).sort();
        const paid = [['Cash', half], ['Mobile Money', half]];

        api(finance, 'GET', TAKINGS).then(({ body: own }) => {
          expect(own.scope).to.eq('own');
          expect(ofBill(own)).to.deep.eq(paid);
          expect(own.cashiers, 'nobody else is named').to.have.length(1);
          const sum = own.payments.reduce((total: number, row: Row) => total + row.amount, 0);
          expect(own.total).to.deep.eq({ count: own.payments.length, amount: sum });
          expect(JSON.stringify(own), 'no client').not.to.contain(context.patient);

          api(finance, 'GET', `${TAKINGS}/export`).then((file) => {
            expect(file.headers['content-type']).to.contain('text/csv');
            // A line for the columns, and one for each payment, cancelled or not. The test above cancels one.
            expect(file.body.trim().split('\r\n')).to.have.length(1 + own.payments.length + own.voided.length + own.refunds.length);
          });
          // Another cashier: an empty day of their own, and nothing of this one's however they ask.
          api(other, 'GET', TAKINGS).then(({ body: empty }) => {
            expect(empty.scope).to.eq('own');
            expect(empty.total).to.deep.eq({ count: 0, amount: 0 });
          });
          ['', '/export'].forEach((path) => {
            api(other, 'GET', `${TAKINGS}${path}?cashier=${own.cashier}`, undefined, false).then((refused) => {
              expect(refused.status, `another cashier${path}`).to.eq(403);
              expect(JSON.stringify(refused.body)).not.to.contain(receipt);
            });
            api(nurse, 'GET', `${TAKINGS}${path}`, undefined, false).its('status').should('eq', 403);
          });

          api(head, 'GET', TAKINGS).then(({ body: all }) => {
            expect(all.scope).to.eq('all');
            expect(ofBill(all)).to.deep.eq(paid);
            expect(all.cashiers.map((row: { uuid: string }) => row.uuid)).to.include(own.cashier);
            expect(all.total.count).to.be.at.least(own.total.count);
          });
          api(head, 'GET', `${TAKINGS}?cashier=${own.cashier}`).then(({ body: one }) => {
            expect(one.total).to.deep.eq(own.total);
          });
        });
      });
    });
  });
});
