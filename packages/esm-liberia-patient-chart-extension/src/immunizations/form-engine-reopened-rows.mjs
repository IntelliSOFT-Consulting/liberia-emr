import { readFileSync } from 'node:fs';
import { createRequire, register } from 'node:module';
import { isMainThread } from 'node:worker_threads';

/**
 * Gives the form engine library in node_modules the rules that
 * distribution/frontend/patch-form-engine-reopened-rows.cjs gives the compiled app (LE-663), and the
 * rule of patch-form-engine-repeat-rows.cjs, on which it builds (LE-650).
 * Load it with --import, after the loader that stubs the framework. The other two rules of that
 * patch are in React components, which the probes do not draw.
 */
const patches = '../../../../distribution/frontend/patch-form-engine';
const { calculateRow } = createRequire(import.meta.url)(`${patches}-reopened-rows.cjs`);
const { boundElsewhere } = createRequire(import.meta.url)(`${patches}-repeat-rows.cjs`);

const rules = {
  'processors/encounter/encounter-form-processor.js': [
    ['async function evaluateCalculateExpression(', 'export async function evaluateCalculateExpression('],
  ],
  'processors/encounter/encounter-processor-helper.js': [
    ['assignedObsIds.push(group.uuid);', `assignedObsIds.push(group.uuid);
      const { evaluateCalculateExpression } = await import('./encounter-form-processor.js');
      await (${calculateRow})(clone, initialValues, context, evaluateCalculateExpression);`],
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
  'provider/form-factory-helper.js': [
    ['!field.isDisabled && !field.meta.submission?.unspecified', '!field.isDisabled && !field.meta.submission?.unspecified && !field.meta.repeat?.wasDeleted'],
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
