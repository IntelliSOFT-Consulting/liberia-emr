'use strict';

/**
 * patch-vitals-row-actions.cjs (LE-346)
 *
 * Problem (@openmrs/esm-patient-vitals-app 12.3.4):
 *   The Vitals and Biometrics tables list readings from every encounter of the patient, whatever
 *   form saved them, and each row offers Edit and Delete. Both act on the row's encounter. On a row
 *   from an antenatal, Triage or OPD visit, Delete removes that whole visit record, and Edit writes to
 *   it without the rules of its own form.
 *
 * Fix: the menu shows only when the row's encounter has the configured vitals encounter type
 *   (vitals.encounterTypeUuid) and no form, as the vitals form saves it, or the configured vitals form
 *   (vitals.formUuid). The FHIR Observation has only a reference to its encounter, so the menu
 *   asks for the type and form. Until the answer is there, and when it cannot be had, there is no menu.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-patient-vitals-app-${version}`;
const toDir = `${fromDir}-liberia1`;
const lock = '__liberiaEmrVitalsRowActions';

// The menu is in two files: chunk 3703.js, and main.js, which holds the whole app.
const expectedFiles = 2;

// VitalsAndBiometricsActionMenu, up to and including the modal call, then its return. Names differ
// between the two files. Groups: 1 component, 3 encounterUuid, 4 framework, 5 React.
const id = '([\\w$]+)';
const menu = new RegExp(
  `var ${id}=function\\(${id}\\)\\{var ${id}=\\2\\.encounterUuid,(?:(?!=function\\(${id.slice(1, -1)}\\)\\{var ).){0,300}?` +
    `\\(0,${id}\\.useLayoutType\\)\\(\\),[\\w$]+=\\(0,${id}\\.useCallback\\)\\(function\\(\\)\\{\\(0,\\4\\.launchWorkspace2\\)` +
    `.{0,300}?\\(0,\\4\\.showModal\\)\\("vitals-biometrics-delete-confirmation-modal",\\{[^{}]*\\{[^{}]*\\},encounterUuid:\\3,[^{}]*\\}\\)\\},\\[[^\\]]*\\]\\);` +
    `(?=return [\\w$]+\\(\\)\\.createElement\\([\\w$]+\\.[\\w$]+,\\{className:[\\w$]+\\.layer\\})`,
  'g',
);

/** Serialised into the bundle, so it uses no outer name. Returns the hook that decides on a row. */
function rowActions() {
  // Both tables can hold the same encounter. Its type and form do not change.
  const requests = new Map();
  const load = (framework, uuid) => {
    if (!requests.has(uuid)) {
      const request = framework
        .openmrsFetch(`${framework.restBaseUrl}/encounter/${uuid}?v=custom:(uuid,encounterType:(uuid),form:(uuid))`)
        .then((response) => response.data);
      request.catch(() => requests.delete(uuid));
      requests.set(uuid, request);
    }
    return requests.get(uuid);
  };
  return function useSavedByVitalsForm(react, framework, uuid) {
    const vitals = framework.useConfig()?.vitals;
    const [encounter, setEncounter] = react.useState(null);
    react.useEffect(() => {
      let current = true;
      if (uuid) {
        load(framework, uuid).then(
          (loaded) => current && setEncounter(loaded),
          () => {},
        );
      }
      return () => {
        current = false;
      };
    }, [uuid]);
    const type = encounter?.encounterType?.uuid;
    return Boolean(
      type &&
        encounter.uuid === uuid &&
        type === vitals?.encounterTypeUuid &&
        (encounter.form === null || (encounter.form?.uuid && encounter.form.uuid === vitals.formUuid)),
    );
  };
}

const count = (source, text) => source.split(text).length - 1;

/** Returns the patched source, or null when the file does not hold the menu. */
function patchSource(name, source) {
  if (source.includes(lock)) {
    throw new Error(`${name} is already patched`);
  }
  if (!source.includes('"vitals-biometrics-delete-confirmation-modal",{closeDeleteModal')) {
    return null;
  }
  const found = [...source.matchAll(menu)];
  if (found.length !== 1) {
    throw new Error(`${name}: expected one row action menu, found ${found.length}`);
  }
  const [whole, , , uuid, framework, react] = found[0];
  return source.replace(
    whole,
    () => `var ${lock}=(${rowActions.toString()})();${whole}if(!${lock}(${react},${framework},${uuid}))return null;`,
  );
}

/** Returns the changed files. Throws unless exactly the expected files hold the menu. */
function patchSources(sources) {
  const changed = new Map();
  for (const [name, source] of sources) {
    const patched = patchSource(name, source);
    if (patched !== null) {
      changed.set(name, patched);
    }
  }
  if (changed.size !== expectedFiles) {
    throw new Error(`${fromDir}: expected the row action menu in ${expectedFiles} files, found ${changed.size}`);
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

module.exports = { fromDir, lock, main, menu, patchSource, patchSources, toDir };
