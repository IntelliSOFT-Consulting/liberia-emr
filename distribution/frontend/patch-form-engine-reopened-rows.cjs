'use strict';

/**
 * patch-form-engine-reopened-rows.cjs (LE-663)
 *
 * Problem (upstream bugs in @openmrs/esm-form-engine-lib 4.2.2, bundled into
 * @openmrs/esm-form-engine-app 12.3.4). When a saved visit with a repeating group is reopened:
 *   1. The calculated fields of the second and later rows are never calculated, and a change to a
 *      field they use does not calculate them either. The first row, and a row the user adds, are
 *      calculated. On the Immunization form the checks of a later vaccine stay empty, so the visit
 *      cannot be saved.
 *   2. The later rows are often missing. The answers are loaded twice at once, for two lists of the
 *      form's fields, and the first load to finish takes the saved rows, often for the list that
 *      is not shown.
 *   3. A saved answer to a calculated question is sent again as a new answer although nothing
 *      changed, so the visit holds it twice.
 *   4. A saved row that was removed is still validated. Its message is on a row no longer shown.
 *   5. A row added after a saved row was removed gets the removed row's number, and with it the
 *      removed row's fields and answers.
 *
 * Fix:
 *   1. Each later row is calculated from its own answers, in the order of its questions, with the
 *      engine's own function for the first row. A calculation that fails leaves its field empty, as
 *      in the first row, so a check that needs it still refuses the save.
 *   2. The answers are loaded once, for the list of fields that is shown. Library 5.0.1-pre.2871 also
 *      loads them once.
 *   3. The rule of the same library, for edits only: an unchanged saved answer is left alone.
 *   4. The fields of a removed saved row are not validated.
 *   5. A new row's number is above those of the removed rows too.
 *
 * Runs after patch-form-engine-repeat-rows.cjs, whose -liberia3 directory it renames to -liberia4.
 */

const fs = require('node:fs');
const path = require('node:path');

const version = '12.3.4';
const fromDir = `openmrs-esm-form-engine-app-${version}-liberia3`;
const toDir = `openmrs-esm-form-engine-app-${version}-liberia4`;
const lock = '__liberiaEmrReopenedRows';

// The library is in two files: chunk 5708.js, and main.js, which holds the whole app.
const expectedFiles = 2;

/**
 * Calculates a reopened row. `calculate` is the engine's evaluateCalculateExpression(field, values,
 * context). Serialised into the bundle, so it uses no other name.
 */
async function calculateRow(row, values, context, calculate) {
  // The row is not yet among the form's fields, and a calculation finds what it depends on there.
  const rowContext = { ...context, formFields: [...context.formFields, row, ...row.questions] };
  for (const field of row.questions) {
    if (field.questionOptions.calculate?.calculateExpression) {
      try {
        await calculate(field, values, rowContext);
      } catch (error) {
        console.error(error);
      }
    }
  }
}

const id = '([\\w$]+)';

// evaluateCalculateExpression(field, values, formContext)
const calculator = new RegExp(
  `async function ${id}\\(${id},${id},${id}\\)\\{let\\{formFields:[^{}]*\\}=\\4,${id}=\\2\\.questionOptions\\.calculate\\.calculateExpression,`,
  'g',
);

