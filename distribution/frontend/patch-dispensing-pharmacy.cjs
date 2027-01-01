'use strict';

const fs = require('node:fs');
const path = require('node:path');

/**
 * Dispensing 1.11.1 loads its worklist through Encounter?_query=encountersWithMedicationRequests,
 * which requires Get Encounters, and shows Dispense only for Task: dispensing.create.dispense.
 * Neither is an approved matrix privilege. The worklist becomes a MedicationRequest search.
 * Rows are built from the request's encounter reference, not from an encounter body.
 * Dispense is shown for Manage Pharmacy.
 *
 * The app also locks the quantity and the formulation without
 * Task: dispensing.create.dispense.allowSubstitutions, so a pharmacist could neither dispense part
 * of a prescription nor substitute (LE-31). Those fields now open for Manage Pharmacy, which the
 * server already requires for the dispense itself. The edit and delete task checks stay.
 *
 * The encounter query also searched by patient and sorted newest first. MedicationRequest search
 * can do the first through patient.identifier or patient.name. It cannot sort: fhir2 4.2.0 always
 * answers oldest first, so newestFirst reads the pages from the end.
 *
 * When a dispense, pause or close is refused, the app showed only that the server had answered with an
 * error. It now shows the reason that the FHIR answer gives.
 */
const version = '1.11.1';
const originalDirName = `openmrs-esm-dispensing-app-${version}`;

const encounterRows =
  '.filter(function(e){var n;return(null==e||null==(n=e.resource)?void 0:n.resourceType)=="Encounter"}).map(function(e){return e.resource})';
const medicationRows =
  '.reduce(function(a,e){var n,r,id;n=e&&e.resource;if(!n||n.resourceType!="MedicationRequest"||!n.encounter||!n.encounter.reference){return a}r=String(n.encounter.reference);id=r.indexOf("Encounter/")===0?r.substring("Encounter/".length):r.split("/").pop();if(!id||a.seen[id]){return a}a.seen[id]=1;a.list.push({id:id,resourceType:"Encounter",period:{start:n.authoredOn},subject:n.subject||{},location:[]});return a},{seen:{},list:[]}).list';

// The app fills this in with lodash's template, which evaluates what is inside ${...}. A patient
// identifier has a digit in it and a name does not.
const patientSearch =
  "&patient.${/[0-9]/.test(patientSearchTerm)?'identifier':'name'}=${encodeURIComponent(patientSearchTerm.trim())}";

/** Wraps the worklist's fetch: page 1 is the last page of an oldest-first search. */
function newestFirst(fetcher) {
  return function (url) {
    const offset = /_getpagesoffset=([0-9]+)/.exec(url);
    const count = /_count=([0-9]+)/.exec(url);
    if (!offset || !count) {
      return fetcher(url);
    }
    const page = function (start, size) {
      return fetcher(url.replace(offset[0], '_getpagesoffset=' + start).replace(count[0], '_count=' + size));
    };
    return page(0, 1).then(function (first) {
      const left = ((first.data && first.data.total) || 0) - offset[1];
      return left > 0 ? page(Math.max(0, left - count[1]), Math.min(left, +count[1])) : fetcher(url);
    });
  };
}

