'use strict';

const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const test = require('node:test');
const { anchor, main, patchSource, replacement, version } = require('./patch-extension-slot-state.cjs');

// The two functions as published in @openmrs/esm-extensions 10.0.0, dist/extensions.js.
const published = `function createNewExtensionSlotInfo(slotName, moduleName, state) {
    return {
        moduleName,
        name: slotName,
        attachedIds: [],
        config: null,
        state
    };
}
function updateExtensionSlotState(slotName, state, partial = false) {
    extensionInternalStore.setState((currentState)=>{
        const newState = partial ? merge(currentState.slots[slotName].state, state) : state;
        return {
            ...currentState,
            slots: {
                ...currentState.slots,
${anchor}
            }
        };
    });
}`;

/** Runs updateExtensionSlotState from the source on a store, and returns the resulting slots. */
function update(source, slots, slotName, state) {
  let current = { slots };
  const store = { setState: (updater) => (current = updater(current)) };
  new Function('extensionInternalStore', `${source}\nreturn updateExtensionSlotState;`)(store)(slotName, state);
  return current.slots;
}

/** What calculateAssignedIds does to every slot whenever the session changes. */
const assign = (slots) => Object.values(slots).map((slot) => [...slot.attachedIds]);

test('unpatched: a slot that changes to an unregistered name breaks the next session update', () => {
  // On logout the home page has no dashboard left, so its slot name becomes undefined.
  const slots = update(published, {}, undefined, { dashboardTitle: undefined });
  assert.throws(() => assign(slots), /not iterable|iterator/);
});

test('patched: the new name gets a complete, empty entry', () => {
  const slots = update(patchSource(published), {}, undefined, { dashboardTitle: 'x' });
  assert.deepEqual(assign(slots), [[]]);
  assert.deepEqual(slots.undefined.state, { dashboardTitle: 'x' });
});

test('patched: an existing slot keeps its attached extensions', () => {
  const slot = { name: 'a-slot', moduleName: 'app', attachedIds: ['one'], config: null, state: { old: true } };
  const slots = update(patchSource(published), { 'a-slot': slot }, 'a-slot', { old: false });
  assert.deepEqual(slots['a-slot'], { ...slot, state: { old: false } });
});

test('a second run, a drifted file and another version fail closed', (t) => {
  assert.throws(() => patchSource(patchSource(published)), /already patched/);
  assert.throws(() => patchSource('nothing here'), /found 0/);

  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'esm-extensions-'));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  t.mock.method(console, 'log', () => {});
  const file = path.join(dir, 'dist/extensions.js');
  const manifest = (v) => fs.writeFileSync(path.join(dir, 'package.json'), JSON.stringify({ version: v }));
  fs.mkdirSync(path.join(dir, 'dist'));
  fs.writeFileSync(file, published);

  manifest('11.0.0');
  assert.throws(() => main(dir), /remove this patch/);
  assert.equal(fs.readFileSync(file, 'utf8'), published);
  manifest(version);
  main(dir);
  assert.equal(fs.readFileSync(file, 'utf8').includes(replacement), true);
});
