'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { calculateRow, fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-form-engine-reopened-rows.cjs');

// The functions the patch changes, as compiled in chunk 5708.js of 12.3.4. DP clears a submission,
// Dk is isEmpty, oR clones a row, oW holds the claimed answers, ns evaluates an expression.
const adapter =
  'let oG={transformFieldValue:(e,D,n)=>(DP(e),!e.meta.initialValue?.omrsObject&&Dk(D))?null:DT(e,"checkbox")?o1(e,Array.isArray(D)?D:[D]):DT(e,"file")?o0(e,D):' +
  '!Dk(D)&&oX(e,D)?DI(e,oZ(e,D),void 0):e.meta.initialValue?.omrsObject&&Dk(D)?DI(e,void 0,oQ(e.meta.initialValue.omrsObject)):Dk(D)?null:DI(e,oJ(e,D),void 0),tearDown:function(){oW=[]}};';
const hydrate =
  'async function f_(e,D,n,S){let g=1,{formFieldAdapters:t}=S,a=D.obs;return Promise.all(a.map(async D=>{let a=oR(e,D,g++);return await Promise.all(a.questions.map(async g=>' +
  '{n[g.id]=await t[e.type].getInitialValue(g,{obs:[D]},S)})),oW.push(D.uuid),[a,...a.questions]})).then(e=>e.flat())}';
const calculate =
  'async function fH(e,D,n){let{formFields:S,sessionMode:g,patient:t,visit:a}=n,r=e.questionOptions.calculate.calculateExpression,l={value:e,type:"field"},o={mode:g,patient:t,visit:a},' +
  'f=await ns(r,l,S,D,o);Dk(f)||(D[e.id]=f)}';
const validate =
  'function fG(e){let{formFields:D}=e;return D.filter(e=>!e.isHidden&&!e.isParentHidden&&!e.isDisabled&&!e.meta.submission?.unspecified)}';
const repeat =
  'let f8=({e,rows:D,removed:s,r,h,n,c,d,S})=>{let m=e=>{r[e.type]?.transformFieldValue(e,null,S),e.meta.repeat={...e.meta.repeat||{},wasDeleted:!0},"obsGroup"===e.type&&e.questions.forEach(D=>' +
  '{D.meta.repeat={...e.meta.repeat||{},wasDeleted:!0},r[D.type]?.transformFieldValue(D,null,S)}),n(D.filter(D=>D.id!==e.id)),c([...s,e]),d(e.id)};' +
  'return{remove:m,add:()=>{h(D.reduce((D,n)=>{let S=Number(n.id.slice(e.id.length+1));return Number.isFinite(S)?Math.max(D,S):D},0)+1)}}};';
const hook =
  'let iP=(e,D,n)=>{let[S,g]=(0,$.useState)(!0),[t,a]=(0,$.useState)({}),[r,l]=(0,$.useState)(null);return(0,$.useEffect)(()=>{e&&!D&&n.formFields?.length&&Object.keys(n.formFieldAdapters).length&&' +
  '!Object.keys(t).length&&e.getInitialValues(n).then(e=>{a(e),g(!1)}).catch(e=>{console.error(e),l(e),g(!1)})},[e,D,n,t]),{isLoadingInitialValues:S,initialValues:t,error:r}};';
const factory =
  'let dM=({e,u,A,L,i})=>{let{formFields:c,conceptReferences:y}=dp(e),{concepts:h,isLoading:p}=d$(Array.from(y)),m=dv(c,h),v=d_(c),{isLoadingInitialValues:k,initialValues:E,error:O}=iP(u,A||L||p,i);return k};';
const bundle = adapter + hydrate + calculate + validate + repeat + hook + factory;

const isEmpty = (value) => value === undefined || value === null || value === '';
const load = (source, names, scope = {}) =>
  (0, eval)(`(function(scope){with(scope){${source};return{${names}}}})`)({
    oW: [], DP: (field) => { field.meta.submission = {}; }, Dk: isEmpty, DT: () => false, o0: null, o1: null,
    oX: (field, value) => !!field.meta.initialValue?.omrsObject && field.meta.initialValue.omrsObject.value !== value,
    oZ: (field, value) => ({ uuid: field.meta.initialValue.omrsObject.uuid, value }), oJ: (_, value) => ({ value }),
    oQ: ({ uuid }) => ({ uuid, voided: true }), DI: (_, value, voided) => value ?? voided, ...scope,
  });
const patched = patchSource('5708.js', bundle);

const question = (id, calculateExpression) => ({ id, meta: {}, questionOptions: calculateExpression ? { calculate: { calculateExpression } } : {} });

/** Reopens two saved rows after the first. Each has a vaccine, a check on it, and a label for the check. */
async function reopen(source, evaluate) {
  const { f_ } = load(source, 'f_', {
    ns: evaluate,
    oR: (_, group, number) => ({
      id: `row_${number}`,
      questions: [question(`vaccine_${number}`), question(`check_${number}`, `check vaccine_${number}`), question(`label_${number}`, `label check_${number}`)],
    }),
  });
  const values = {};
  const getInitialValue = async (field, { obs }) => (field.id.startsWith('vaccine') ? obs[0].vaccine : null);
  const fields = await f_({ type: 'obsGroup' }, { obs: [{ uuid: '1', vaccine: 'td' }, { uuid: '2', vaccine: 'hpv' }] }, values, {
    formFields: [question('date')], formFieldAdapters: { obsGroup: { getInitialValue } }, sessionMode: 'edit',
  });
  return { values, fields: fields.map((field) => field.id) };
}
const evaluate = async (expression, node, fields, values) => {
  const [name, input] = expression.split(' ');
  assert.ok(['date', input, node.value.id].every((id) => fields.some((field) => field.id === id)), 'the row is among the fields');
  return `${name}(${values[input]})`;
};

