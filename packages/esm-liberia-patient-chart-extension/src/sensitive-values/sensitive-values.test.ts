import assert from 'node:assert/strict';
import { describe, it } from 'node:test';
import { loadHistory } from '../immunizations/load-history.ts';
import { clock, controlState, holdsHiddenValue, isChartOf, RevealWatch } from './sensitive-values.ts';

const patient = 'da7f524f-27ce-4bb2-86d6-6d1d05312bd5';

function setUp({ openForm = false, endFails = false } = {}) {
  const log: string[] = [];
  const page = { path: `/openmrs/spa/patient/${patient}/chart/Visits`, now: 0, openForm };
  const watch = new RevealWatch(patient, 60_000, {
    pathname: () => page.path,
    end: async () => {
      log.push('end');
      if (endFails) throw new Error('offline');
    },
    reload: () => log.push('reload'),
    hasOpenForm: () => page.openForm,
    now: () => page.now,
  });
  return { log, page, watch };
}
const settled = () => new Promise((resolve) => setImmediate(resolve));

describe('the placeholder', () => {
  it('is found at any depth, and nothing else is', () => {
    assert.ok(holdsHiddenValue({ results: [{ obs: [{ value: { uuid: 'hidden-sensitive-value' } }] }] }));
    assert.ok(holdsHiddenValue([{ display: 'Final result: Hidden: sensitive' }]));
    assert.ok(!holdsHiddenValue({ display: 'Final result: Negative', value: null, count: 0 }));
  });
});

describe('a rule that reads recorded doses', () => {
  const load = (value: unknown) =>
    loadHistory('/ws/fhir2/R4/Immunization?patient=p', '/ws/rest/v1/encounter?patient=p', async (url) =>
      url.includes('fhir2') ? { resourceType: 'Bundle', type: 'searchset' } : { results: [{ uuid: 'e', obs: [{ value }] }] as never[] },
    );

  it('fails instead of taking a hidden record for a missing one', async () => {
    await assert.rejects(load({ uuid: 'hidden-sensitive-value' }), /hidden sensitive values/);
    assert.equal((await load({ uuid: 'dose-1' })).encounters.length, 1);
  });
});

describe('the control', () => {
  it('is not there while the switch is off or not known', () => {
    assert.equal(controlState(null, 0), 'none');
    assert.equal(controlState({ enabled: false, permitted: true }, 0), 'none');
  });

  it('offers the values only to a permitted user, and says when the settings are broken', () => {
    assert.equal(controlState({ enabled: true, permitted: false }, 0), 'hidden');
    assert.equal(controlState({ enabled: true, permitted: true }, 0), 'canShow');
    assert.equal(controlState({ enabled: true, permitted: true }, 5), 'shown');
    assert.equal(controlState({ enabled: true, permitted: false, problem: 'why' }, 0), 'problem');
  });

  it('shows the time left', () => {
    assert.equal(clock(299.2), '5:00');
    assert.equal(clock(9), '0:09');
    assert.equal(clock(-1), '0:00');
  });
});

describe('a reveal', () => {
  it('knows the chart it belongs to', () => {
    assert.ok(isChartOf(`/openmrs/spa/patient/${patient}/chart`, patient));
    assert.ok(!isChartOf(`/openmrs/spa/patient/${patient}/edit`, patient));
    assert.ok(!isChartOf('/openmrs/spa/patient/other/chart/Visits', patient));
  });

  it('ends on the server and loads the page again when the time is up', async () => {
    const { log, page, watch } = setUp();
    page.now = 59_000;
    watch.tick();
    assert.deepEqual(log, []);
    page.now = 60_000;
    watch.tick();
    watch.tick();
    await settled();
    assert.deepEqual(log, ['end', 'reload']);
  });

  it('waits for an open form when the time is up', async () => {
    const { log, page, watch } = setUp({ openForm: true });
    page.now = 61_000;
    watch.tick();
    assert.deepEqual(log, []);
    page.openForm = false;
    watch.tick();
    await settled();
    assert.deepEqual(log, ['end', 'reload']);
  });

  it('ends when the chart closes, not when its page changes', async () => {
    const { log, page, watch } = setUp();
    page.path = `/openmrs/spa/patient/${patient}/chart/Results`;
    watch.navigated();
    assert.deepEqual(log, []);
    page.path = '/openmrs/spa/home';
    watch.navigated();
    await settled();
    assert.deepEqual(log, ['end', 'reload']);
  });

  it('ends when the tab closes', async () => {
    const { log, watch } = setUp();
    watch.left();
    watch.left();
    await settled();
    assert.deepEqual(log, ['end']);
  });

  it('is forgotten by the page even when the server cannot be reached', async () => {
    const { log, watch } = setUp({ endFails: true });
    await watch.hide();
    assert.deepEqual(log, ['end', 'reload']);
    assert.equal(watch.secondsLeft(), 0);
  });
});
