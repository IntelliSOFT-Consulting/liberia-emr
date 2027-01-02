/** Renders what the pages say about a medicine and the allergies, and prints the HTML of each case. */
import { readFileSync } from 'node:fs';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { Warnings, Notes, OnPrescription, NotRead } = await import('./allergy-check.component.tsx');
const { warning, group, reason } = JSON.parse(readFileSync(0, 'utf8'));
const render = (component, props) => renderToStaticMarkup(createElement(component, props));
const state = (part) => ({ enabled: true, status: 'LISTED', notCompared: [], ...part });
const notes = (part, known = true, warnings = []) => render(Notes, { state: state(part), known, warnings });
const on = (check) => render(OnPrescription, { check, when: (date) => date });

console.log(JSON.stringify({
  ingredient: render(Warnings, { warnings: [warning] }),
  group: render(Warnings, { warnings: [group] }),
  compared: notes({}),
  matched: notes({}, true, [warning]),
  never: notes({ status: 'NOT_RECORDED' }),
  none: notes({ status: 'NONE' }),
  typed: notes({ notCompared: ['typed name', 'Peanuts'] }),
  unknown: notes({}, false),
  off: notes({ enabled: false }),
  withReason: on({ known: true, warnings: [group], isNew: false, reason }),
  added: on({ known: true, warnings: [warning], isNew: true, reason: null }),
  removed: on({ known: true, warnings: [], isNew: false, reason }),
  nothing: on({ known: true, warnings: [], isNew: false, reason: null }),
  hidden: on({ hidden: true }),
  notRead: render(NotRead, {}),
}));
