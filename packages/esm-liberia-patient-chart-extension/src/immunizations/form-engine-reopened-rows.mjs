import { readFileSync } from 'node:fs';
import { createRequire, register } from 'node:module';
import { isMainThread } from 'node:worker_threads';

/**
 * Gives the form engine library in node_modules the rules that five patches in distribution/frontend
 * give the compiled app: patch-form-engine-repeat-rows.cjs (LE-650), patch-form-engine-reopened-rows.cjs
 * (LE-663), patch-form-engine-refused-values.cjs (LE-675), patch-form-engine-blank-answers.cjs (LE-676,
 * LE-677) and patch-form-engine-visit-date.cjs (LE-684).
 * Load it with --import, after the loader that stubs the framework. Two rules of the LE-663 patch are in
 * React components, which the probes do not draw.
 */
const patches = '../../../../distribution/frontend/patch-form-engine';
const { calculateRow } = createRequire(import.meta.url)(`${patches}-reopened-rows.cjs`);
const { boundElsewhere } = createRequire(import.meta.url)(`${patches}-repeat-rows.cjs`);
const { acceptValue, isChecked, prepareSave, refuseValue } = createRequire(import.meta.url)(`${patches}-refused-values.cjs`);
const { voidHidden } = createRequire(import.meta.url)(`${patches}-blank-answers.cjs`);
const { readVisitDate, sendVisitDate } = createRequire(import.meta.url)(`${patches}-visit-date.cjs`);

const rules = {
  'processors/encounter/encounter-form-processor.js': [
    ['async function evaluateCalculateExpression(', 'export async function evaluateCalculateExpression('],
  ],
  'processors/encounter/encounter-processor-helper.js': [
    ['assignedObsIds.push(group.uuid);', `assignedObsIds.push(group.uuid);
      const { evaluateCalculateExpression } = await import('./encounter-form-processor.js');
      await (${calculateRow})(clone, initialValues, context, evaluateCalculateExpression);`],
    ["if (nestedField.type === 'obsGroup') {", `if (nestedField.isHidden) addObsToList(obsGroup.groupMembers, (${voidHidden})(nestedField));
        else if (nestedField.type === 'obsGroup') {`],
  ],
  'adapters/obs-adapter.js': [
    ['findObsByFormField(flattenObsList(encounter.obs), assignedObsIds, field);\n        if', 'findObsByFormField(flattenObsList(encounter.obs), assignedObsIds, field, context.formFields);\n        if'],
    ['function findObsByFormField(obsList, claimedObsIds, field)', 'function findObsByFormField(obsList, claimedObsIds, field, formFields)'],
    ['obsList.filter((obs)=>obs.concept.uuid == field.questionOptions.concept);', `obsList.filter((obs)=>obs.concept.uuid == field.questionOptions.concept && !(${boundElsewhere})(obs, field, formFields));`],
    [`if (!isEmpty(value)) {
            return gracefullySetSubmission(field, constructObs(`, `if (!isEmpty(value)) {
            if (context?.sessionMode === 'edit' && field.meta.initialValue?.omrsObject) return null;
            return gracefullySetSubmission(field, constructObs(`],
  ],
  'adapters/encounter-datetime-adapter.js': [
    ['gracefullySetSubmission(field, value, null);', `gracefullySetSubmission(field, (${sendVisitDate})(field, value), null);`],
    ['return sourceObject?.encounterDatetime ? new Date(sourceObject.encounterDatetime) : context.sessionDate;',
      `return (${readVisitDate})(field, sourceObject?.encounterDatetime ? new Date(sourceObject.encounterDatetime) : context.sessionDate);`],
  ],
  'provider/form-factory-helper.js': [
    ['!field.isDisabled && !field.meta.submission?.unspecified', '!field.isDisabled && !field.meta.submission?.unspecified && !field.meta.repeat?.wasDeleted'],
    ['const values = getValues();', `const values = getValues(); (${prepareSave})(context);`],
    ['&& !field.isDisabled &&', `&& (${isChecked})(field, formFields) &&`],
    ['.flatMap((field)=>field.validators?.flatMap(', `.flatMap((field)=>(${acceptValue})(field, field.validators?.flatMap(`],
    ['})).filter((error)=>Boolean(error))', '}), values, context)).filter((error)=>Boolean(error))'],
  ],
  'components/inputs/number/number.component.js': [
    ['setFieldValue(isNaN(parsedValue) ? undefined : parsedValue);', "setFieldValue(value === '' || isNaN(parsedValue) ? null : parsedValue);"],
  ],
  'components/renderer/field/fieldLogic.js': [
    ['if (!errors.length) {', `dependent.meta.submission.refused = false;
      if (errors.length) (${refuseValue})(dependent, result, context);
      if (!errors.length) {`],
    // The user's own changes are in a React component. The harness calls this instead.
    ['export function validateFieldValue(', `export const refuseValue = ${refuseValue};\nexport function validateFieldValue(`],
  ],
};

export async function load(url, context, nextLoad) {
  const file = Object.keys(rules).find((name) => url.endsWith(`/esm-form-engine-lib/dist/${name}`));
  if (!file) {
    return nextLoad(url, context);
  }
  let source = readFileSync(new URL(url), 'utf8');
  for (const [find, replacement] of rules[file]) {
    if (source.split(find).length !== 2) {
      throw new Error(`${file}: expected once: ${find}`);
    }
    source = source.replace(find, () => replacement);
  }
  return { format: 'module', shortCircuit: true, source };
}

if (isMainThread) {
  register(import.meta.url);
}
