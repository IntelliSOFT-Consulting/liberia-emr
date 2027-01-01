#!/usr/bin/env node
'use strict';

/**
 * Compares the lists over all patients that the pinned frontend apps ask for with page-lists.properties, which is what
 * the server answers (LE-703). A page that asks for more than the server answers gets a 403 in daily use.
 *
 *   node scripts/validate/page-lists.cjs            downloads the apps that distro.properties pins (npm, tar)
 *   node scripts/validate/page-lists.cjs <dir>      reads them from <dir>/<app>/package/dist, for example esm-ward-app
 *
 * It reads the compiled bundles, because they are what a browser runs. Every request to one of the addresses below, in
 * any app, has to name a patient or to be one of LISTS, and each of LISTS has to be found. A request that this cannot
 * read fails as well. It does not run the pages: a parameter that is added in another way than here is not seen.
 */

const { execFileSync } = require('node:child_process');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');

const root = path.resolve(__dirname, '../..');
const LISTS_FILE = 'modules/liberiaemr/api/src/main/resources/page-lists.properties';
const DISPENSING = 'esm-dispensing-app';

/** Which app asks for which list. Each has to be found, or the check no longer checks it. */
const LISTS = [
  ['esm-active-visits-app', 'visits.active'],
  ['esm-active-visits-app', 'visits'],
  ['esm-service-queues-app', 'visits.active'],
  ['esm-appointments-app', 'visits.active'],
  ['esm-service-queues-app', 'queue.waiting'],
  ['esm-ward-app', 'ward.requests'],
  ['esm-ward-app', 'ward.admissions'],
  ['esm-laboratory-app', 'tests'],
];

// --- page-lists.properties -----------------------------------------------------------------------

function readLists(text) {
  const lists = {};
  for (const line of text.replace(/\\\r?\n\s*/g, '').split(/\r?\n/)) {
    const entry = /^([\w.]+)=(.*)$/.exec(line);
    if (entry) lists[entry[1]] = entry[2].trim();
  }
  return lists;
}

/** The properties of a representation at its first level, by name. ClientLists splits it in the same way. */
function properties(representation) {
  const found = new Map();
  let level = 0;
  let property = '';
  for (const c of `${representation.replace(/^\((.*)\)$/, '$1')},`) {
    if (c === '(') level++;
    if (c === ')') level--;
    if (c !== ',' || level) {
      property += c;
      continue;
    }
    const colon = property.indexOf(':');
    const shape = colon < 0 ? 'default' : property.slice(colon + 1);
    if (property) found.set(colon < 0 ? property : property.slice(0, colon), shape);
    property = '';
  }
  if (level || property) throw new Error(`The brackets do not match in ${representation}`);
  return found;
}

/** What is asked for beyond the list, such as "patient.person.attributes" or "visit.encounters:full". */
function beyond(list, asked, above = '') {
  const allowed = properties(list);
  return [...properties(asked)].flatMap(([name, shape]) => {
    const most = allowed.get(name);
    if (most === undefined) return [above + name];
    if (shape === 'ref' || shape === most) return [];
    if (most[0] === '(' && shape[0] === '(') return beyond(most, shape, `${above}${name}.`);
    return [`${above}${name}:${shape}`];
  });
}

// --- the bundles ----------------------------------------------------------------------------------

