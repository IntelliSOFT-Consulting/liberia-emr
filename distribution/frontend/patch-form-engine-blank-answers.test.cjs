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
const group =
  'function fp(e,D){if(D.meta.submission?.voidedValue)return void f$(e,D.meta.submission.voidedValue);let n=oJ(D,null);D.meta.initialValue?.omrsObject&&(n.uuid=D.meta.initialValue.omrsObject.uuid),' +
  'D.questions.forEach(e=>{if("obsGroup"===e.type){let D=[];fp(D,e),f$(n.groupMembers,D)}else DN(e)&&(f$(n.groupMembers,e.meta.submission.newValue),f$(n.groupMembers,e.meta.submission.voidedValue))}),' +
  '(n.groupMembers?.length||n.voided)&&f$(e,n)}function f$(e,D){D&&(Array.isArray(D)?e.push(...D):e.push(D))}';
const bundle = number + group;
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

test('a hidden question in a group sends nothing, and its saved answer is voided', () => {
  const field = (id, hidden, submission, saved) => ({ id, type: 'obs', isHidden: hidden, meta: { submission, initialValue: { omrsObject: saved } } });
  const send = (source, ...questions) => {
    const sent = [];
    const scope = { oJ: () => ({ groupMembers: [] }), DN: ({ meta: { submission } }) => Boolean(submission?.newValue || submission?.voidedValue) };
    run(source, 'fp', scope)(sent, { questions, meta: {} });
    return sent.flatMap((obs) => obs.groupMembers);
  };
  const saved = (uuid) => ({ uuid, formFieldPath: `rfe-forms-${uuid}` });
  const entered = { newValue: { value: 4 } };
  assert.deepEqual(send(bundle, field('a', true, entered)), [{ value: 4 }]);
  assert.deepEqual(send(patched, field('a', true, entered)), []);
  assert.deepEqual(send(patched, field('a', false, entered, saved('s'))), [{ value: 4 }]);
  assert.deepEqual(send(patched, field('a', true)), []);
  assert.deepEqual(send(patched, field('a', true, entered, saved('s'))), [{ uuid: 's', voided: true }]);
  // Once, also when the form itself has emptied the answer.
  assert.deepEqual(send(patched, field('a', true, { voidedValue: { uuid: 's', voided: true } }, saved('s'))), [{ uuid: 's', voided: true }]);
  // A question with several answers.
  assert.deepEqual(send(patched, field('a', true, undefined, [saved('s'), saved('t')])).map((obs) => obs.uuid), ['s', 't']);
  // Without a path the answer may belong to another question.
  assert.deepEqual(send(patched, field('a', true, undefined, { uuid: 's' })), []);
  // A group in a group.
  const inner = (hidden) => ({ ...field('g', hidden, undefined, saved('g')), type: 'obsGroup', questions: [field('a', false, entered)] });
  assert.deepEqual(send(patched, inner(true)), [{ uuid: 'g', voided: true }]);
  assert.deepEqual(send(patched, inner(false)), [{ groupMembers: [{ value: 4 }], uuid: 'g' }]);
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patched), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  for (const [part, label] of [[number, 'handleChange'], [group, 'processObsGroup']]) {
    assert.throws(() => patchSource('5708.js', bundle.replace(part, '')), new RegExp(`expected one ${label}, found 0`));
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
