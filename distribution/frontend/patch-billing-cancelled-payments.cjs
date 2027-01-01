'use strict';

/**
 * patch-billing-cancelled-payments.cjs (LE-693)
 *
 * Problem (@openmrs/esm-billing-app 1.3.1):
 *   The bill page adds up and lists every payment of a bill, also a voided one. After a payment is cancelled the
 *   page still shows it as tendered, the amount due stays 0, and the payment form is closed, so the right payment
 *   cannot be entered on the bill.
 *
 * Fix: mapBillProperties, which prepares a bill for the pages, leaves out voided payments. The sum, the list of
 *   payments and the printed invoice all read from there.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '1.3.1';
const fromDir = `openmrs-esm-billing-app-${version}`;
const toDir = `${fromDir}-liberia1`;
const lock = '/*liberiaEmrCancelledPayments*/';

// mapBillProperties is in two files: chunk 990.js, and main.js, which holds the whole app.
const expectedFiles = 2;

// tenderedAmount:(null!=(i=null==e?void 0:e.payments)?i:[]).map( ... Names differ between the two files.
const id = '[\\w$]+';
const sum = new RegExp(`tenderedAmount:(\\(null!=\\(${id}=null==(${id})\\?void 0:\\2\\.payments\\)\\?${id}:\\[\\]\\))(?=\\.map\\()`, 'g');

const count = (source, text) => source.split(text).length - 1;

/** Returns the patched source, or null when the file does not hold the sum. */
function patchSource(name, source) {
  if (source.includes(lock)) {
    throw new Error(`${name} is already patched`);
  }
  if (!source.includes('tenderedAmount:')) {
    return null;
  }
  const found = [...source.matchAll(sum)];
  if (found.length !== 1 || count(source, 'tenderedAmount:') !== 1) {
    throw new Error(`${name}: expected one sum of payments, found ${found.length}`);
  }
  const [whole, payments] = found[0];
  const kept = `${payments}.filter(function(p){return!p.voided})`;
  // It comes after the copy of the bill in the same object, so these payments replace the copied ones.
  return source.replace(whole, () => `${lock}payments:${kept},tenderedAmount:${kept}`);
}

/** Returns the changed files. Throws unless exactly the expected files hold the sum. */
function patchSources(sources) {
  const changed = new Map();
  for (const [name, source] of sources) {
    const patched = patchSource(name, source);
    if (patched !== null) {
      changed.set(name, patched);
    }
  }
  if (changed.size !== expectedFiles) {
    throw new Error(`${fromDir}: expected the sum of payments in ${expectedFiles} files, found ${changed.size}`);
  }
  return changed;
}

function main(spaDir = process.env.SPA_DIR || '/app/spa') {
  const dir = path.join(spaDir, fromDir);
  if (!fs.existsSync(dir)) {
    throw new Error(`Expected ${dir}; check the pinned version`);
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
