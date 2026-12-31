'use strict';

/**
 * patch-form-engine-refused-values.cjs (LE-675)
 *
 * Problem (upstream bugs in @openmrs/esm-form-engine-lib 4.2.2, bundled into
 * @openmrs/esm-form-engine-app 12.3.4). The form can save something other than what it shows:
 *   1. A value is kept for the save only if it passes its checks at the moment it is entered. When a
 *      change to ANOTHER field makes it valid, it is shown and passes the checks of the save, but it
 *      is not sent. If an earlier value was valid, that one is sent instead.
 *   2. The answers of a group are sent from the group's own copy of its fields. A calculation that
 *      ends late, such as a check that waits for the history, puts an old copy of the group back, and
 *      the answers entered meanwhile are not sent.
 *   3. A new row that is removed before the save is sent all the same.
 *
 * Fix:
 *   1. A refused value takes the place of an earlier one and is marked. The save checks every field
 *      again, as before. A marked value that is now valid is sent; one still refused blocks the save,
 *      also on a field that has been disabled since.
 *   2. Before the save, each group takes its fields from the form's list of fields, which is up to
 *      date. Library 5.0.1-pre.2871 also reads them there.
 *   3. The answers of a removed new row are dropped, and its fields are not checked.
 *
 * Only marked values are handed over again at the save. To do so with every visible field would also
 * send values nobody entered, such as the visit date that is shown by default.
 *
 * Runs after patch-form-engine-reopened-rows.cjs, whose -liberia4 directory it renames to -liberia5.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia4`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia5`;
const lock = '__liberiaEmrRefusedValues';

// The library is in two files: chunk 5708.js, and main.js, which holds the whole app.
const expectedFiles = 2;

// The four functions below are serialised into the bundle, so they use no other name.

/** The value just entered or calculated does not pass its checks. */
function refuseValue(field, value, context) {
  field.meta.submission = { ...field.meta.submission, newValue: null, voidedValue: null, refused: true };
  if (value === undefined || value === null || value === '' || value.length === 0) {
    // An empty answer has nothing to wait for. In an edit, it removes the saved one.
    field.meta.submission.refused = false;
    context.formFieldAdapters[field.type].transformFieldValue(field, value, context);
  }
}

/** Before the checks of the save. */
function prepareSave({ formFields, deletedFields }) {
  for (const field of formFields) {
    const group = field.meta.groupId && formFields.find((item) => item.id === field.meta.groupId);
    if (group) {
      group.questions = group.questions.map((child) => (child.id === field.id ? field : child));
    }
  }
  const drop = (field) => {
    field.meta.submission = {};
    field.questions?.forEach(drop);
  };
  deletedFields?.filter((row) => !row.meta.initialValue?.omrsObject).forEach(drop);
}

/** Whether the save checks a visible field. The rows of a removed group stay in the list of fields. */
function isChecked(field, formFields) {
  const { submission, groupId } = field.meta;
  return (
    (!field.isDisabled || Boolean(submission?.refused || submission?.newValue)) &&
    (!groupId || formFields.some((item) => item.id === groupId))
  );
}

/** After the checks of one field. `errors` holds undefined for a check of an unknown type. */
function acceptValue(field, errors, values, context) {
  const { submission } = field.meta;
  if (!errors?.some(Boolean) && (submission?.refused || submission?.errors?.length)) {
    if (submission.refused) {
      context.formFieldAdapters[field.type].transformFieldValue(field, values[field.id], context);
    }
    // The message of a check that no longer fails goes too.
    field.meta.submission = { ...field.meta.submission, refused: false, errors: [] };
    context.removeInvalidField(field.id);
    context.updateFormField(field);
  }
  return errors;
}

const id = '([\\w$]+)';

const rules = [
  {
    // FormFieldRenderer's onAfterChange(value), after a change by the user.
    name: 'onAfterChange',
    find: new RegExp(
      `(${id}\\.meta\\.submission&&\\(\\2\\.meta\\.submission\\.errors=void 0,\\2\\.meta\\.submission\\.warnings=void 0)(\\),` +
        `(?:(?!transformFieldValue).){0,200}?,${id}\\.length)\\|\\|(${id}\\.transformFieldValue\\(\\2,(${id},${id})\\))`,
      'g',
    ),
    replace: (_, start, field, middle, __, transform, ___, args) =>
      `${start},${field}.meta.submission.refused=!1${middle}?(/*${lock}*/${refuseValue.toString()})(${field},${args}):${transform}`,
  },
  {
    // evaluateFieldDependents: a field calculated again because another one changed.
    name: 'evaluateFieldDependents',
    find: new RegExp(
      `(${id}\\.meta\\.submission\\.errors=${id},\\2\\.meta\\.submission\\.warnings=${id},)\\3\\.length\\|\\|` +
        `(${id}\\.formFieldAdapters\\[\\2\\.type\\]\\.transformFieldValue\\(\\2,(${id},\\6)\\))`,
      'g',
    ),
    replace: (_, start, field, errors, __, transform, ___, args) =>
      `${start}${field}.meta.submission.refused=!1,${errors}.length?(${refuseValue.toString()})(${field},${args}):${transform}`,
  },
  {
    // validateForm(context), which runs just before the save.
    name: 'validateForm',
    find: new RegExp(
      `(function ${id}\\(${id}\\)\\{let\\{formFields:${id},(?:(?!function ).){0,200}?,${id}=${id}\\(\\));return 0===\\4\\.filter\\(` +
        `(${id}=>!\\8\\.isHidden&&!\\8\\.isParentHidden)&&!\\8\\.isDisabled(&&!\\8\\.meta\\.submission\\?\\.unspecified&&!\\8\\.meta\\.repeat\\?\\.wasDeleted\\))` +
        `\\.flatMap\\(${id}=>(\\10\\.validators\\?\\.flatMap\\((?:(?!function ).){0,400}?\\}\\))\\)(\\.filter\\(${id}=>!!\\13\\)\\.length\\})`,
      'g',
    ),
    replace: (_, start, __, context, fields, values, ___, visible, field, rest, item, checks, end) =>
      `${start},${lock}=${context};return(${prepareSave.toString()})(${context}),0===${fields}.filter(` +
      `${visible}&&(${isChecked.toString()})(${field},${fields})${rest}` +
      `.flatMap(${item}=>(${acceptValue.toString()})(${item},${checks},${values},${lock}))${end}`,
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

module.exports = { acceptValue, fromDir, isChecked, lock, main, patchSource, patchSources, prepareSave, refuseValue, toDir };
