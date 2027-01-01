'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-billing-cancelled-payments.cjs');

// The end of mapBillProperties as compiled in main.js of 1.3.1.
const mapper =
  'f=function(e){var t;return Object.assign(Object.assign({},e),{status:e.status,totalAmount:e.total,netAmount:e.amountAfterDiscount,' +
  'tenderedAmount:(null!=(t=null==e?void 0:e.payments)?t:[]).map(function(e){var n;return null!=(n=e.amountTendered)?n:0})' +
  '.reduce(function(e,n){return e+n},0)})}';
const chunk = `var ${mapper};`;
const files = [['990.js', chunk], ['main.js', chunk]];

const real = process.env.BILLING_DIST;

const map = (source) => new Function(`${source}return f`)();
const bill = (...payments) => ({ uuid: 'bill', total: 200, amountAfterDiscount: 200, payments });

test('a voided payment is neither added up nor listed', () => {
  const patched = map(patchSource('main.js', chunk));
  const paid = { uuid: 'a', amountTendered: 150, voided: false };
  const voided = { uuid: 'b', amountTendered: 50, voided: true };
  const original = bill(paid, voided);
  assert.equal(map(chunk)(original).tenderedAmount, 200);
  const mapped = patched(original);
  assert.equal(mapped.tenderedAmount, 150);
  assert.deepEqual(mapped.payments, [paid]);
  assert.equal(original.payments.length, 2, 'the answer of the server is not changed');
  assert.equal(patched(bill(voided)).tenderedAmount, 0);
});

test('a bill without voided payments is as before', () => {
  const patched = map(patchSource('main.js', chunk));
  const original = bill({ amountTendered: 20, voided: false }, { amountTendered: 30 }, { amountTendered: null, voided: false });
  assert.deepEqual(patched(original), map(chunk)(original));
  assert.equal(patched({ uuid: 'bill' }).tenderedAmount, 0);
});

test('a second run and a drifted bundle fail closed', () => {
  assert.equal(patchSources(new Map([...files, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('main.js', patchSource('main.js', chunk)), /already patched/);
  assert.throws(() => patchSources(new Map(files.slice(1))), /found 1/);
  assert.throws(() => patchSource('main.js', chunk.replace('e.payments', 'e.other')), /found 0/);
  assert.throws(() => patchSource('main.js', chunk + chunk), /found 2/);
});

test('the real bundle', { skip: !real && 'set BILLING_DIST to its dist' }, () => {
  const names = fs.readdirSync(real).filter((name) => name.endsWith('.js'));
  const changed = patchSources(new Map(names.map((name) => [name, fs.readFileSync(path.join(real, name), 'utf8')])));
  assert.deepEqual([...changed.keys()].sort(), ['990.js', 'main.js']);
  for (const source of changed.values()) {
    new Function(source); // still parses
  }
});

test('the assembled app moves to a new directory and import-map entry', (t) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  fs.mkdirSync(path.join(spa, fromDir));
  for (const [name, source] of files) {
    fs.writeFileSync(path.join(spa, fromDir, name), source);
  }
  const entry = (dir) => JSON.stringify({ imports: { '@openmrs/esm-billing-app': `./${dir}/app.js` } });
  fs.writeFileSync(path.join(spa, 'importmap.json'), entry(fromDir));

  main(spa);

  assert.equal(fs.existsSync(path.join(spa, fromDir)), false);
  assert.equal(fs.readFileSync(path.join(spa, toDir, '990.js'), 'utf8').includes(lock), true);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), entry(toDir));
  assert.throws(() => main(spa), /check the pinned version/);
});
