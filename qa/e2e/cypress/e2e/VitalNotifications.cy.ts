import {
  answer, type Context, day, formSchema, type FormSchema, now, obs, type ObsPayload, patientWithVisit, saveAs, voidPatient,
} from '../support/clinical-api';
import { api, type Auth, createUser, REST, runPassword } from '../support/users';

/**
 * LE-709, REST, no browser. Birth notifications of twins and a stillbirth: two numbers and not three, the same number on
 * a reprint, which needs a reason, and the history. The card and the paper are checked by hand until the chart extension
 * that holds them is pinned.
 */

const run = `${Date.now()}`;
const password = runPassword('Vital');
const ROLES = ['Midwife', 'Physician Assistant', 'Pharmacist'];
const userFor = (role: string): Auth => ({ username: `e2e-vital-${role.replace(/[^A-Za-z]/g, '').toLowerCase()}-${run}`, password });
const ENDPOINT = `${REST}/liberiaemr/vitalnotifications`;

type Row = { kind: string; encounter: string; record: string; number: string | null; prints: Array<{ by: string; reason: string | null }> };

describe('Birth notifications (LE-709)', () => {
  let context: Context;
  let schema: FormSchema;
  let rows: Array<Row>;

  const list = (role: string) => api(userFor(role), 'GET', `${ENDPOINT}?patient=${context.patient}`, undefined, false);
  const print = (role: string, row: Row, reason?: string) =>
    api(userFor(role), 'POST', ENDPOINT, { encounter: row.encounter, record: row.record, reason }, false);
  const baby = (row: number, outcome: string): ObsPayload => {
    const { value: _none, ...group } = obs(schema, 'baby', undefined, row);
    return {
      ...group,
      groupMembers: [
        obs(schema, 'birth_outcome', answer(schema, 'birth_outcome', outcome), row),
        obs(schema, 'birth_date', day(), row),
        obs(schema, 'sex', answer(schema, 'sex', 'Female'), row),
      ],
    };
  };

  before(() => {
    ROLES.forEach((role) => createUser(userFor(role), [role]));
    patientWithVisit('F', '1996-05-04').then((created) => { context = created; });
    formSchema('3. Third Stage of Labor and Delivery').then((loaded) => { schema = loaded; });
    cy.then(() => saveAs(userFor('Midwife'), schema, context, [baby(0, 'Live birth'), baby(1, 'Fresh stillbirth'), baby(2, 'Live birth')]))
      .then(({ status, body }) => expect(status, JSON.stringify(body?.error?.message ?? '')).to.eq(201));
  });

  after(() => voidPatient(context?.patient));

  it('lists the two live births and no number yet', () => {
    list('Midwife').then(({ status, body }) => {
      expect(status).to.eq(200);
      rows = body.results;
      expect(rows.map(({ kind, number }) => [kind, number])).to.deep.eq([['BIRTH', null], ['BIRTH', null]]);
    });
  });

  it('gives each twin a number, and keeps it on a reprint with a reason', () => {
    const numbers: Array<string> = [];
    cy.then(() => rows.forEach((row) => print('Midwife', row).then(({ status, body }) => {
      expect(status).to.eq(201);
      expect(body.number).to.match(/^BN(-[0-9A-Z]{5}){3}-.$/);
      numbers.push(body.number);
    })));
    cy.then(() => expect(numbers[0]).not.to.eq(numbers[1]));
    cy.then(() => print('Midwife', rows[0])).its('status').should('eq', 409);
    // Reads Labor and Delivery and does not write it.
    cy.then(() => print('Physician Assistant', rows[0], `Lost at ${now()}`)).then(({ status, body }) => {
      expect(status).to.eq(201);
      expect(body.number).to.eq(numbers[0]);
      expect(body.prints).to.have.length(2);
      expect(body.prints[0].reason).to.eq(null);
      expect(body.prints[1].reason).to.match(/^Lost at/);
    });
  });

  it('refuses a role that may not open the delivery', () => {
    list('Pharmacist').its('status').should('eq', 403);
    cy.then(() => print('Pharmacist', rows[0], 'No right')).its('status').should('be.oneOf', [403, 404]);
  });
});