/** Joins what the compiler split: "a".concat("b") is ab, and a part that is added on a condition is added. */
const joined = (source) =>
  source
    .replace(/"\.concat\([\w$.]+\?"([^"]*)":"","/g, '$1')
    .replace(/"\)\.concat\("/g, '')
    .replace(/"\.concat\("/g, '');

/** From "custom:(" to the bracket that closes it. */
function custom(source, at) {
  let level = 0;
  for (let i = at; i < source.length && !'"`\''.includes(source[i]); i++) {
    if (source[i] === '(') level++;
    if (source[i] === ')' && --level === 0) return source.slice(at + 'custom:'.length, i + 1);
  }
  return undefined;
}

const ID = '[A-Za-z_$][\\w$]*';
/** How far from an address the code belongs to the same function, for what these apps do there. */
const NEAR = 1600;

/** The address from this place on, with the variables in it: "a?v=").concat(b,"&c=") is one address. */
const address = (source, at) => /^(?:[^"`]|"\)?\.concat\([^()"`]*,")*/.exec(source.slice(at, at + 4000))[0];

/** A variable that is a custom representation: a constant, or the default of an argument. The last one before this place. */
function variable(source, name, before) {
  const from = Math.max(0, before - 3 * NEAR);
  const defined = new RegExp(`(?<![\\w$.])${name.replace(/\$/g, '\\$&')}=(?:arguments[^"]*?:)?"custom:\\(`, 'g');
  const last = [...source.slice(from, before).matchAll(defined)].pop();
  return last && custom(source, from + last.index + last[0].indexOf('custom:('));
}

/**
 * The representation of the request at this place, written there or as a variable: in the address itself or, when the
 * address has none, given to the URLSearchParams next to it. Undefined when it is neither.
 */
function representation(source, at) {
  const whole = address(source, at);
  const inside = new RegExp(`[?&]v=(?:(custom:\\()|"\\)?\\.concat\\((${ID})[),]|\\$\\{(${ID})\\}|(\\w+))`).exec(source.slice(at, at + whole.length + 60));
  if (inside && inside.index < whole.length) {
    if (inside[1]) return custom(source, at + inside.index + '?v='.length);
    return inside[4] ? `(${inside[4]})` : variable(source, inside[2] || inside[3], at);
  }
  const from = Math.max(0, at - NEAR);
  const given = [...source.slice(from, at + NEAR).matchAll(new RegExp(`\\.(?:append|set)\\("v",(?:"(custom:\\()|(${ID})\\))`, 'g'))]
    .sort((x, y) => Math.abs(from + x.index - at) - Math.abs(from + y.index - at))[0];
  if (!given) return undefined;
  return given[1] ? custom(source, from + given.index + given[0].indexOf('custom:(')) : variable(source, given[2], from + given.index);
}

const named = (source, at) => /[?&]patient=/.test(address(source, at));
/** A change, not a list. */
const change = (source, at) => /^[^"`]*["`]\)?,\{method:"(?:POST|PUT|DELETE)"/.test(source.slice(at, at + 300));

/** The requests of one file: { list, asked, parameters }. Without a list, it was not understood. */
function requests(original) {
  const source = joined(original);
  const found = [];
  const add = (at, list, more = {}) => {
    const asked = representation(source, at);
    const text = source.slice(at, at + 160);
    found.push(asked === undefined || !list ? { text } : { list, asked, text, ...more });
  };
  for (const { index: at } of source.matchAll(/\/visit\?/g)) {
    if (named(source, at)) continue;
    const inactive = /includeInactive(?:=|",")(true|false)/.exec(source.slice(at, at + NEAR).split(/(?!^)\/visit\?/)[0]);
    add(at, inactive && (inactive[1] === 'false' ? 'visits.active' : 'visits'));
  }
  for (const { index: at } of source.matchAll(/\/order\?/g)) {
    // The laboratory app also compares the keys of its cache with the start of the address.
    if (named(source, at) || /\.startsWith\((?:""\.concat\([\w$.]+,"|`\$\{[^}]+\})$/.test(source.slice(at - 60, at))) continue;
    const call = source.slice(at, at + NEAR).split('openmrsFetch')[0];
    const parameters = [...call.matchAll(/[?&](\w+)=/g)].map((parameter) => parameter[1]);
    add(at, /^\/order\?orderTypes=/.test(source.slice(at)) && 'tests', { parameters });
  }
  // The address of the queues without a uuid behind it. The cache keys are left out, as above.
  for (const { index: at } of source.matchAll(/\/(?:visit-)?queue-entry(?=["`?])/g)) {
    if (named(source, at) || change(source, at) || /\.includes\((?:""\.concat\([\w$.]+,"|`\$\{[^}]+\})$/.test(source.slice(at - 60, at))) continue;
    add(at, 'queue.waiting');
  }
  // Who calls that hook with a representation of its own.
  for (const call of source.matchAll(/\{([^{}]*\bisEnded:[^{}]*)\},(?="custom:\()/g)) {
    if (/\bpatient:/.test(call[1])) continue;
    const at = call.index + call[0].length + 1;
    const asked = custom(source, at);
    found.push({ list: /isEnded:(!1|false)/.test(call[1]) ? 'queue.waiting' : 'queue.ended', asked, text: source.slice(call.index, at + 100) });
  }
  for (const { index: at, 1: kind } of source.matchAll(/\/emrapi\/inpatient\/(\w+)/g)) {
    add(at, { request: 'ward.requests', admission: 'ward.admissions' }[kind]);
  }
  return found;
}

/** The work list of the dispensing app, after the patch that the image gets. */
function dispensing(files, lists, patch) {
  const problems = [];
  let found = 0;
  for (const source of patch.patchSources(files).values()) {
    for (const [, query] of source.matchAll(/"MedicationRequest\?([^"]*)"/g)) {
      found++;
      if (query !== `_revinclude=${lists['prescriptions.revinclude']}`) {
        problems.push(`asks for MedicationRequest?${query}, and prescriptions.revinclude is ${lists['prescriptions.revinclude']}`);
      }
    }
    for (const [template] of source.matchAll(/"[^"]*\$\{PRESCRIPTIONS_TABLE_ENDPOINT\}.*?\{fhirBaseUrl:/gs)) {
      found++;
      const sent = template.split(patch.patientSearch).join('');
      for (const [, name] of sent.matchAll(/&([^=&"]+)=/g)) {
        if (!['_getpagesoffset', '_count', '_lastUpdated'].includes(name)) problems.push(`sends the parameter ${name} with its work list`);
      }
    }
  }
  const searched = lists['prescriptions.patient'].split(',');
  const names = [...patch.patientSearch.split('}=')[0].matchAll(/'(\w+)'/g)].map((name) => name[1]);
  for (const name of names) if (!searched.includes(name)) problems.push(`searches by patient.${name}, which prescriptions.patient does not have`);
  if (!names.length || found !== 4) problems.push(`has a work list that this check can no longer read (${found} of 4 places found)`);
  return [...new Set(problems)];
}

/** apps: Map of app to Map of file to source. Returns what is wrong, and how many requests were compared. */
function check(apps, lists, { expected = LISTS, patch } = {}) {
  const problems = new Set();
  const found = new Set();
  let compared = 0;
  for (const [app, files] of apps) {
    for (const [file, source] of files) {
      for (const { list, asked, parameters, text } of requests(source)) {
        if (!list || !lists[list]) {
          problems.add(`${app} (${file}): this request names no patient, and the check cannot read it as a list that is known: ${text}`);
          continue;
        }
        compared++;
        found.add(`${app} ${list}`);
        if (!expected.some(([owner, name]) => owner === app && name === list)) {
          problems.add(`${app} asks for the list ${list}, which was not known of this app. Add it to LISTS in scripts/validate/page-lists.cjs.`);
        }
        for (const property of beyond(lists[list], asked)) {
          problems.add(`${app} asks for the property ${property} in the list ${list}, which the server refuses with 403.`);
        }
        if (!parameters) continue;
        for (const parameter of parameters) {
          if (!lists[`${list}.parameters`].split(',').includes(parameter)) {
            problems.add(`${app} sends the parameter ${parameter} with the list ${list}, which the server refuses with 403.`);
          }
        }
        if (!parameters.includes('activatedOnOrAfterDate')) problems.add(`${app} no longer sends activatedOnOrAfterDate with the list ${list}. The server needs it.`);
      }
    }
  }
  for (const [app, list] of expected) {
    if (!found.has(`${app} ${list}`)) problems.add(`${app}: the request for the list ${list} was not found in its bundle. Look at how the app asks now, and change this check.`);
  }
  if (patch) {
    try {
      const files = apps.get(DISPENSING);
      if (!files) throw new Error('the app is not pinned');
      for (const problem of dispensing(files, lists, patch)) problems.add(`${DISPENSING} ${problem}.`);
    } catch (error) {
      problems.add(`${DISPENSING}: its work list could not be read: ${error.message}`);
    }
  }
  return { problems: [...problems], compared };
}

// --- the pinned apps ------------------------------------------------------------------------------

function pins(distro) {
  return [...distro.matchAll(/^spa\.frontendModules\.(@[\w-]+\/([\w-]+))=(\S+)$/gm)].map(([, name, app, version]) => ({ name, app, version }));
}

function download(modules, to) {
  const packed = JSON.parse(execFileSync('npm', ['pack', '--json', '--ignore-scripts', '--pack-destination', to, ...modules.map(({ name, version }) => `${name}@${version}`)], {
    encoding: 'utf8', maxBuffer: 1 << 28, stdio: ['ignore', 'pipe', 'inherit'],
  }));
  for (const { name, filename } of packed) {
    const into = path.join(to, name.split('/').pop());
    fs.mkdirSync(into);
    const archive = path.join(to, filename.replace(/^@/, '').replace('/', '-'));
    execFileSync('tar', ['-xzf', archive, '-C', into, '--exclude=*.map']);
    fs.rmSync(archive);
  }
}

function read(modules, from) {
  return new Map(modules.map(({ app }) => {
    const dist = path.join(from, app, 'package/dist');
    const names = fs.existsSync(dist) ? fs.readdirSync(dist, { recursive: true }).filter((name) => name.endsWith('.js')) : [];
    if (!names.length) throw new Error(`${app} has no bundle in ${dist}`);
    return [app, new Map(names.map((name) => [name, fs.readFileSync(path.join(dist, name), 'utf8')]))];
  }));
}

function main([from]) {
  const modules = pins(fs.readFileSync(path.join(root, 'distribution/distro.properties'), 'utf8'));
  if (!modules.length) throw new Error('distro.properties pins no frontend module');
  const lists = readLists(fs.readFileSync(path.join(root, LISTS_FILE), 'utf8'));
  const temporary = from ? undefined : fs.mkdtempSync(path.join(os.tmpdir(), 'page-lists-'));
  try {
    if (temporary) download(modules, temporary);
    const patch = require(path.join(root, 'distribution/frontend/patch-dispensing-pharmacy.cjs'));
    const { problems, compared } = check(read(modules, from || temporary), lists, { patch });
    if (problems.length) {
      problems.forEach((problem) => console.error(`ERROR: ${problem}`));
      console.error(`\nThe server answers the lists in ${LISTS_FILE}. Read the notes there before you add to one.`);
      return 1;
    }
    console.log(`OK: page lists, ${compared} requests of ${modules.length} apps and the dispensing work list agree with ${path.basename(LISTS_FILE)}`);
    return 0;
  } finally {
    if (temporary) fs.rmSync(temporary, { recursive: true, force: true });
  }
}

if (require.main === module) {
  process.exitCode = main(process.argv.slice(2));
}

module.exports = { LISTS, LISTS_FILE, beyond, check, readLists, requests };
