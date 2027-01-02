/** Renders the Imaging page in the states a user can meet and prints the HTML of each. */
import { readFileSync } from 'node:fs';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { default: Imaging } = await import('./imaging.component.tsx');
const { RequestForm } = await import('./imaging-forms.component.tsx');
const { page, request, done, reported } = JSON.parse(readFileSync(0, 'utf8'));
const common = { save: async () => ({ result: 'saved' }), onClose() {} };
const render = (part = {}, initialOpen = null) => renderToStaticMarkup(createElement(Imaging, { ...common, page: { ...page, ...part }, initialOpen }));
const form = (initial, part = {}) => renderToStaticMarkup(createElement(RequestForm, { ...common, page: { ...page, ...part }, initial }));

console.log(JSON.stringify({
  requested: render(),
  reader: render({ mayRequest: false, mayReport: false }),
  noVisit: render({ hasVisit: false }),
  reported: render({ requests: [reported] }),
  hidden: render({ requests: [{ uuid: 'h', requestedAt: page.now, status: 'REQUESTED', urgency: 'ROUTINE', hidden: true }] }),
  notAsked: render({ requests: [{ ...request, pregnancy: null }] }),
  cancel: render({}, { form: 'cancel', request }),
  record: render({}, { form: 'result', request }),
  write: render({}, { form: 'result', request: done }),
  correct: render({}, { form: 'result', request: reported }),
  wrist: form('wrist'),
  man: form('wrist', { asksPregnancy: false }),
  scan: form('scan'),
}));
