'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-form-engine-blank-answers.cjs');

// The functions the patch changes, as compiled in chunk 5708.js of 12.3.4 after the patches before it.
const number =
  'let l2=({value:D,setFieldValue:g})=>{let f=(0,$.useCallback)(e=>void 0===e||isNaN(Number(e))?void 0:Number(e),[]),' +
  'u=(0,$.useCallback)((e,{value:D})=>{let n=f(D);g(isNaN(n)?void 0:n)},[g,f]);return u};';
const bundle = number;
const patched = patchSource('5708.js', bundle);

const run = (source, name, scope) => (0, eval)(`(function(scope){with(scope){${source};return ${name}}})`)(scope);

test('an emptied number hands over null, and a typed 0 is still 0', () => {
  const enter = (source, value) => {
    const entered = [];
    run(source, 'l2', { $: { useCallback: (callback) => callback } })({ setFieldValue: (next) => entered.push(next) })({}, { value });
    return entered;
  };
  assert.deepEqual(enter(bundle, ''), [0]);
  assert.deepEqual(enter(patched, ''), [null]);
  for (const value of [0, -3, 2.5, 72]) {
    assert.deepEqual(enter(patched, value), [value]);
  }
  assert.deepEqual(enter(patched, '7.5'), [7.5]);
  assert.deepEqual(enter(patched, Number.NaN), [null]);
  assert.deepEqual(enter(patched, undefined), [null]);
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patched), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  for (const [part, label] of [[number, 'handleChange']]) {
    assert.throws(() => patchSource('5708.js', bundle + part), new RegExp(`expected one ${label}, found 2`));
  }
});

test('the assembled app moves to a new directory and import-map entry', (t) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  fs.mkdirSync(path.join(spa, fromDir));
  for (const name of ['5708.js', 'main.js']) {
    fs.writeFileSync(path.join(spa, fromDir, name), bundle);
  }
  const entry = (dir) => JSON.stringify({ imports: { '@openmrs/esm-form-engine-app': `./${dir}/app.js` } });
  fs.writeFileSync(path.join(spa, 'importmap.json'), entry(fromDir));

  main(spa);

  assert.equal(fs.existsSync(path.join(spa, fromDir)), false);
  assert.equal(fs.readFileSync(path.join(spa, toDir, '5708.js'), 'utf8').includes(lock), true);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), entry(toDir));
  assert.throws(() => main(spa), /check the pinned version and the patch order/);
});
