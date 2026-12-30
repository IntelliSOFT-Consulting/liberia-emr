import { readFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

// Runs after rbs-form-engine-stub-loader.mjs: adds .tsx, .ts without its extension, and the framework
// and translation functions that only the discharge chart uses.
const ts = createRequire(import.meta.url)('typescript');

export async function resolve(specifier, context, nextResolve) {
  if (specifier === '@openmrs/esm-framework' && !context.parentURL?.endsWith('chart-framework-stub.mjs')) {
    return { url: new URL('./chart-framework-stub.mjs', import.meta.url).href, shortCircuit: true };
  }
  if (specifier === 'react-i18next') {
    return { url: new URL('./chart-i18n-stub.mjs', import.meta.url).href, shortCircuit: true };
  }
  if (specifier.startsWith('.') && /\.tsx?$/.test(context.parentURL ?? '') && !/\.\w+$/.test(specifier)) {
    return nextResolve(`${specifier}.ts`, context);
  }
  return nextResolve(specifier, context);
}

export async function load(url, context, nextLoad) {
  if (!url.endsWith('.tsx')) return nextLoad(url, context);
  const { outputText } = ts.transpileModule(readFileSync(fileURLToPath(url), 'utf8'), {
    compilerOptions: { module: ts.ModuleKind.ESNext, target: ts.ScriptTarget.ES2022, jsx: ts.JsxEmit.React },
  });
  return { format: 'module', shortCircuit: true, source: outputText };
}
