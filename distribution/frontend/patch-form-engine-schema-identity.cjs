'use strict';

/**
 * patch-form-engine-schema-identity.cjs
 *
 * Problem (upstream bug in @openmrs/esm-form-engine-app 12.3.4, still in 13.0.1):
 *   useFormSchema() returns a new schema object on every render. The form engine reloads its
 *   form when it gets a new object, and the reload hides sections and pages again from the
 *   form's INITIAL values. The answers stay selected, so a section that an answer had opened
 *   disappears until that answer is given again. The first answer in any form triggers this:
 *   it marks the workspace as having unsaved changes, and that renders the form again. The
 *   late reply of a schema that was first shown from the SWR cache does the same.
 *
 * Fix: keep the same schema object while its content is the same. The schema is plain JSON,
 *   so its text is the comparison. A schema that did change is still passed on.
 *
 * Runs after patch-form-engine-checkbox.cjs, whose -liberia1 directory it renames to -liberia2.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia1`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia2`;
const lock = '__liberiaEmrStableSchema';

// FormRenderer in chunk 999.js: const { schema, error, isLoading } = useFormSchema(formUuid);
// t is React there; the same component already calls (0,t.useMemo).
const anchor = 'w=x(d),_=w.schema,C=w.error,z=w.isLoading';
const replacement =
  'w=x(d),_=(0,t.useMemo)(function(){return w.schema},[JSON.stringify(w.schema)])/* ' +
  lock +
  ' */,C=w.error,z=w.isLoading';

const count = (source, text) => source.split(text).length - 1;

/** Returns the changed files. Throws unless the pinned bundle has the anchor exactly once. */
function patchSources(sources) {
  let anchors = 0;
  const changed = new Map();
  for (const [name, source] of sources) {
    if (source.includes(lock)) {
      throw new Error(`${name} is already patched`);
    }
    const found = count(source, anchor);
    anchors += found;
    if (found > 0) {
      changed.set(name, source.replace(anchor, () => replacement));
    }
  }
  if (anchors !== 1) {
    throw new Error(`${fromDir}: expected exactly one useFormSchema anchor, found ${anchors}`);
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

module.exports = { anchor, fromDir, lock, main, patchSources, replacement, toDir };
