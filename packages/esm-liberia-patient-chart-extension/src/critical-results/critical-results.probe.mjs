/** Renders the critical results of a client in the states a user can meet and prints the HTML of each. */
import { readFileSync } from 'node:fs';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { OpenResults, ConfirmedResults } = await import('./critical-results.component.tsx');
const { waits, seen, hidden } = JSON.parse(readFileSync(0, 'utf8'));
const on = (...results) => ({ enabled: true, results });
const open = (data, props = {}) => renderToStaticMarkup(createElement(OpenResults, { data, confirm: async () => ({ result: 'saved' }), ...props }));
const done = (data) => renderToStaticMarkup(createElement(ConfirmedResults, { data }));

console.log(JSON.stringify({
  off: open({ enabled: false }) + done({ enabled: false }) + open(undefined) + done(undefined),
  none: open(on(seen)) + done(on(waits)),
  waits: open(on(waits, seen)),
  reader: open(on({ ...waits, mayConfirm: false, overdue: true })),
  high: open(on({ ...waits, level: 'HIGH', limit: null })),
  hidden: open(on(hidden)),
  failed: open(on(), { failed: true }),
  seen: done(on(waits, seen)),
}));