const rules = [
  {
    // The end of hydrateRepeatField(field, encounter, initialValues, context), for one obs group.
    name: 'hydrateRepeatField',
    find: new RegExp(
      `(${id}\\.questions\\.map\\(async ${id}=>\\{${id}\\[\\3\\.id\\]=await ${id}\\[${id}\\.type\\]\\.getInitialValue\\(\\3,\\{obs:\\[${id}\\]\\},${id}\\)\\}\\)\\),` +
        `${id}\\.push\\(\\7\\.uuid\\)),\\[\\2,\\.\\.\\.\\2\\.questions\\]`,
      'g',
    ),
    replace: (calculate) => (_, before, row, __, values, ___, ____, _____, context) =>
      `${before},await (/*${lock}*/${calculateRow.toString()})(${row},${values},${context},${calculate}),[${row},...${row}.questions]`,
  },
  {
    // FormProcessorFactory: useInitialValues waits until the context holds the fields to show, which
    // are formFieldsWithMeta, or rawFormFields when no concept was found.
    name: 'FormProcessorFactory',
    find: new RegExp(
      `(\\{formFields:${id},conceptReferences:${id}\\}=${id}\\(${id}\\),\\{concepts:${id},isLoading:${id}\\}=${id}\\([^()]*\\(${id}\\)\\),${id}=${id}\\(\\2,\\6\\),` +
        `(?:(?!conceptReferences).){0,400}?\\{isLoadingInitialValues:${id},initialValues:${id},error:${id}\\}=${id}\\(${id},${id}\\|\\|${id}\\|\\|\\7),${id}\\)`,
      'g',
    ),
    replace: () => (...found) => {
      const [, before, raw, , , , , , , , withMeta] = found;
      const context = found[19];
      return `${before}||${context}.formFields!==(${withMeta}?.length?${withMeta}:${raw}),${context})`;
    },
  },
  {
    // useInitialValues(formProcessor, isLoadingContextDependencies, context)
    name: 'useInitialValues',
    find: new RegExp(
      `(\\(${id},${id},${id}\\)=>\\{let)(\\[${id},${id}\\]=\\(0,${id}\\.useState\\)\\(!0\\),(?:(?!=>\\{let|useState\\)\\(!0\\)).){0,160}?` +
        `\\2&&!\\3&&\\4\\.formFields\\?\\.length&&Object\\.keys\\(\\4\\.formFieldAdapters\\)\\.length&&!Object\\.keys\\(${id}\\)\\.length&&)` +
        `\\2\\.getInitialValues\\(\\4\\)`,
      'g',
    ),
    replace: () => (_, start, processor, __, context, before, ___, ____, react) =>
      `${start} ${lock}Loaded=(0,${react}.useRef)(null),${before}${lock}Loaded.current!==${context}.formFields&&` +
      `(${lock}Loaded.current=${context}.formFields,${processor}).getInitialValues(${context})`,
  },
  {
    // The last step of the obs adapter's transformFieldValue(field, value, context).
    name: 'transformFieldValue',
    find: new RegExp(
      `(transformFieldValue:\\(${id},${id},${id}\\)=>\\((?:(?!transformFieldValue|tearDown).){0,420}?` +
        `:${id}\\(\\3\\))(\\?null:${id}\\(\\2,${id}\\(\\2,\\3\\),void 0\\),tearDown:)`,
      'g',
    ),
    replace: () => (_, before, field, __, context, ___, after) =>
      `${before}||"edit"===${context}?.sessionMode&&${field}.meta.initialValue?.omrsObject${after}`,
  },
  {
    // The fields that validateForm(context) checks.
    name: 'validateForm',
    find: new RegExp(
      `${id}=>!\\1\\.isHidden&&!\\1\\.isParentHidden&&!\\1\\.isDisabled&&!\\1\\.meta\\.submission\\?\\.unspecified`,
      'g',
    ),
    replace: () => (whole, field) => `${whole}&&!${field}.meta.repeat?.wasDeleted`,
  },
  {
    // The number of the row that Repeat adds. `removed` is its deletedFields.
    name: 'handleAdd',
    find: new RegExp(
      `${id}(\\.reduce\\(\\(${id},${id}\\)=>\\{let ${id}=Number\\(\\4\\.id\\.slice\\(${id}\\.id\\.length\\+1\\)\\);return Number\\.isFinite\\(\\5\\))`,
      'g',
    ),
    replace: (_, removed) => (__, rows, after, ___, row, ____, field) =>
      `[...${rows},...${removed}.filter(${row}=>${row}.id.startsWith(${field}.id+"_"))]${after}`,
  },
];

// Repeat's removeNthRow: setDeletedFields([...deletedFields, field]), removeFormField(field.id)
const remover = new RegExp(`wasDeleted:!0\\}(?:(?!wasDeleted:!0).){0,400}?,${id}\\(\\[\\.\\.\\.${id},${id}\\]\\),${id}\\(\\3\\.id\\)\\}`, 'g');

const count = (source, text) => source.split(text).length - 1;

function only(name, label, matches) {
  if (matches.length !== 1) {
    throw new Error(`${name}: expected one ${label}, found ${matches.length}`);
  }
  return matches[0];
}

/** Returns the patched source, or null when the file does not hold the library. */
function patchSource(name, source) {
  if (source.includes(lock)) {
    throw new Error(`${name} is already patched`);
  }
  if ([calculator, remover, ...rules.map((rule) => rule.find)].every((find) => source.search(find) === -1)) {
    return null;
  }
  const calculate = only(name, 'evaluateCalculateExpression', [...source.matchAll(calculator)])[1];
  const removed = only(name, 'removeNthRow', [...source.matchAll(remover)])[2];
  for (const rule of rules) {
    only(name, rule.name, [...source.matchAll(rule.find)]);
  }
  return rules.reduce((patched, rule) => patched.replace(rule.find, rule.replace(calculate, removed)), source);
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

module.exports = { calculateRow, fromDir, lock, main, patchSource, patchSources, toDir };