test('unpatched, the later rows are not calculated', async () => {
  assert.equal((await reopen(bundle, evaluate)).values.check_1, null);
});

test('each later row is calculated from its own answers, in the order of its questions', async () => {
  const { values, fields } = await reopen(patched, evaluate);
  assert.deepEqual(values, {
    vaccine_1: 'td', check_1: 'check(td)', label_1: 'label(check(td))',
    vaccine_2: 'hpv', check_2: 'check(hpv)', label_2: 'label(check(hpv))',
  });
  assert.deepEqual(fields, ['row_1', 'vaccine_1', 'check_1', 'label_1', 'row_2', 'vaccine_2', 'check_2', 'label_2']);
});

test('a calculation that fails or gives nothing leaves its field empty', async (t) => {
  t.mock.method(console, 'error', () => {});
  const { values } = await reopen(patched, async (expression, ...rest) => {
    if (expression === 'check vaccine_1') throw new Error('offline');
    return expression === 'check vaccine_2' ? '' : evaluate(expression, ...rest);
  });
  assert.deepEqual([values.check_1, values.check_2], [null, null]);
  assert.equal(values.label_1, 'label(null)');
});

test('the form\'s own list of fields is not changed by the calculation', async () => {
  const context = { formFields: [question('date')] };
  await calculateRow({ id: 'row_1', questions: [question('check_1', 'x')] }, {}, context, async () => {});
  assert.equal(context.formFields.length, 1);
});

test('editing leaves an unchanged saved answer alone, and still saves a change or a removal', () => {
  const field = () => ({ meta: { initialValue: { omrsObject: { uuid: 'saved', value: 'oral' } } } });
  const edit = { sessionMode: 'edit' };
  assert.deepEqual(load(bundle, 'oG').oG.transformFieldValue(field(), 'oral', edit), { value: 'oral' });
  const { transformFieldValue } = load(patched, 'oG').oG;
  assert.equal(transformFieldValue(field(), 'oral', edit), null);
  assert.deepEqual(transformFieldValue(field(), 'other', edit), { uuid: 'saved', value: 'other' });
  assert.deepEqual(transformFieldValue(field(), null, edit), { uuid: 'saved', voided: true });
  assert.deepEqual(transformFieldValue({ meta: {} }, 'oral', edit), { value: 'oral' });
  // In a new visit the saved answer is one reused from the previous visit, so it is saved again.
  assert.deepEqual(transformFieldValue(field(), 'oral', { sessionMode: 'enter' }), { value: 'oral' });
});

test('the fields of a removed saved row are not validated', () => {
  const formFields = [{ id: 'a', meta: {} }, { id: 'b', meta: { repeat: { wasDeleted: true } } }, { id: 'c', meta: { repeat: {} } }];
  assert.equal(load(bundle, 'fG').fG({ formFields }).length, 3);
  assert.deepEqual(load(patched, 'fG').fG({ formFields }).map((field) => field.id), ['a', 'c']);
});

test('a new row does not take the number of a removed one', () => {
  const next = (source, rows, removed) => {
    let number;
    const as = (id) => ({ id });
    load(source, 'f8').f8({ e: as('row'), rows: rows.map(as), removed: removed.map(as), h: (value) => { number = value; } }).add();
    return number;
  };
  assert.equal(next(bundle, ['row'], ['row_1']), 1);
  assert.equal(next(patched, ['row'], ['row_1']), 2);
  assert.equal(next(patched, ['row', 'row_1'], []), 2);
  assert.equal(next(patched, ['row'], ['other_7']), 1);
});

test('the answers are loaded once, and only for the fields that are shown', () => {
  const run = (source, contexts) => {
    const loads = [];
    const ref = { current: null };
    const $ = { useRef: () => ref, useState: (value) => [value, () => {}], useEffect: (effect) => effect() };
    const processor = { getInitialValues: (context) => { loads.push(context.formFields); return { then: () => ({ catch: () => {} }) }; } };
    const raw = ['raw'];
    const shown = ['shown'];
    const { dM } = load(source, 'dM', {
      $, dp: () => ({ formFields: raw, conceptReferences: [] }), d$: () => ({ concepts: [1], isLoading: false }), dv: () => shown, d_: () => ({}),
    });
    for (const name of contexts) {
      dM({ e: {}, u: processor, A: false, L: false, i: { formFields: { raw, shown }[name], formFieldAdapters: { obs: {} } } });
    }
    return loads.flat();
  };
  // The context is one step behind: when the concepts arrive it still holds the earlier list.
  assert.deepEqual(run(bundle, ['raw', 'shown', 'shown']), ['raw', 'shown', 'shown']);
  assert.deepEqual(run(patched, ['raw', 'shown', 'shown']), ['shown']);
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patched), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  for (const [part, label] of [
    [adapter, 'transformFieldValue'], [hydrate, 'hydrateRepeatField'], [calculate, 'evaluateCalculateExpression'], [validate, 'validateForm'],
    [repeat, 'removeNthRow'], [hook, 'useInitialValues'], [factory, 'FormProcessorFactory'],
  ]) {
    assert.throws(() => patchSource('5708.js', bundle.replace(part, '')), new RegExp(`expected one ${label}, found 0`));
  }
});

test('the real bundle', { skip: !process.env.FORM_ENGINE_DIST && 'set FORM_ENGINE_DIST to its dist' }, () => {
  const dist = process.env.FORM_ENGINE_DIST;
  const names = fs.readdirSync(dist).filter((name) => name.endsWith('.js'));
  const changed = patchSources(new Map(names.map((name) => [name, fs.readFileSync(path.join(dist, name), 'utf8')])));
  assert.deepEqual([...changed.keys()].sort(), ['5708.js', 'main.js']);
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
