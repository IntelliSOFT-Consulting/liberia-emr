import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '../../../..');
const read = (path: string) => readFileSync(resolve(root, path), 'utf8');
const national = 'content-packages/content-liberia-national/configuration/backend_configuration';
const QUESTION = '${var.concept.national.cause-of-death.uuid}';

const row = read(`${national}/concepts/concepts-cause-of-death-national.csv`)
  .split('\n')
  .find((line) => line.startsWith(QUESTION));
const tokens = (text: string) => text.match(/\$\{var\.concept\.[^}]+\}/g) ?? [];
const answers = tokens(row ?? '').slice(1);
const sql = read('modules/mambaetl/api/src/main/mamba/_etl/derived/ncd/sp_mamba_fact_ncd_death.sql');
const groups = new Map<string, string>();
for (const [, concepts, group] of sql.matchAll(/WHEN c\.uuid (?:=|IN) ([^T]*?) THEN '(\w+)'/g)) {
  for (const token of tokens(concepts)) groups.set(token, group);
}
const ciel = (id: string) => `\${var.concept.ciel.${id}.uuid}`;

describe('cause of death answers', () => {
  it('are the question the Mark patient deceased screen reads', () => {
    const property = /<property>concept\.causeOfDeath<\/property>\s*<value>([^<]+)<\/value>/;
    assert.equal(read(`${national}/globalproperties/gp-cause-of-death.xml`).match(property)?.[1], QUESTION);
    const common = 'content-packages/content-common/configuration/backend_configuration/globalproperties';
    assert.doesNotMatch(read(`${common}/globalproperties-common.xml`), /concept\.causeOfDeath/);
  });

  it('are each in exactly one death report group, and no group names another concept', () => {
    assert.equal(new Set(answers).size, answers.length);
    assert.deepEqual([...groups.keys()].sort(), [...answers].sort());
  });

  it('keep the six older answers in their groups', () => {
    const older = { '116030': 'cancer', '151673': 'infectious', '124193': 'trauma', '166078': 'unnatural', '5622': 'other', '1067': 'unknown' };
    for (const [id, group] of Object.entries(older)) assert.equal(groups.get(ciel(id)), group, id);
  });

  it('count every cancer site as cancer and stroke as cardiovascular', () => {
    for (const id of ['113753', '116023', '134788', '135118']) assert.equal(groups.get(ciel(id)), 'cancer', id);
    assert.equal(groups.get(ciel('111103')), 'cvd');
  });

  it('end with Other, which opens the free-text box, and Unknown', () => {
    assert.deepEqual(answers.slice(-2), [ciel('5622'), ciel('1067')]);
  });
});
