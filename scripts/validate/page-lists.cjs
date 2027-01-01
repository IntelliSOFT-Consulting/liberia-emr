#!/usr/bin/env node
'use strict';

/**
 * Compares the lists over all patients that the pinned frontend apps ask for with page-lists.properties, which is what
 * the server answers (LE-703). A page that asks for more than the server answers gets a 403 in daily use.
 *
 *   node scripts/validate/page-lists.cjs            downloads the apps that distro.properties pins (npm, tar)
 *   node scripts/validate/page-lists.cjs <dir>      reads them from <dir>/<app>/package/dist, for example esm-ward-app
 *   node scripts/validate/page-lists.cjs --download <dir>      only downloads them, into a new folder
 *
 * A list of observations or encounters has to name a patient in any app, and no page may ask for more. It reads the compiled bundles, because they are what a browser runs. Every request to one of the addresses below, in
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

/** The properties of a representation at its first level, as [name, shape]. ClientLists splits it in the same way. */
function properties(representation) {
  const found = [];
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
    if (property) found.push([colon < 0 ? property : property.slice(0, colon), shape]);
    property = '';
  }
  if (level || property) throw new Error(`The brackets do not match in ${representation}`);
  return found;
}

/** What is asked for beyond the list, such as "patient.person.attributes" or "visit.encounters:full". */
function beyond(list, asked, above = '') {
  const allowed = new Map(properties(list));
  // One that is named twice is looked at twice, as on the server.
  return properties(asked).flatMap(([name, shape]) => {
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
/** The same where the address is a variable first. No other address may stand between. */
const sends = (source, at) => /method:"(?:POST|PUT|DELETE)"/.test(source.slice(at, at + 260).split(/restBaseUrl|fhirBaseUrl/)[0]);
const change = (source, at) => /^[^"`]*["`]\)?,\{method:"(?:POST|PUT|DELETE)"/.test(source.slice(at, at + 300));

/** Whether this place only compares a key of the cache with the start of an address, or a part of it. */
const key = (source, at) => /\.(?:startsWith|includes)\((?:""\.concat\([\w$.]+,"|`\$\{[^}]+\}|")$/.test(source.slice(Math.max(0, at - 60), at));

/** The requests of one file: { list, asked, parameters }, or { problem }. Without either, it was not understood. */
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
    if (named(source, at) || key(source, at)) continue;
    const call = source.slice(at, at + NEAR).split('openmrsFetch')[0];
    const parameters = [...call.matchAll(/[?&](\w+)=/g)].map((parameter) => parameter[1]);
    add(at, /^\/order\?orderTypes=/.test(source.slice(at)) && 'tests', { parameters });
  }
  // The address of the queues without a uuid behind it. A hook takes the parameters from its callers: see queueCalls.
  for (const { index: at } of source.matchAll(QUEUE)) {
    if (named(source, at) || change(source, at) || key(source, at)) continue;
    const near = source.slice(at, at + NEAR);
    add(at, (near.includes('Object.entries(') || /isEnded(?:=|",")false/.test(near)) && 'queue.waiting');
  }
  for (const { index: at, 1: kind } of source.matchAll(/\/emrapi\/inpatient\/(\w+)/g)) {
    add(at, { request: 'ward.requests', admission: 'ward.admissions' }[kind]);
  }
  if (/includeDischarged(?!["'`]?[=:,]["'`]?(?:false|!1)\b)/.test(source)) {
    found.push({ problem: 'asks the wards for includeDischarged, which the server refuses with 403' });
  }
  for (const { index: at, 1: kind } of source.matchAll(/\/(obs|encounter)\?/g)) {
    if (named(source, at) || key(source, at) || sends(source, at)) continue;
    // The parameters may be in a variable or in URLSearchParams. Then it is enough that a patient is named near it.
    const written = /^\/\w+\?\w+=/.test(source.slice(at, at + 60));
    if (!written && /\bpatient(?:=|["']?[,:])/.test(source.slice(Math.max(0, at - NEAR), at + NEAR))) continue;
    found.push({ problem: `asks for a list of ${kind === 'obs' ? 'observations' : 'encounters'} without a patient, which the server refuses with 403: ${source.slice(at, at + 120)}` });
  }
  return found;
}

const QUEUE = /\/(?:visit-)?queue-entry(?=["`?])/g;

/** From an opening bracket to the one that closes it. Strings with brackets do not occur where this is used. */
function enclosed(source, at) {
  let level = 0;
  for (let i = at; i < Math.min(source.length, at + NEAR); i++) {
    if ('({['.includes(source[i])) level++;
    if (')}]'.includes(source[i]) && --level === 0) return source.slice(at, i + 1);
  }
  return undefined;
}

/** The webpack module around this place: its number and where it starts. */
function moduleAt(source, at) {
  const last = [...source.slice(0, at).matchAll(/[,{](\d+)(?:\([\w$,]*\)\{|:function\(|:\([\w$,]*\)=>)/g)].pop();
  return last && { id: last[1], start: last.index };
}

/**
 * The hook that reads the queues gets isEnded from the components that call it, in other files. It is followed through
 * the number of its module and the name it is exported by. Returns what it found as requests() does.
 */
function queueCalls(files) {
  const sources = [...files].map(([file, source]) => [file, joined(source)]);
  const hooks = new Set();
  const found = [];
  const unread = (file, text) => found.push({ file, text });
  for (const [file, source] of sources) {
    for (const { index: at } of source.matchAll(QUEUE)) {
      if (named(source, at) || change(source, at) || key(source, at) || !source.slice(at, at + NEAR).includes('Object.entries(')) continue;
      // The function around .append("v", …), and its export.
      const given = at + source.slice(at, at + NEAR).search(/\.(?:append|set)\("v",/);
      const name = [...source.slice(0, given).matchAll(new RegExp(`function (${ID})\\([\\w$,]*\\)\\{(?=var [\\w$]+=arguments)`, 'g'))].pop();
      const module = moduleAt(source, at);
      const exported = name && module && new RegExp(`([\\w$]+):\\(\\)=>${name[1].replace(/\$/g, '\\$&')}[,}]`).exec(source.slice(module.start, at));
      if (exported) hooks.add(`${module.id} ${exported[1]}`);
      else unread(file, source.slice(at, at + 160));
    }
  }
  let calls = 0;
  for (const [file, source] of sources) {
    for (const call of source.matchAll(new RegExp(`\\(0,(${ID})\\.([\\w$]+)\\)\\(`, 'g'))) {
      if (![...hooks].some((hook) => hook.endsWith(` ${call[2]}`))) continue;
      const imported = [...source.slice(moduleAt(source, call.index)?.start ?? 0, call.index)
        .matchAll(new RegExp(`(?<![\\w$.])${call[1].replace(/\$/g, '\\$&')}=${ID}\\((\\d+)\\)`, 'g'))].pop();
      if (imported && !hooks.has(`${imported[1]} ${call[2]}`)) continue;
      calls++;
      const at = call.index + call[0].length;
      const text = source.slice(call.index, at + 120);
      const passed = new RegExp(`^(${ID})[,)]`).exec(source.slice(at, at + 60));
      let criteria = source[at] === '{' ? enclosed(source, at) : source[at] === ')' ? '{}' : undefined;
      let after = at + (criteria || '').length;
      if (passed) {
        // A variable, which is an object or what a useMemo returns.
        after = at + passed[1].length;
        const from = Math.max(0, at - NEAR);
        const set = [...source.slice(from, call.index).matchAll(new RegExp(`(?<![\\w$.])${passed[1].replace(/\$/g, '\\$&')}=(?:\\{|\\(0,[\\w$.]+\\)\\(function\\(\\)\\{return\\{)`, 'g'))].pop();
        criteria = set && enclosed(source, from + set.index + set[0].length - 1);
      }
      if (!criteria || !imported) {
        unread(file, text);
        continue;
      }
      if (/[{,]patient:/.test(criteria)) continue;
      if (!/[{,]isEnded:(?:!1|false)[,}]/.test(criteria)) {
        found.push({ file, problem: `asks for the queues without isEnded=false, and the server then refuses the list with 403: ${text}` });
      }
      if (source[after] !== ',') continue;
      const own = new RegExp(`^,(?:"(custom:\\()|(${ID})\\))`).exec(source.slice(after, after + 60));
      const asked = own && (own[1] ? custom(source, after + 2) : variable(source, own[2], after));
      found.push(asked ? { file, list: 'queue.waiting', asked, text } : { file, text });
    }
  }
  if (hooks.size && !calls) found.push({ problem: 'has a hook that reads the queues, and no call of it was found. Look at how the app asks now, and change this check' });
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
    for (const [file, read] of [...[...files].map(([name, source]) => [name, requests(source)]), ['several files', queueCalls(files)]]) {
      for (const { list, asked, parameters, text, problem, file: where = file } of read) {
        if (problem) {
          problems.add(`${app} (${where}) ${problem}.`);
          continue;
        }
        if (!list || !lists[list]) {
          problems.add(`${app} (${where}): this request names no patient, and the check cannot read it as a list that is known: ${text}`);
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
  let packed;
  try {
    packed = JSON.parse(execFileSync('npm', ['pack', '--json', '--ignore-scripts', '--pack-destination', to, ...modules.map(({ name, version }) => `${name}@${version}`)], {
      encoding: 'utf8', maxBuffer: 1 << 28, stdio: 'pipe',
    }));
  } catch (error) {
    // npm says its code first, then the reason, then where its log is.
    const said = [...String(error.stderr || '').matchAll(/^npm (?:error|ERR!) (.+)$/gm)].map((line) => line[1]);
    const reason = said.find((line) => !/^(?:code|errno|syscall|type|A complete log)\b/.test(line)) || said[0] || error.message.split('\n')[0];
    throw new Error(`the pinned apps could not be downloaded from npm: ${reason}`);
  }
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

function main([from, folder]) {
  const modules = pins(fs.readFileSync(path.join(root, 'distribution/distro.properties'), 'utf8'));
  if (!modules.length) throw new Error('distro.properties pins no frontend module');
  if (from === '--download') {
    if (!folder) throw new Error('--download needs a folder');
    fs.mkdirSync(folder, { recursive: true });
    download(modules, path.resolve(folder));
    console.log(`OK: downloaded ${modules.length} apps`);
    return 0;
  }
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
  try {
    process.exitCode = main(process.argv.slice(2));
  } catch (error) {
    console.error(`ERROR: ${error.message}`);
    process.exitCode = 1;
  }
}

module.exports = { LISTS, LISTS_FILE, beyond, check, readLists, requests };
