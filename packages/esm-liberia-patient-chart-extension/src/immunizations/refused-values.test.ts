import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { dirname, resolve } from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

/** LE-675: what the Immunization form shows is what it saves, also after a value was refused for a while. */
interface Run {
  saved: boolean;
  errors: Record<string, string>;
  sent: Array<string | string[]>;
}
type Probe = Record<'allowed' | 'secondRow' | 'stillRefused' | 'refusedLater' | 'refusedLaterAndBack', Run> & { edit: Record<string, Run> };

const here = dirname(fileURLToPath(import.meta.url));

/** The real form in the pinned form engine library, as published or with the rules of the image's patches. */
function probe(patched: boolean): Probe {
  const result = spawnSync(process.execPath, [
    '--experimental-strip-types',
    '--import', resolve(here, '../liberia-obs-widget/rbs-form-engine-register.mjs'),
    ...(patched ? ['--import', resolve(here, 'form-engine-reopened-rows.mjs')] : []),
    resolve(here, 'refused-values.probe.mjs'),
  ], { encoding: 'utf8', maxBuffer: 16 * 1024 * 1024 });
  if (result.status !== 0) throw new Error(result.stderr || `probe exited ${result.status}`);
  return JSON.parse(result.stdout);
}

const GIVEN = 'This vaccine has already been recorded for this patient.';
const out = probe(true);
const saves = (run: Run, sent: Run['sent']) => assert.deepEqual([run.saved, run.errors, run.sent], [true, {}, sent]);
const refuses = (run: Run, errors: Record<string, string>) => assert.deepEqual([run.saved, run.errors], [false, errors]);
const row = (vaccine: string, route: string, suffix = '') => [
  `new vaccine_name${suffix}=${vaccine}`, `new route${suffix}=${route}`, `new return_date${suffix}=2099-01-05`,
];

describe('a route chosen while the vaccine is refused', () => {
  it('is lost or wrong in the engine as published', () => {
    const published = probe(false);
    saves(published.allowed, [['new vaccine_name=bcg', 'new return_date=2099-01-05']]);
    // The form shows intradermal.
    saves(published.refusedLaterAndBack, [row('bcg', 'oral')]);
  });

  it('is saved once an allowed vaccine takes its place, in the first row and in a later one', () => {
    saves(out.allowed, [row('bcg', 'oral')]);
    saves(out.secondRow, [row('bcg', 'intradermal'), row('ipv', 'oral', '_1')]);
  });

  it('blocks the save while the vaccine is refused, whichever was entered first', () => {
    refuses(out.stillRefused, { route: GIVEN });
    refuses(out.refusedLater, { route: GIVEN });
  });

  it('takes the place of the route chosen before', () => {
    saves(out.refusedLaterAndBack, [row('bcg', 'intradermal')]);
  });
});

describe('a reopened visit', () => {
  it('changes the saved answer and adds no second one', () => {
    saves(out.edit.route, [['saved-route route=oral']]);
    saves(out.edit.otherVaccine, [['saved-vaccine_1 vaccine_name_1=ipv', 'saved-route_1 route_1=oral']]);
  });

  it('sends nothing when the saved answers are back', () => {
    saves(out.edit.unchanged, []);
    saves(out.edit.routeAndBack, []);
  });

  it('is not saved with a refused vaccine, unless its row is removed', () => {
    refuses(out.edit.refused, { route: GIVEN });
    saves(out.edit.removed, ['saved-group_1 voided']);
  });
});
