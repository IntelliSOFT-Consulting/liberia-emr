'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-form-engine-repeat-rows.cjs');

// The adapter's callers and findObsByFormField, as compiled in chunk 5708.js of 12.3.4. DF
// flattens groups, oW holds the claimed answers, DT asks for a rendering, oY reads the value.
const bundle =
  'let oW=[],oG={async getInitialValue(e,D,n){let S=o2(DF((D??n.domainObjectValue).obs),oW,e);return DT(e,"file")&&S?.length?o3(e,S):oY(e,S,!0)},' +
  'async getPreviousValue(e,D,n){let S=D??n.previousDomainObjectValue;if(S){let D=oY(e,o2(DF(S.obs),oW,e),!0);if(!Dk(D))return{value:D}}return null}};' +
  'function o2(e,D,n){let S=e.filter(e=>!!DT(n,"file")&&e.formFieldPath==`rfe-forms-${n.id}`||e.formFieldPath==`rfe-forms-${n.id}`&&e.concept.uuid==n.questionOptions.concept);' +
  'if(!S?.length){let S=e.filter(e=>e.concept.uuid==n.questionOptions.concept);return D?.length?S.filter(e=>!D.includes(e.uuid)):S}return S}';

const adapter = (source) =>
  (0, eval)(
    `(function(DF,DT,o3,oY,Dk){${source};return oG})`,
  )((obs) => obs, () => false, null, (_, obs) => obs[0]?.value ?? null, (value) => value === null);

const field = (id, concept) => ({ id, questionOptions: { concept } });
const obs = (value, concept, formFieldPath) => ({ uuid: `obs-${value}`, value, concept: { uuid: concept }, formFieldPath });
const LENGTH = field('length', 'length-concept');
const formFields = [LENGTH, field('weight', 'weight-concept')];

const patched = adapter(patchSource('5708.js', bundle));
const open = (engine, one, saved, fields = formFields) => engine.getInitialValue(one, { obs: saved }, { formFields: fields });

test('unpatched, a blank first row shows the second row\'s answer', async () => {
  assert.equal(await open(adapter(bundle), LENGTH, [obs(41, 'length-concept', 'rfe-forms-length_1')]), 41);
});

test('a blank first row stays blank', async () => {
  const second = [obs(41, 'length-concept', 'rfe-forms-length_1')];
  assert.equal(await open(patched, LENGTH, second), null);
  assert.equal(await patched.getPreviousValue(LENGTH, { obs: second }, { formFields }), null);
  assert.equal(await patched.getPreviousValue(LENGTH, { obs: second }), null);
});

test('each row still finds its own answer', async () => {
  const both = [obs(48, 'length-concept', 'rfe-forms-length'), obs(41, 'length-concept', 'rfe-forms-length_1')];
  assert.equal(await open(patched, LENGTH, both), 48);
  assert.equal(await open(patched, field('length_1', 'length-concept'), both), 41);
});

test('a row saved as the third reopens as the second after a row is removed', async () => {
  const group = [obs(41, 'length-concept', 'rfe-forms-length_2')];
  assert.equal(await open(patched, field('length_1', 'length-concept'), group), 41);
});

test('a blank question does not take the answer of another question on the same concept', async () => {
  const fields = [field('first_date', 'date'), field('last_date', 'date')];
  assert.equal(await open(patched, fields[0], [obs('2026-12-01', 'date', 'rfe-forms-last_date')], fields), null);
});

test('an answer with no path, or with the path of a removed field, is still found', async () => {
  assert.equal(await open(patched, LENGTH, [obs(50, 'length-concept', null)]), 50);
  assert.equal(await open(patched, LENGTH, [obs(50, 'length-concept', 'rfe-forms-old_length')]), 50);
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patchSource('5708.js', bundle)), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  assert.throws(() => patchSource('5708.js', bundle.replace('oW,e),!0', 'oW,e,1),!0')), /expected 2 calls/);
});

test('the real bundle', { skip: !process.env.FORM_ENGINE_DIST && 'set FORM_ENGINE_DIST to its dist' }, () => {
  const dist = process.env.FORM_ENGINE_DIST;
  const names = fs.readdirSync(dist).filter((name) => name.endsWith('.js'));
  const changed = patchSources(new Map(names.map((name) => [name, fs.readFileSync(path.join(dist, name), 'utf8')])));
  assert.deepEqual([...changed.keys()].sort(), ['5708.js', 'main.js']);
  for (const source of changed.values()) {
    assert.equal(source.split('?.formFields)').length - 1, 2);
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
