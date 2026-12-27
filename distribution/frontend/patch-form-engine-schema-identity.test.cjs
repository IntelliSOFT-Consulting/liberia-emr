'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { anchor, fromDir, lock, main, patchSources, replacement, toDir } = require('./patch-form-engine-schema-identity.cjs');

// The FormRenderer lines around the anchor, as compiled in chunk 999.js of 12.3.4. `x` is
// useFormSchema, which spreads the response into a new object on every call.
const component = `(function(t,x,d){var w,_,C,z;return ${anchor},{schema:_,error:C,isLoading:z}})`;

/** Renders the component code repeatedly, with a useMemo that follows React's dependency rule. */
function renderer(source) {
  let memo;
  const react = {
    useMemo(create, deps) {
      if (!memo || deps.some((dep, i) => !Object.is(dep, memo.deps[i]))) {
        memo = { deps, value: create() };
      }
      return memo.value;
    },
  };
  const render = (0, eval)(source);
  return (response) =>
    render(
      react,
      () => ({ schema: { ...response.data, encounterType: 'visit-type' }, error: undefined, isLoading: false }),
      'form-uuid',
    ).schema;
}

const patchOne = (source) => patchSources(new Map([['999.js', source]])).get('999.js');
const response = (version) => ({ data: { name: '3. Family Planning', version, pages: [{ label: 'Visit' }] } });

test('the unpatched component hands the engine a new schema on every render', () => {
  const render = renderer(component);
  const cached = response('2.3');
  assert.notEqual(render(cached), render(cached));
});

test('the patched component keeps the schema object across renders and revalidation', () => {
  const render = renderer(patchOne(component));
  const cached = response('2.3');
  const first = render(cached);
  assert.equal(render(cached), first);
  assert.equal(render(response('2.3')), first);
  assert.deepEqual(first, { ...cached.data, encounterType: 'visit-type' });
});

test('a schema whose content changed is passed on', () => {
  const render = renderer(patchOne(component));
  const first = render(response('2.3'));
  const next = render(response('2.4'));
  assert.notEqual(next, first);
  assert.equal(next.version, '2.4');
});

test('a second run and a drifted bundle fail closed', () => {
  const once = patchOne(component);
  assert.equal(once.split(lock).length - 1, 1);
  assert.equal(once.includes(replacement), true);
  assert.throws(() => patchOne(once), /already patched/);
  assert.throws(() => patchOne('no schema hook here'), /found 0/);
  assert.throws(() => patchOne(anchor + anchor), /found 2/);
});

test('the assembled app moves to a new directory and import-map entry', (t) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  fs.mkdirSync(path.join(spa, fromDir));
  fs.writeFileSync(path.join(spa, fromDir, '999.js'), component);
  const entry = (dir) => JSON.stringify({ imports: { '@openmrs/esm-form-engine-app': `./${dir}/app.js` } });
  fs.writeFileSync(path.join(spa, 'importmap.json'), entry(fromDir));

  main(spa);

  assert.equal(fs.existsSync(path.join(spa, fromDir)), false);
  assert.equal(fs.readFileSync(path.join(spa, toDir, '999.js'), 'utf8').includes(replacement), true);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), entry(toDir));
  assert.throws(() => main(spa), /check the pinned version and the patch order/);
});
