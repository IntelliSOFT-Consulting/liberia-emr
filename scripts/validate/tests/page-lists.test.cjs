'use strict';

// node --test scripts/validate/tests/page-lists.test.cjs
// With PAGE_APPS=<dir>, as page-lists.cjs reads them, it also changes the pinned bundles.

const assert = require('node:assert/strict');
const { spawnSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { LISTS_FILE, beyond, check, readLists, requests } = require('../page-lists.cjs');

const lists = readLists(fs.readFileSync(path.resolve(__dirname, '../../..', LISTS_FILE), 'utf8'));
const identifiers = 'identifiers:(uuid,display,identifier,identifierType)';

// The requests as the compiler writes them, cut down.
const bundles = {
  'esm-active-visits-app':
    'a="".concat(o.restBaseUrl,"/visit?v=").concat("custom:(uuid,encounters:(encounterDatetime,obs:(uuid,value)))","&"),s=new URLSearchParams;s.append("includeInactive","false"),(0,o.openmrsFetch)(a);' +
    'e="".concat(r.restBaseUrl,"/visit?includeInactive=true&v=").concat("custom:(uuid,startDatetime)","&fromStartDate=");f=`${or}/visit?patient=${e}&v=${n??dE}`;',
  'esm-service-queues-app':
    'u="".concat(r.restBaseUrl,"/visit?includeInactive=false&v=").concat("custom:(uuid,patient:(uuid))");' +
    's="".concat(o.restBaseUrl,"/queue-entry?v=").concat(r,"&patient=").concat(T,"&isEnded=false");(0,r.openmrsFetch)("".concat(r.restBaseUrl,"/visit-queue-entry"),{method:"POST"});' +
    `({5106(e,n,t){t.d(n,{Mu:()=>m,Z0:()=>h});var f=t(1);var o="".concat(f.restBaseUrl,"/queue-entry");u.includes("".concat(f.restBaseUrl,"/queue-entry"))&&n(u);function h(e){var n=arguments.length>1&&void 0!==arguments[1]?arguments[1]:"custom:(uuid,patient:(${identifiers}),visit:(uuid,encounters:(obs,diagnoses)))",a=new URLSearchParams;a.append("v",n),Object.entries(e)}},` +
    '77(e,n,t){var c=t(5106),z=t(9),x=(0,c.Z0)({patient:e},"custom:(uuid,queue)"),y=(0,c.Z0)({queue:q,isEnded:!1}),w=(0,z.Z0)(k);g=(0,a.useMemo)(function(){return{service:s,isEnded:!1,status:c}},[s]),f=(0,c.Z0)(g);}})',
  'esm-appointments-app': 't="".concat(p.restBaseUrl,"/visit?includeInactive=false&v=custom:(uuid,patient:(uuid))")',
  'esm-ward-app':
    't.append("v","custom:(visit,patient:(uuid))");(0,a.useOpenmrsFetchAll)(n?"".concat(a.restBaseUrl,"/emrapi/inpatient/admission?").concat(t.toString()):null);' +
    'n=arguments.length>1&&void 0!==arguments[1]?arguments[1]:"custom:(dispositionEncounter:full,visit)";a.set("v",n);i="".concat(r.restBaseUrl,"/emrapi/inpatient/request?").concat(a.toString())',
  'esm-laboratory-app':
    'b="custom:(uuid,patient:(uuid,display".concat(w?",identifiers":"","),concept:(uuid))"),y="".concat(i.restBaseUrl,"/order?orderTypes=").concat(h,"&v=").concat(b);y=s?y+"&fulfillerStatus=".concat(s):y,y+"&activatedOnOrAfterDate=".concat(q),(0,i.openmrsFetch)(y+"&other=");' +
    'n.startsWith("".concat(s.restBaseUrl,"/order?orderTypes=").concat(e))',
};
const apps = (change = {}) => new Map(Object.entries({ ...bundles, ...change }).map(([app, source]) => [app, new Map([['main.js', source]])]));
/** The problems after one replacement in one app, which has to be there. */
const after = (app, from, to) => {
  assert.ok(bundles[app].includes(from), from);
  return check(apps({ [app]: bundles[app].replace(from, to) }), lists).problems;
};

test('the requests of today are found and agree', () => {
  const { problems, compared } = check(apps(), lists);
  assert.deepEqual(problems, []);
  assert.equal(compared, 8);
  assert.equal(requests(bundles['esm-laboratory-app'])[0].asked, '(uuid,patient:(uuid,display,identifiers),concept:(uuid))');
});

test('one more property fails with the app, the property, and the list', () => {
  for (const [app, from, to, property, list] of [
    ['esm-active-visits-app', 'obs:(uuid,value)', 'obs:(uuid,value,order)', 'encounters.obs.order', 'visits.active'],
    ['esm-active-visits-app', '(uuid,startDatetime)', '(uuid,encounters:(uuid))', 'encounters', 'visits'],
    ['esm-service-queues-app', 'encounters:(obs,', 'encounters:(obs:full,', 'visit.encounters.obs:full', 'queue.waiting'],
    ['esm-service-queues-app', '(obs,diagnoses)', '(obs,diagnoses,orders)', 'visit.encounters.orders', 'queue.waiting'],
    ['esm-appointments-app', 'patient:(uuid)', 'patient:(uuid,person)', 'patient.person:default', 'visits.active'],
    ['esm-ward-app', '(visit,patient', '(visit:full,patient', 'visit:full', 'ward.admissions'],
    ['esm-ward-app', 'full,visit)', 'full,visit,notes)', 'notes', 'ward.requests'],
    ['esm-laboratory-app', 'concept:(uuid)', 'concept:(uuid,names)', 'concept.names', 'tests'],
    ['esm-laboratory-app', ',identifiers"', ',allergyStatus"', 'patient.allergyStatus', 'tests'],
  ]) {
    assert.deepEqual(after(app, from, to), [`${app} asks for the property ${property} in the list ${list}, which the server refuses with 403.`]);
  }
});

test('v=default and v=full are more than a list', () => {
  assert.match(after('esm-appointments-app', 'v=custom:(uuid,patient:(uuid))', 'v=full').join(), /the property full in the list visits\.active/);
});

test('a parameter that the laboratory list does not know, or that it needs, fails', () => {
  assert.match(after('esm-laboratory-app', '&fulfillerStatus=', '&ward=').join(), /esm-laboratory-app sends the parameter ward/);
  assert.match(after('esm-laboratory-app', '&activatedOnOrAfterDate=', '&limit=').join(), /no longer sends activatedOnOrAfterDate/);
});

test('a request that is gone, or that cannot be read, fails', () => {
  assert.match(after('esm-appointments-app', '/visit?', '/visits?').join(), /esm-appointments-app: the request for the list visits\.active was not found/);
  assert.match(after('esm-ward-app', '/emrapi/inpatient/request', '/emrapi/beds').join(), /ward\.requests was not found/);
  const unread = /names no patient, and the check cannot read it/;
  assert.match(after('esm-ward-app', 'a.set("v",n)', 'a.set("v",q)').join(), unread);
  assert.match(after('esm-ward-app', '/emrapi/inpatient/request', '/emrapi/inpatient/visits').join(), unread);
  assert.match(after('esm-service-queues-app', 'a.append("v",n)', 'a.append(k,n)').join(), unread);
  assert.match(after('esm-service-queues-app', '&patient=', '&queue=').join(), unread);
  assert.match(after('esm-active-visits-app', '"includeInactive","false"', '"a","false"').join(), unread);
  assert.match(after('esm-active-visits-app', '/visit?patient=', '/visit?location=').join(), unread);
  assert.match(check(new Map([...apps()].slice(1)), lists).problems.join(), /esm-active-visits-app: the request for the list visits was not found/);
});

test('another app, or another caller, with such a list fails', () => {
  assert.match(check(apps({ 'esm-new-app': bundles['esm-appointments-app'] }), lists).problems.join(), /esm-new-app asks for the list visits\.active, which was not known/);
  assert.match(after('esm-service-queues-app', '({queue:q,isEnded:!1}', '({queue:q,isEnded:!1},"custom:(uuid,visit:full)"').join(), /the property visit:full in the list queue\.waiting/);
});

test('every call that reads the queues asks for those that are not ended', () => {
  const without = /asks for the queues without isEnded=false/;
  for (const criteria of ['({queue:q,isEnded:!0})', '({queue:q})', '()', '({queue:q,isEnded:z})']) {
    assert.match(after('esm-service-queues-app', '({queue:q,isEnded:!1})', criteria).join(), without);
  }
  assert.match(after('esm-service-queues-app', 'isEnded:!1,status:c', 'status:c').join(), without);
  const unread = /cannot read it/;
  assert.match(after('esm-service-queues-app', '(0,c.Z0)(g)', '(0,c.Z0)(p)').join(), unread);
  assert.match(after('esm-service-queues-app', 'Z0:()=>h', 'Z0:()=>i').join(), unread);
  assert.match(after('esm-service-queues-app', ',"custom:(uuid,queue)")', ')').join(), /^$/);
  const gone = bundles['esm-service-queues-app'].replaceAll('(0,c.Z0)', 'q');
  assert.match(check(apps({ 'esm-service-queues-app': gone }), lists).problems.join(), /no call of it was found/);
});

test('the wards are not asked for those who left', () => {
  const discharged = /asks the wards for includeDischarged/;
  for (const asks of ['t.append("includeDischarged","true");', 't.set("includeDischarged",d);', 'x="&includeDischarged=true";', 'x="&includeDischarged=".concat(d);', 'y={includeDischarged:!0};', 'y={includeDischarged};']) {
    assert.match(after('esm-ward-app', 't.append("v"', `${asks}t.append("v"`).join(), discharged, asks);
  }
  for (const asks of ['t.append("includeDischarged","false");', 'x="&includeDischarged=false";', 'y={includeDischarged:!1};']) {
    assert.deepEqual(after('esm-ward-app', 't.append("v"', `${asks}t.append("v"`), [], asks);
  }
});

test('a list of observations or encounters names a patient, in any app', () => {
  const problems = (source) => check(apps({ 'esm-new-app': source }), lists).problems.join();
  for (const source of ['x="".concat(a.restBaseUrl,"/obs?concept=").concat(c,"&v=full")', 'x=`${b}/encounter?encounterType=${t}&v=default`', 'x="".concat(a.restBaseUrl,"/encounter?").concat(p.toString())',
    'x="".concat(a.restBaseUrl,"/obs?concept=").concat(c),y={patient:p}']) {
    assert.match(problems(source), /esm-new-app \(main\.js\) asks for a list of (observations|encounters) without a patient/, source);
  }
  for (const source of ['x=`${b}/obs?patient=${p}&v=full`', 'x="".concat(a.restBaseUrl,"/encounter?encounterType=").concat(t,"&patient=").concat(p)', 'q="type=".concat(t,"&patient=").concat(p),x="/encounter?".concat(q,"&v=full")',
    'x=`${b}/encounter?v=${r}`;(0,S.openmrsFetch)(x,{method:"POST"})', 'x=`${b}/encounter/${u}?v=full`']) {
    assert.equal(problems(source), '', source);
  }
});

test('a download that fails ends with one line', () => {
  const folder = fs.mkdtempSync(path.join(os.tmpdir(), 'page-lists-test-'));
  const { status, stderr, stdout } = spawnSync(process.execPath, [path.resolve(__dirname, '../page-lists.cjs')], {
    encoding: 'utf8',
    env: { ...process.env, npm_config_registry: 'http://127.0.0.1:9/', npm_config_fetch_retries: '0', npm_config_cache: folder },
  });
  fs.rmSync(folder, { recursive: true, force: true });
  assert.equal(status, 1);
  assert.equal(stdout, '');
  assert.match(stderr, /^ERROR: the pinned apps could not be downloaded from npm: [^\n]+\n$/);
});

test('a reference and a part of a list are never more', () => {
  assert.deepEqual(beyond('a,b:(c,d:(e))', '(b:(d:(e)),a:ref)'), []);
  assert.deepEqual(beyond('a,b:(c)', 'a:(x),b,z'), ['a:(x)', 'b:default', 'z']);
  assert.deepEqual(beyond('patient:(uuid)', 'patient:full,patient:(uuid)'), ['patient:full']);
  assert.deepEqual(beyond('patient:(uuid)', 'patient:(uuid),patient:(uuid,person)'), ['patient.person']);
  assert.throws(() => beyond('a:(b', 'a'), /brackets/);
});

const from = process.env.PAGE_APPS;
test('the pinned bundles: one more property, or a lost request, is found in each', { skip: !from }, () => {
  const patch = require('../../../distribution/frontend/patch-dispensing-pharmacy.cjs');
  const names = [...Object.keys(bundles), 'esm-dispensing-app'];
  const load = (change = (source) => source) => new Map(names.map((app) => {
    const dist = path.join(from, app, 'package/dist');
    return [app, new Map(fs.readdirSync(dist).filter((file) => file.endsWith('.js')).map((file) => [file, change(fs.readFileSync(path.join(dist, file), 'utf8'), app)]))];
  }));
  const changed = (in_, a, b) => {
    let done = 0;
    const loaded = load((source, app) => (app === in_ ? source.replaceAll(a, () => { done++; return b; }) : source));
    assert.ok(done, `${in_} no longer has the text that this test changes. Take another one from its bundle: ${a}`);
    return check(loaded, lists, { patch }).problems.join('\n');
  };
  assert.deepEqual(check(load(), lists, { patch }).problems, []);
  for (const [app, a, b, expected] of [
    ['esm-active-visits-app', 'obs:(uuid,concept:(uuid,display),value)', 'obs:(uuid,concept:(uuid,display),value,order)', /encounters\.obs\.order in the list visits\.active/],
    ['esm-service-queues-app', 'obs,encounterProviders,voided', 'obs,orders,encounterProviders,voided', /visit\.encounters\.orders in the list queue\.waiting/],
    ['esm-service-queues-app', '{queue:t.uuid,isEnded:!1}', '{queue:t.uuid}', /queues without isEnded=false/],
    ['esm-service-queues-app', 'location:l,isEnded:!1,status:c', 'location:l,isEnded:!0,status:c', /queues without isEnded=false/],
    ['esm-ward-app', '/emrapi/inpatient/admission?currentInpatientLocation=', '/emrapi/inpatient/admission?includeDischarged=true&currentInpatientLocation=', /asks the wards for includeDischarged/],
    ['esm-ward-app', 'custom:(visit,patient:(', 'custom:(visit:full,visit,patient:(', /visit:full in the list ward\.admissions/],
    ['esm-active-visits-app', '/obs?patient=', '/obs?person=', /list of observations without a patient/],
    ['esm-service-queues-app', '/queue-entry"', '/queues"', /queue\.waiting was not found/],
    ['esm-appointments-app', 'custom:(uuid,patient:(uuid),startDatetime', 'custom:(uuid,patient:(uuid,person),startDatetime', /patient\.person:default in the list visits\.active/],
    ['esm-ward-app', 'dispositionObsGroup,visit)', 'dispositionObsGroup,visit:full)', /visit:full in the list ward\.requests/],
    ['esm-ward-app', 'custom:(visit,patient:', 'custom:(visit,notes,patient:', /notes in the list ward\.admissions/],
    ['esm-ward-app', '/emrapi/inpatient/admission', '/emrapi/admission', /ward\.admissions was not found/],
    ['esm-laboratory-app', 'numberOfRepeats)', 'numberOfRepeats,orderGroup)', /orderGroup in the list tests/],
    ['esm-laboratory-app', '&fulfillerStatus=', '&status=', /the parameter status with the list tests/],
    ['esm-dispensing-app', 'Encounter?_query=encountersWithMedicationRequests', 'Encounter?_query=other', /work list could not be read/],
    ['esm-dispensing-app', '&_count=${pageSize}', '&_count=${pageSize}&intent=order', /the parameter intent with its work list/],
  ]) assert.match(changed(app, a, b), expected);
});
