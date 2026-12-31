'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { fromDir, lock, main, patchSource, patchSources, toDir } = require('./patch-vitals-row-actions.cjs');

// VitalsAndBiometricsActionMenu as compiled in chunk 3703.js of 12.3.4.
const component =
  'var F=function(e){var n=e.encounterUuid,t=e.patient,i=(0,s.useTranslation)().t,r=t.id,p="tablet"===(0,a.useLayoutType)(),' +
  'u=(0,l.useCallback)(function(){(0,a.launchWorkspace2)(d,{workspaceTitle:i("editVitalsAndBiometrics","Edit Vitals and Biometrics"),' +
  'editEncounterUuid:n,formContext:"editing"})},[n,i]),f=(0,l.useCallback)(function(){var e=(0,a.showModal)' +
  '("vitals-biometrics-delete-confirmation-modal",{closeDeleteModal:function(){return e()},encounterUuid:n,patientUuid:r})},[n,r]);' +
  'return o().createElement(c.Wdr,{className:P.layer},o().createElement(c.obU,{"aria-label":i("editOrDeleteVitalsAndBiometrics",' +
  '"Edit or delete Vitals and Biometrics"),align:"left",size:p?"lg":"sm",flipped:!0,id:n},o().createElement(c.XSD,{className:P.menuItem,' +
  'id:"editVitalsAndBiometrics",onClick:u,itemText:i("edit","Edit")}),o().createElement(c.XSD,{className:P.menuItem,' +
  'id:"deleteVitalsAndBiometrics",itemText:i("delete","Delete"),onClick:f,isDelete:!0,hasDivider:!0})))}';
const chunk = `${component},q=t(29492);`;

const VITALS_TYPE = 'vitals-type';
const VITALS_FORM = 'vitals-form';
const config = { vitals: { encounterTypeUuid: VITALS_TYPE, formUuid: VITALS_FORM } };
const saved = (type, form = null) => ({ encounterType: { uuid: type }, form: form && { uuid: form } });

