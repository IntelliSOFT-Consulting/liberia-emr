'use strict';

/**
 * patch-form-engine-repeat-rows.cjs (LE-650)
 *
 * Problem (upstream bug in @openmrs/esm-form-engine-lib 4.2.2, bundled into
 * @openmrs/esm-form-engine-app 12.3.4):
 *   Each saved answer carries the path of its field: rfe-forms-length in the first row of a
 *   repeating group, rfe-forms-length_1 in the second. When a form is reopened and a field finds
 *   no answer with its own path, it takes any answer with the same concept. A blank answer in the
 *   first row therefore shows the second row's answer, and correcting it there changes the second
 *   row's record.
 *
 * Fix: the rule of library 5.0.1-pre.2871. The search by concept leaves out an answer whose path
 *   names another field of the form, or a repeat of the field itself. A repeat still takes its
 *   question's answers under any row number, because rows are numbered again when a form is
 *   reopened and each is filled from its own group only. An answer with no path, or with the path
 *   of a field the form no longer has, is found by concept as before.
 *
 * Runs after patch-form-engine-schema-identity.cjs, whose -liberia2 directory it renames to -liberia3.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia2`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia3`;
const lock = '__liberiaEmrRepeatRows';

// The library is in two files: chunk 5708.js, and main.js, which holds the whole app.
const expectedFiles = 2;

// findObsByFormField(obsList, claimedObsIds, field). Names differ between the two files.
const id = '([\\w$]+)';
const finder = new RegExp(
  `function ${id}\\(${id},${id},${id}\\)(\\{let ${id}=\\2\\.filter\\([^{}]*\`rfe-forms-\\$\\{\\4\\.id\\}\`[^{}]*` +
    `\`rfe-forms-\\$\\{\\4\\.id\\}\`&&${id}\\.concept\\.uuid==\\4\\.questionOptions\\.concept\\);if\\(!\\6\\?\\.length\\)\\{let ${id}=)` +
    `\\2\\.filter\\(${id}=>\\9\\.concept\\.uuid==\\4\\.questionOptions\\.concept\\)`,
  'g',
);

/** isBoundToAnotherField of the newer library. Serialised into the bundle, so it uses no other name. */
function boundElsewhere(obs, field, formFields) {
  const repeatedId = (fieldId) => (/^(.+)_\d+$/.exec(fieldId) || [])[1];
  const prefix = 'rfe-forms-';
  if (!obs.formFieldPath || !obs.formFieldPath.startsWith(prefix)) {
    return false;
  }
  const fieldId = obs.formFieldPath.slice(prefix.length);
  if (repeatedId(fieldId) === field.id) {
    return true;
  }
  const fields = formFields || [];
  // Repeats are added while the form is filled in, so they are not yet among its fields.
  const repeated = fields.some((one) => one.id === field.id) ? undefined : repeatedId(field.id);
  if (repeated && (fieldId === repeated || repeatedId(fieldId) === repeated)) {
    return false;
  }
  return fields.some((one) => one.id && (one.id === fieldId || one.id === repeatedId(fieldId)));
}

const count = (source, text) => source.split(text).length - 1;

/** Returns the patched source, or null when the file does not hold the library. */
function patchSource(name, source) {
  if (source.includes(lock)) {
    throw new Error(`${name} is already patched`);
  }
  const found = [...source.matchAll(finder)];
  if (found.length === 0) {
    return null;
  }
  if (found.length !== 1) {
    throw new Error(`${name}: expected one findObsByFormField, found ${found.length}`);
  }
  const [whole, fn, list, claimed, field, body, , , , obs] = found[0];
  const patched =
    `function ${fn}(${list},${claimed},${field},${lock}Fields)${body}${list}.filter(${obs}=>` +
    `${obs}.concept.uuid==${field}.questionOptions.concept&&!(${boundElsewhere.toString()})(${obs},${field},${lock}Fields))`;

  // Both callers are methods of the adapter: getInitialValue(field, source, context), getPreviousValue(…).
  const escaped = fn.replace(/\$/g, '\\$');
  const caller = new RegExp(
    `(async get(?:Initial|Previous)Value\\(${id},${id},${id}\\)\\{(?:(?!async get).){0,200}?(?<![\\w$])${escaped}\\((?:(?!async get).){0,80}?,${id},\\2)\\)`,
    'gs',
  );
  const callers = [...source.matchAll(caller)].length;
  if (callers !== 2 || count(source, `${fn}(`) < 3) {
    throw new Error(`${name}: expected 2 calls of findObsByFormField, found ${callers}`);
  }
  return source.replace(whole, () => patched).replace(caller, (_, call, __, ___, context) => `${call},${context}?.formFields)`);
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
    throw new Error(`${fromDir}: expected findObsByFormField in ${expectedFiles} files, found ${changed.size}`);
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

module.exports = { boundElsewhere, fromDir, lock, main, patchSource, patchSources, toDir };
