'use strict';

/**
 * patch-form-engine-blank-answers.cjs (LE-676)
 *
 * Problem (upstream bug in @openmrs/esm-form-engine-lib 4.2.2, bundled into
 * @openmrs/esm-form-engine-app 12.3.4): the number field turns its text into a number with
 * Number(value), and Number('') is 0. A number that is typed and cleared is saved as 0.
 *
 * Fix: an empty number field hands over null, the value it has in a new form. The rest of the engine
 * already treats null as no answer: nothing is saved, a saved answer is voided, a mandatory field
 * blocks the save, and expressions see an empty answer. The checks of a form give the same result as
 * for a field that was never touched, which undefined would not. A typed 0 is still 0.
 *
 * Runs after patch-form-engine-refused-values.cjs, whose -liberia5 directory it renames to -liberia6.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia5`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia6`;
const lock = '__liberiaEmrBlankAnswers';

// The library is in two files: chunk 5708.js, and main.js, which holds the whole app.
const expectedFiles = 2;

const id = '([\\w$]+)';

const rules = [
  {
    // NumberField's handleChange(event, { value }).
    name: 'handleChange',
    find: new RegExp(`(\\(${id},\\{value:${id}\\}\\)=>\\{let ${id}=${id}\\(\\3\\);${id}\\()isNaN\\(\\4\\)\\?void 0:\\4\\)`, 'g'),
    replace: (_, start, __, value, number) => `${start}/*${lock}*/""===${value}||isNaN(${number})?null:${number})`,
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

module.exports = { fromDir, lock, main, patchSource, patchSources, toDir };
