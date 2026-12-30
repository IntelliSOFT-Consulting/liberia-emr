import { getGlobalStore } from '@openmrs/esm-framework';

/**
 * Registers a helper on the React form engine expression registry.
 *
 * This is the same global store and mutation that
 * `registerExpressionHelper()` in `@openmrs/esm-form-engine-lib` uses
 * (`FormsStore` = `forms-engine-store`). Going through the shared framework
 * store avoids bundling a second copy of the form-engine library, whose
 * private registry the running form engine would never see.
 */
export function registerFormEngineExpressionHelper(name: string, fn: Function) {
  const state = formsEngineState();
  if (!state.expressionHelpers) {
    state.expressionHelpers = {};
  }
  state.expressionHelpers[name] = fn;
}

type ControlRegistration = { name: string; load: () => Promise<{ default: unknown }> };

/**
 * Registers a control for a `rendering` the engine does not have, as `registerControl()` does. An engine
 * that finds no control for a rendering leaves the question out and still saves the form.
 */
export function registerFormEngineControl(name: string, load: ControlRegistration['load']) {
  const state = formsEngineState();
  state.controls ??= [];
  if (!state.controls.some((control) => control.name === name)) {
    state.controls.push({ name, load });
  }
}

function formsEngineState() {
  return getGlobalStore('forms-engine-store', {
    controls: [],
    postSubmissionActions: [],
    expressionHelpers: {},
    fieldValidators: [],
    fieldValueAdapters: [],
    dataSources: [],
    formSchemaTransformers: [],
  }).getState() as { expressionHelpers?: Record<string, Function>; controls?: ControlRegistration[] };
}
