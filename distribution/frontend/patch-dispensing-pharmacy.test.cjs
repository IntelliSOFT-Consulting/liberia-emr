'use strict';

// node --test distribution/frontend/patch-dispensing-pharmacy.test.cjs
// With DISPENSING_DIST=<dist directory of @openmrs/esm-dispensing-app 1.11.1> it also patches the
// real bundle.

const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const test = require('node:test');
const { newestFirst, patchSources, patientSearch, reason } = require('./patch-dispensing-pharmacy.cjs');

// Prescriptions 1 (oldest) to `total`, answered oldest first, as fhir2 does.
function server(total) {
  const urls = [];
  const fetcher = async (url) => {
    urls.push(url);
    const start = +/_getpagesoffset=(\d+)/.exec(url)[1];
    const size = +/_count=(\d+)/.exec(url)[1];
    const entry = Array.from({ length: total }, (_, i) => i + 1).slice(start, start + size);
    return { data: { total, entry } };
  };
  return { fetcher, urls };
}
const url = (offset, count = 10) => `MedicationRequest?x=1&_getpagesoffset=${offset}&_count=${count}&_lastUpdated=ge2026`;

test('page 1 holds the newest prescriptions and the last page the oldest', async () => {
  const load = newestFirst(server(23).fetcher);
  assert.deepEqual((await load(url(0))).data.entry, [14, 15, 16, 17, 18, 19, 20, 21, 22, 23]);
  assert.deepEqual((await load(url(10))).data.entry, [4, 5, 6, 7, 8, 9, 10, 11, 12, 13]);
  assert.deepEqual((await load(url(20))).data.entry, [1, 2, 3]);
  assert.equal((await load(url(0))).data.total, 23);
});

test('a short or empty list still loads, and the other parameters are kept', async () => {
  const short = server(4);
  assert.deepEqual((await newestFirst(short.fetcher)(url(0))).data.entry, [1, 2, 3, 4]);
  assert.ok(short.urls.every((u) => u.startsWith('MedicationRequest?x=1&') && u.endsWith('&_lastUpdated=ge2026')));
  assert.deepEqual((await newestFirst(server(0).fetcher)(url(0))).data.entry, []);
});

test('a custom tab without paging is fetched as it is', async () => {
  assert.equal(await newestFirst(async (u) => u)('Encounter?_query=custom'), 'Encounter?_query=custom');
});

test('the search term becomes a patient identifier or a patient name', () => {
  const fill = (patientSearchTerm) =>
    patientSearch.replace(/\$\{([^\\}]*)\}/g, (_, code) => new Function('patientSearchTerm', `return ${code}`)(patientSearchTerm));
  assert.equal(fill(' RHC-2026-04871 '), '&patient.identifier=RHC-2026-04871');
  assert.equal(fill('Fatima Kollie'), '&patient.name=Fatima%20Kollie');
  assert.equal(fill('A&status=x'), '&patient.name=A%26status%3Dx');
});

test('a refusal shows the reason of the server, and any other error its message', () => {
  const shown = new Function('e', `return {${reason}}.subtitle`);
  const message = 'Server responded with 422';
  assert.equal(shown({ message, responseBody: { issue: [{ diagnostics: 'More than is left on the prescription.' }] } }), 'More than is left on the prescription.');
  for (const responseBody of [undefined, null, '<html>', {}, { issue: [] }, { issue: [{}] }]) {
    assert.equal(shown({ message, responseBody }), message);
  }
  assert.equal(shown(undefined), undefined);
});

test('a drifted bundle fails closed', () => {
  assert.throws(() => patchSources(new Map([['a.js', 'nothing']])), /Expected 2 occurrence/);
});

const dist = process.env.DISPENSING_DIST;
test('the pinned bundle: quantity and formulation open for Manage Pharmacy, edit and delete stay', { skip: !dist }, () => {
  const names = fs.readdirSync(dist).filter((name) => name.endsWith('.js'));
  const changed = patchSources(new Map(names.map((name) => [name, fs.readFileSync(path.join(dist, name), 'utf8')])));
  const forms = [...changed.values()].filter((source) => source.includes(reason));
  assert.equal(forms.length, 3); // dispense, pause and close
  assert.ok(forms.every((source) => source.split(reason).length === 2));
  const worklists = [...changed.values()].filter((source) => source.includes('MedicationRequest?_revinclude='));
  assert.equal(worklists.length, 2);
  for (const source of changed.values()) {
    new Function(source); // still parses
  }
  for (const source of worklists) {
    assert.ok(!source.includes('Task: dispensing.create.dispense'));
    assert.ok(source.includes('"Task: dispensing.edit.dispense"'));
    assert.ok(source.includes('"Task: dispensing.delete.dispense"'));
    assert.ok(source.includes('"Task: dispensing.delete.dispense.ifCreator"'));
    // lodash's template would end the expression early at a brace or a backslash.
    assert.ok(source.includes(`?"${patientSearch}":""`));
  }
});
