'use strict';

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-form-engine-visit-date.cjs');

// The adapter as compiled in chunk 5708.js of 12.3.4 after the patches before it.
const adapter =
  '{type:"encounterDatetime",component:{transformFieldValue:function(e,D,n){DI(e,D,null)},getInitialValue:function(e,D,n){return D?.encounterDatetime?new Date(D.encounterDatetime):n.sessionDate},' +
  'getPreviousValue:function(e,D,n){return null}}}';
const bundle = `let DI=(e,D)=>{e.sent=D},list=[${adapter}];`;
const patched = patchSource('5708.js', bundle);
const load = (source) => (0, eval)(`(()=>{${source};return list[0].component})()`);

/** Runs `expression` with the patched adapter in a browser in that zone. */
const inZone = (TZ, expression) => {
  const script = `const list=(()=>{${patched};return list})();const adapter=list[0].component;` +
    'const calendar={datePickerFormat:"calendar"},both={datePickerFormat:"both"};' +
    'const send=(f,v)=>{const field={...f};adapter.transformFieldValue(field,v);return field.sent};' +
    'const show=(f,text)=>adapter.getInitialValue(f,{encounterDatetime:text},{});' +
    'const text=(d)=>[d.getFullYear(),d.getMonth()+1,d.getDate(),d.getHours(),d.getMinutes()].join(" ");' +
    `process.stdout.write(JSON.stringify(${expression}))`;
  const { status, stdout, stderr } = spawnSync(process.execPath, ['-e', script], { encoding: 'utf8', env: { ...process.env, TZ } });
  assert.equal(status, 0, stderr);
  return JSON.parse(stdout);
};

test('the day that was picked is sent and shown in every zone', () => {
  for (const zone of ['Africa/Monrovia', 'Africa/Nairobi', 'America/New_York', 'Pacific/Kiritimati']) {
    assert.deepEqual(
      inZone(zone, '[[0,10],[12,0],[23,50]].map(([h,m])=>send(calendar,new Date(2026,10,10,h,m)))'),
      ['2026-11-10T00:10:00.000Z', '2026-11-10T12:00:00.000Z', '2026-11-10T23:50:00.000Z'],
      zone,
    );
    assert.deepEqual(
      inZone(zone, '["00:10","23:50"].map((time)=>text(show(calendar,`2026-11-10T${time}:00.000+0000`)))'),
      ['2026 11 10 0 10', '2026 11 10 23 50'],
      zone,
    );
  }
});

test('nothing changes in Liberia, down to the millisecond', () => {
  assert.deepEqual(
    inZone('Africa/Monrovia', '[send(calendar,new Date(1767000000123)).getTime(),show(calendar,"2025-12-29T09:20:00.123+0000").getTime()]'),
    [1767000000123, 1767000000123],
  );
});

test('a visit date with a time stays the exact moment', () => {
  const moment = '2026-11-10T22:30:00.000Z';
  assert.deepEqual(inZone('Africa/Nairobi', `[send(both,new Date("${moment}")),show(both,"${moment}")]`), [moment, moment]);
});

test('west of the server, a form opened now does not show a later date than now', () => {
  assert.deepEqual(
    inZone('America/New_York', '(()=>{const now=new Date();return [adapter.getInitialValue(calendar,null,{sessionDate:now})===now]})()'),
    [true],
  );
});

test('an empty value stays empty', () => {
  const component = load(patched);
  for (const value of [null, undefined, '']) {
    const field = { datePickerFormat: 'calendar' };
    component.transformFieldValue(field, value);
    assert.equal(field.sent, value);
    assert.equal(component.getInitialValue(field, null, { sessionDate: value }), value);
  }
});

test('a second run and a drifted bundle fail closed', () => {
  const file = [['5708.js', bundle], ['main.js', bundle]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('5708.js', patched), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  assert.throws(() => patchSource('5708.js', bundle + adapter), /expected one EncounterDatetimeAdapter, found 2/);
  assert.throws(() => patchSources(new Map([['5708.js', bundle.replace('n.sessionDate', 'null')], file[1]])), /found 1/);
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
