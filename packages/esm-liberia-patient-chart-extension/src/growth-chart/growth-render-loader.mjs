/**
 * Lets the render probe import the .tsx files: TypeScript compiles them, Carbon and React are the real
 * ones, and the OpenMRS packages, i18n and SWR are the few functions below.
 */
import { existsSync, readFileSync } from 'node:fs';
import { registerHooks } from 'node:module';
import { fileURLToPath } from 'node:url';
import ts from 'typescript';

const stub = (source) => `data:text/javascript,${encodeURIComponent(source)}`;
const react = import.meta.resolve('react');
const stubs = {
  '@openmrs/esm-framework': stub(`
    export const Type = {};
    export const fhirBaseUrl = '/ws/fhir2/R4';
    export const restBaseUrl = '/ws/rest/v1';
    export const openmrsFetch = async () => ({});
    export const useConfig = () => globalThis.growthProbe.config;
    export const formatDate = (date) => date.toISOString().slice(0, 10);
    export const formatDatetime = (date) => date.toISOString().slice(0, 16);`),
  '@openmrs/esm-patient-common-lib': stub(`
    import React from '${react}';
    export const CardHeader = ({ title, children }) => React.createElement('header', null, title, children);
    export const EmptyState = ({ displayText }) => React.createElement('p', null, 'There are no ' + displayText);`),
  'react-i18next': stub(`
    export const useTranslation = () => ({
      t: (key, text, values = {}) => text.replace(/{{(\\w+)}}/g, (_, name) => values[name]),
    });`),
  swr: stub('export default (key) => globalThis.growthProbe.swr(key);'),
};

registerHooks({
  resolve(specifier, context, nextResolve) {
    if (stubs[specifier]) return { url: stubs[specifier], shortCircuit: true };
    if (specifier === '@carbon/react/icons') return nextResolve('@carbon/react/icons/index.js', context);
    if (specifier.endsWith('.scss')) {
      return { url: stub('export default new Proxy({}, { get: (_, name) => String(name) });'), shortCircuit: true };
    }
    if (specifier.startsWith('.') && context.parentURL?.includes('/src/')) {
      for (const extension of ['.tsx', '.ts']) {
        const url = new URL(specifier + extension, context.parentURL);
        if (existsSync(url)) return { url: url.href, shortCircuit: true };
      }
    }
    return nextResolve(specifier, context);
  },
  load(url, context, nextLoad) {
    if (!url.endsWith('.tsx')) return nextLoad(url, context);
    const { outputText } = ts.transpileModule(readFileSync(fileURLToPath(url), 'utf8'), {
      compilerOptions: { jsx: ts.JsxEmit.ReactJSX, module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022 },
    });
    return { format: 'module', source: outputText, shortCircuit: true };
  },
});