/** The menu cut from a patched file, with stand-ins for React, the framework, Carbon and the styles. */
function mount(source, encounters, settings = config) {
  const from = source.indexOf(`var ${lock}=`);
  const at = source.indexOf('hasDivider:!0})))}', from);
  assert.ok(from >= 0 && at > from);
  const code = source.slice(from, at + 'hasDivider:!0})))}'.length);
  const name = /;var ([\w$]+)=function\([\w$]+\)\{var [\w$]+=[\w$]+\.encounterUuid/.exec(code)[1];
  const requested = [];
  const calls = [];
  let row;
  const react = {
    createElement: (type, props, ...children) => ({ type, props, children }),
    useCallback: (fn) => fn,
    useState: (initial) => [row.state ?? initial, (value) => (row.state = value)],
    useEffect: (fn) => (row.ran ||= (fn(), true)),
  };
  const framework = {
    restBaseUrl: '/ws/rest/v1',
    useConfig: () => settings,
    useLayoutType: () => 'desktop',
    launchWorkspace2: (_, props) => calls.push(['edit', props.editEncounterUuid]),
    showModal: (_, props) => calls.push(['delete', props.encounterUuid]),
    openmrsFetch: (url) => {
      requested.push(url);
      const uuid = /encounter\/([^?]+)\?/.exec(url)[1];
      const found = encounters[uuid];
      return found ? Promise.resolve({ data: { uuid, ...found } }) : Promise.reject(new Error('refused'));
    },
  };
  const everything = { ...react, ...framework, useTranslation: () => ({ t: (_, text) => text }) };
  // Whatever short names the file uses, each is a module, a styles object or the React getter.
  const scope = new Proxy(
    {},
    {
      has: (_, key) => typeof key === 'string' && key.length < 4 && key !== 'Map',
      get: (own, key) =>
        key === Symbol.unscopables ? undefined : own[key] ?? new Proxy(() => react, { get: (__, property) => everything[property] ?? String(property) }),
    },
  );
  const Menu = new Function('scope', `with(scope){${code};return ${name}}`)(scope);
  return {
    calls,
    requested,
    async open(uuid) {
      row = {};
      const render = () => Menu({ encounterUuid: uuid, patient: { id: 'patient' } });
      const first = render();
      await new Promise((resolve) => setImmediate(resolve));
      return { first, menu: render() };
    },
  };
}
const items = (menu) => menu.children[0].children.map((item) => item.props);

const real = process.env.VITALS_DIST;
const sources = real
  ? new Map(fs.readdirSync(real).filter((name) => name.endsWith('.js')).map((name) => [name, fs.readFileSync(path.join(real, name), 'utf8')]))
  : new Map([['3703.js', chunk], ['main.js', chunk]]);

for (const [name, source] of patchSources(sources)) {
  test(`${name}: a row that the vitals form saved keeps Edit and Delete`, async () => {
    const page = mount(source, { own: saved(VITALS_TYPE), engine: saved(VITALS_TYPE, VITALS_FORM) });
    for (const uuid of ['own', 'engine']) {
      const { menu } = await page.open(uuid);
      assert.deepEqual(items(menu).map((item) => item.itemText), ['Edit', 'Delete']);
      items(menu).forEach((item) => item.onClick());
    }
    assert.deepEqual(page.calls, [['edit', 'own'], ['delete', 'own'], ['edit', 'engine'], ['delete', 'engine']]);
  });

  test(`${name}: a row from any other form has no menu`, async () => {
    const page = mount(source, {
      antenatal: saved('anc-type', 'anc-form'),
      triage: saved('triage-type', 'triage-form'),
      noForm: saved('consultation-type'),
      otherForm: saved(VITALS_TYPE, 'other-form'),
    });
    for (const uuid of ['antenatal', 'triage', 'noForm', 'otherForm']) {
      assert.equal((await page.open(uuid)).menu, null, uuid);
    }
  });

  test(`${name}: no menu while the type is unknown`, async () => {
    const page = mount(source, {
      own: saved(VITALS_TYPE), empty: {}, noFormField: { encounterType: { uuid: VITALS_TYPE } },
      blankForm: { encounterType: { uuid: VITALS_TYPE }, form: {} },
    });
    assert.equal((await page.open('own')).first, null);
    for (const uuid of ['empty', 'noFormField', 'blankForm', 'refused', undefined]) {
      assert.equal((await page.open(uuid)).menu, null, String(uuid));
    }
    assert.equal((await mount(source, { own: saved(VITALS_TYPE) }, {}).open('own')).menu, null);
  });

  test(`${name}: an encounter in both tables is asked for once, and again after a failure`, async () => {
    const page = mount(source, { own: saved(VITALS_TYPE) });
    await page.open('own');
    await page.open('own');
    assert.deepEqual(page.requested, ['/ws/rest/v1/encounter/own?v=custom:(uuid,encounterType:(uuid),form:(uuid))']);
    await page.open('refused');
    await page.open('refused');
    assert.equal(page.requested.length, 3);
  });
}

test('a second run and a drifted bundle fail closed', () => {
  const file = [['3703.js', chunk], ['main.js', chunk]];
  assert.equal(patchSources(new Map([...file, ['1.js', 'other']])).size, 2);
  assert.throws(() => patchSource('3703.js', patchSource('3703.js', chunk)), /already patched/);
  assert.throws(() => patchSources(new Map(file.slice(1))), /found 1/);
  assert.throws(() => patchSource('3703.js', chunk.replace('className:P.layer', 'className:P.other')), /found 0/);
  assert.throws(() => patchSource('3703.js', chunk + chunk), /found 2/);
});

test('the real bundle', { skip: !real && 'set VITALS_DIST to its dist' }, () => {
  const changed = patchSources(sources);
  assert.deepEqual([...changed.keys()].sort(), ['3703.js', 'main.js']);
  for (const [name, source] of changed) {
    new Function(source); // still parses
    const menu = new RegExp(`var ${lock}=.*?;var ([\\w$]+)=function\\([\\w$]+\\)\\{var [\\w$]+=[\\w$]+\\.encounterUuid`, 's').exec(source)[1];
    // Vitals with and without notes, and Biometrics.
    const uses = source.match(new RegExp(`createElement\\(${menu.replace(/\$/g, '\\$')},\\{patient:[\\w$]+,encounterUuid:`, 'g'));
    assert.equal(uses.length, 3, name);
  }
});

test('the assembled app moves to a new directory and import-map entry', (t) => {
  const spa = fs.mkdtempSync(path.join(os.tmpdir(), 'spa-'));
  t.after(() => fs.rmSync(spa, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  fs.mkdirSync(path.join(spa, fromDir));
  for (const name of ['3703.js', 'main.js']) {
    fs.writeFileSync(path.join(spa, fromDir, name), chunk);
  }
  const entry = (dir) => JSON.stringify({ imports: { '@openmrs/esm-patient-vitals-app': `./${dir}/app.js` } });
  fs.writeFileSync(path.join(spa, 'importmap.json'), entry(fromDir));

  main(spa);

  assert.equal(fs.existsSync(path.join(spa, fromDir)), false);
  assert.equal(fs.readFileSync(path.join(spa, toDir, '3703.js'), 'utf8').includes(lock), true);
  assert.equal(fs.readFileSync(path.join(spa, 'importmap.json'), 'utf8'), entry(toDir));
  assert.throws(() => main(spa), /check the pinned version/);
});