// The fetch argument of the worklist's useSWR call. No other call follows a joined location list.
const worklistFetch = /(\.join\(","\)\):null,)([a-z]\.openmrsFetch)(,\{refreshInterval:)/g;

const message = 'subtitle:null==e?void 0:e.message';
const reason = 'subtitle:e?.responseBody?.issue?.[0]?.diagnostics||e?.message';

// Both the main bundle and the dispensing chunk contain each string, except the messages of the three forms.
// status is counted before the date template that contains one of the two copies is replaced.
const replacements = [
  ['"Task: dispensing.create.dispense"', '"Manage Pharmacy"', 2],
  ['"Task: dispensing.create.dispense.allowSubstitutions"', '"Manage Pharmacy"', 2],
  ['Encounter?_query=encountersWithMedicationRequests', 'MedicationRequest?_revinclude=MedicationDispense:prescription', 2],
  ['&_include=MedicationRequest:encounter', '', 2],
  ['&date=ge${date}&status=${status}', '&_lastUpdated=ge${date}', 2],
  ['&status=${status}', '', 4],
  [encounterRows, medicationRows, 4],
  ['?"&patientSearchTerm=${patientSearchTerm}":""', `?"${patientSearch}":""`, 4],
  ['&location=${location}', '', 4],
  [`"Error updating dispense record"),${message}`, `"Error updating dispense record"),${reason}`, 1],
  [`"Error updating dispense record"),kind:"error",${message}`, `"Error updating dispense record"),kind:"error",${reason}`, 2],
];

/** Returns the changed files. Throws when an anchor count differs from the pinned bundle. */
function patchSources(sources) {
  const all = [...sources.values()];
  for (const [from, , expected] of replacements) {
    const found = all.reduce((sum, source) => sum + source.split(from).length - 1, 0);
    if (found !== expected) {
      throw new Error(`Expected ${expected} occurrence(s) of ${from.slice(0, 80)}, found ${found}`);
    }
  }
  const fetches = all.reduce((sum, source) => sum + (source.match(worklistFetch) ?? []).length, 0);
  if (fetches !== 2) {
    throw new Error(`Expected 2 worklist fetches, found ${fetches}`);
  }

  const changed = new Map();
  for (const [name, original] of sources) {
    let source = original;
    for (const [from, to] of replacements) {
      source = source.split(from).join(to);
    }
    source = source.replace(
      worklistFetch,
      (_, before, fetcher, after) => `${before}(${newestFirst.toString()})(${fetcher})${after}`,
    );
    if (source !== original) {
      changed.set(name, source);
    }
  }
  return changed;
}

function main(spaDir = process.env.SPA_DIR || '/app/spa') {
  // nginx serves bundles with a one-year cache. The name must change whenever the patch does:
  // -liberia1 and -liberia2 held earlier versions, and -liberia3 is taken by patch-picked-dates.cjs (LE-686).
  const patchedDirName = `${originalDirName}-liberia4`;
  const moduleDir = path.join(spaDir, originalDirName);
  if (!fs.existsSync(moduleDir)) {
    throw new Error(`Dispensing app ${version} was not assembled under ${spaDir}`);
  }

  const files = fs.readdirSync(moduleDir).filter((name) => name.endsWith('.js'));
  const changed = patchSources(
    new Map(files.map((name) => [name, fs.readFileSync(path.join(moduleDir, name), 'utf8')])),
  );
  for (const [name, source] of changed) {
    fs.writeFileSync(path.join(moduleDir, name), source);
    console.log(`Patched pharmacy worklist in ${name}`);
  }

  const importMapPath = path.join(spaDir, 'importmap.json');
  const importMap = fs.readFileSync(importMapPath, 'utf8');
  if (importMap.split(originalDirName).length - 1 !== 1 || importMap.includes(patchedDirName)) {
    throw new Error(`Expected exactly one unpatched ${originalDirName} import-map entry`);
  }
  fs.writeFileSync(importMapPath, importMap.replace(originalDirName, patchedDirName));
  const targetDir = path.join(spaDir, patchedDirName);
  try {
    fs.renameSync(moduleDir, targetDir);
  } catch (error) {
    if (error && error.code === 'EXDEV') {
      fs.cpSync(moduleDir, targetDir, { recursive: true });
      fs.rmSync(moduleDir, { recursive: true, force: true });
    } else {
      throw error;
    }
  }

  console.log('Patched dispensing worklist to MedicationRequest and Manage Pharmacy');
}

if (require.main === module) {
  main();
}

module.exports = { newestFirst, patchSources, patientSearch, reason };
