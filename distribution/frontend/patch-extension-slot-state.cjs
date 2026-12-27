'use strict';

/**
 * patch-extension-slot-state.cjs (LE-635)
 *
 * @openmrs/esm-extensions 10.0.0: updateExtensionSlotState() spreads the slot's existing entry and
 * adds the state. When a mounted ExtensionSlot changes its name, useExtensionSlot calls it for the
 * new name without registering that name first. If nothing is attached to it, the entry becomes
 * `{ state }` with no attachedIds, and every later store update throws "undefined is not iterable".
 *
 * The patch starts such an entry from createNewExtensionSlotInfo(), as registerExtensionSlot() does.
 * It edits the package installed for the openmrs CLI, before `openmrs build` compiles the app shell.
 * See packages/modify-pr/.patches/0012-esm-extensions-slot-state.md.
 */
const fs = require('node:fs');
const path = require('node:path');

const version = '10.0.0';
const anchor = `                [slotName]: {
                    ...currentState.slots[slotName],
                    state: newState
                }`;
const replacement = `                [slotName]: {
                    ...currentState.slots[slotName] ?? createNewExtensionSlotInfo(slotName),
                    state: newState
                }`;

const count = (source, text) => source.split(text).length - 1;

function patchSource(source) {
  if (source.includes(replacement)) {
    throw new Error('extensions.js is already patched');
  }
  const found = count(source, anchor);
  if (found !== 1 || count(source, 'function createNewExtensionSlotInfo(slotName') !== 1) {
    throw new Error(`expected exactly one updateExtensionSlotState anchor, found ${found}`);
  }
  return source.replace(anchor, () => replacement);
}

function main(packageDir = process.env.ESM_EXTENSIONS_DIR || '/app/cli/node_modules/@openmrs/esm-extensions') {
  const installed = JSON.parse(fs.readFileSync(path.join(packageDir, 'package.json'), 'utf8')).version;
  if (installed !== version) {
    throw new Error(`Expected @openmrs/esm-extensions ${version}, found ${installed}. 11.0.0 has its own fix: remove this patch.`);
  }
  const file = path.join(packageDir, 'dist/extensions.js');
  fs.writeFileSync(file, patchSource(fs.readFileSync(file, 'utf8')));
  console.log(`Patched extension slot state in @openmrs/esm-extensions ${version}`);
}

if (require.main === module) {
  main();
}

module.exports = { anchor, main, patchSource, replacement, version };
