'use strict';

/**
 * patch-form-engine-visit-date.cjs (LE-684)
 *
 * Problem (upstream bug in @openmrs/esm-form-engine-lib 4.2.2, bundled into
 * @openmrs/esm-form-engine-app 12.3.4): the encounter date of a form has no time on screen, but the engine
 * sends and reads it as a moment in the browser's time zone. The server keeps Africa/Monrovia, which is UTC.
 * In Nairobi, 10 December at 01:30 is 9 December at 22:30 on the server, so the visit is saved a day early.
 * A visit saved in Monrovia after 21:00 opens in Nairobi with the next day.
 *
 * Fix: an encounter date without a time holds the day and clock time of the server, whatever the browser's
 * zone. It is changed back when it is sent, so the day that was picked is the day that is saved. In a
 * browser on UTC both steps give the value they were given. An encounter date with a time is not touched,
 * nor is any date answer: the engine already sends those as a plain day.
 *
 * The server's zone is set in distribution/compose (-Duser.timezone). The test checks that it is still UTC.
 *
 * Runs after patch-form-engine-blank-answers.cjs, whose -liberia6 directory it renames to -liberia7.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia6`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia7`;
const lock = '__liberiaEmrVisitDate';

// The library is in two files: chunk 5708.js, and main.js, which holds the whole app.
const expectedFiles = 2;

// The two functions below are serialised into the bundle, so they use no other name.

/** What the form holds: the server's day and time, as a Date that shows them in this browser. */
function readVisitDate(field, value) {
  if (field.datePickerFormat !== 'calendar' || !(value instanceof Date)) {
    return value;
  }
  const shown = new Date(
    value.getUTCFullYear(), value.getUTCMonth(), value.getUTCDate(),
    value.getUTCHours(), value.getUTCMinutes(), value.getUTCSeconds(), value.getUTCMilliseconds(),
  );
  // West of UTC the server's time can still be to come here, and the forms refuse a later date than now.
  return shown.getTime() > Date.now() ? value : shown;
}

/** What is sent: the same day and time on the server. */
function sendVisitDate(field, value) {
  if (field.datePickerFormat !== 'calendar' || !(value instanceof Date)) {
    return value;
  }
  return new Date(Date.UTC(
    value.getFullYear(), value.getMonth(), value.getDate(),
    value.getHours(), value.getMinutes(), value.getSeconds(), value.getMilliseconds(),
  ));
}

const id = '([\\w$]+)';

const rules = [
  {
    // EncounterDatetimeAdapter's transformFieldValue(field, value) and getInitialValue(field, encounter, context).
    name: 'EncounterDatetimeAdapter',
    find: new RegExp(
      `(type:"encounterDatetime",component:\\{transformFieldValue:function\\(${id},${id},${id}\\)\\{${id}\\(\\2,)\\3(,null\\)\\},` +
        `getInitialValue:function\\(${id},${id},${id}\\)\\{return )(\\8\\?\\.encounterDatetime\\?new Date\\(\\8\\.encounterDatetime\\):\\9\\.sessionDate)\\}`,
      'g',
    ),
    replace: (_, start, field, value, __, ___, middle, readField, ____, _____, read) =>
      `${start}/*${lock}*/(${sendVisitDate.toString()})(${field},${value})${middle}(${readVisitDate.toString()})(${readField},${read})}`,
  },
];

const count = (source, text) => source.split(text).length - 1;

/** Returns the patched source, or null when the file does not hold the library. */
function patchSource(name, source) {
  if (source.includes(lock)) {
    throw new Error(`${name} is already patched`);
  }
  const found = rules.map((rule) => [...source.matchAll(rule.find)].length);
  if (found.every((matches) => matches === 0)) {
    return null;
  }
  rules.forEach((rule, index) => {
    if (found[index] !== 1) {
      throw new Error(`${name}: expected one ${rule.name}, found ${found[index]}`);
    }
  });
  return rules.reduce((patched, rule) => patched.replace(rule.find, rule.replace), source);
}

/** Returns the changed files. Throws unless exactly the expected files hold the library. */
function patchSources(sources) {
  const changed = new Map();
  for (const [name, source] of sources) {
    const patched = patchSource(name, source);
    if (patched !== null) {
      changed.set(name, patched);
    }
  }
  if (changed.size !== expectedFiles) {
    throw new Error(`${fromDir}: expected the form engine library in ${expectedFiles} files, found ${changed.size}`);
  }
  return changed;
}

function main(spaDir = process.env.SPA_DIR || '/app/spa') {
  const dir = path.join(spaDir, fromDir);
  if (!fs.existsSync(dir)) {
    throw new Error(`Expected ${dir}; check the pinned version and the patch order`);
  }
  const importMapPath = path.join(spaDir, 'importmap.json');
  const importMap = fs.readFileSync(importMapPath, 'utf8');
  if (count(importMap, `${fromDir}/`) !== 1 || importMap.includes(toDir)) {
    throw new Error(`Expected exactly one unpatched ${fromDir} import-map entry`);
  }
  const files = fs.readdirSync(dir).filter((name) => name.endsWith('.js'));
  const changed = patchSources(new Map(files.map((name) => [name, fs.readFileSync(path.join(dir, name), 'utf8')])));

  for (const [name, source] of changed) {
    fs.writeFileSync(path.join(dir, name), source);
  }
  // Overlay filesystems refuse to rename a directory from a lower layer.
  fs.cpSync(dir, path.join(spaDir, toDir), { recursive: true });
  fs.rmSync(dir, { recursive: true, force: true });
  fs.writeFileSync(importMapPath, importMap.replace(`${fromDir}/`, `${toDir}/`));
  console.log(`${toDir}: ${[...changed.keys()].join(', ')}`);
}

if (require.main === module) {
  main();
}

module.exports = { fromDir, lock, main, patchSource, patchSources, readVisitDate, sendVisitDate, toDir };
