import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, readdirSync } from 'node:fs';
import { join, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = resolve(fileURLToPath(new URL('../../../..', import.meta.url)));
const read = (path: string) => readFileSync(join(root, path), 'utf8');
const packageDir = 'packages/esm-liberia-patient-chart-extension';
const tablesDir = `${packageDir}/who-growth-standards`;
const content = (name: string) => `content-packages/content-liberia-${name}/configuration`;
const APP = '@liberiaemr/esm-liberia-patient-chart-extension';

describe('WHO growth standard tables', () => {
  const notice = read(`${tablesDir}/NOTICE.md`);

  it('are the files the notice describes, unchanged', () => {
    const files = readdirSync(join(root, tablesDir)).sort();
    assert.deepEqual(files, [
      'LICENSE', 'NOTICE.md', 'head-circumference-for-age.json', 'length-height-for-age.json',
      'weight-for-age.json', 'weight-for-length-height.json',
    ]);
    for (const file of files.filter((name) => name.endsWith('.json'))) {
      const sum = createHash('sha256').update(read(`${tablesDir}/${file}`)).digest('hex');
      assert.ok(notice.includes(`| \`${file}\` | \`${sum}\` |`), `${file} differs from the checksum in NOTICE.md`);
    }
  });

  it('are published with their licence and notice, and named in the package licence', () => {
    const manifest = JSON.parse(read(`${packageDir}/package.json`));
    assert.equal(manifest.license, 'MPL-2.0 AND GPL-3.0-only');
    assert.ok(manifest.files.includes('who-growth-standards') && manifest.files.includes('dist'));
    assert.match(read(`${tablesDir}/LICENSE`), /GNU GENERAL PUBLIC LICENSE\s+Version 3, 29 June 2007/);
  });
});

describe('growth chart in the shipped configuration', () => {
  const national = JSON.parse(read(`${content('national')}/frontend_configuration/config-national.json`));

  it('has the same access condition as the vitals and biometrics widgets beside it', () => {
    const slot = 'patient-chart-vitals-biometrics-dashboard-slot';
    const configured = Object.values(national)
      .map((module: any) => module?.extensionSlots?.[slot]?.configure).find(Boolean);
    assert.ok(configured['vitals-details-widget']);
    assert.deepEqual(configured['liberia-growth-chart'], configured['vitals-details-widget']);
    assert.deepEqual(configured['liberia-growth-chart'], configured['biometrics-details-widget']);
    const route = JSON.parse(read(`${packageDir}/src/routes.json`)).extensions
      .find((extension: { name: string }) => extension.name === 'liberia-growth-chart');
    assert.equal(route.slot, slot);
    assert.deepEqual(route.privileges, configured['liberia-growth-chart']['Display conditions'].privileges);
  });

  it('reads the concepts that the forms save', () => {
    const variables = new Map<string, string>();
    for (const name of ['national', 'opd-ipd']) {
      for (const line of read(`${content(name)}/variables.properties`).split('\n')) {
        const [key, value] = line.split('=');
        if (value && !key.startsWith('#')) variables.set(`\${${key.trim()}}`, value.trim());
      }
    }
    const opd = JSON.parse(read(`${content('opd-ipd')}/frontend_configuration/config-opd.json`));
    const growth = { ...national[APP].growthChart, ...opd[APP].growthChart };
    const ciel = (code: string) => code.padEnd(36, 'A');
    assert.deepEqual(
      Object.fromEntries(Object.entries(growth).map(([key, value]) => [key, variables.get(value as string)])),
      {
        weightConceptUuid: ciel('5089'),
        heightConceptUuid: ciel('5090'),
        birthWeightConceptUuid: ciel('5916'),
        oedemaConceptUuid: '96c0970e-4148-45ae-8130-29a0718dacfc',
        noOedemaConceptUuid: ciel('1107'),
        headCircumferenceConceptUuid: '8b55f950-1284-4a9f-82d3-3182f069fc5a',
      },
    );
  });
});
