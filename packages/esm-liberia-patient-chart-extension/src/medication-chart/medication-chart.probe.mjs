/** Renders the medication chart in the states a user can meet and prints the HTML of each. */
import { readFileSync } from 'node:fs';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { default: MedicationChart } = await import('./medication-chart.component.tsx');
const { default: DoseForm } = await import('./dose-form.component.tsx');
const { chart, medicine, dose } = JSON.parse(readFileSync(0, 'utf8'));
const common = { serverNow: () => new Date(chart.now), save: async () => ({ result: 'saved' }), readAgain: async () => true, onClose() {} };
const render = (part = {}, props = {}) =>
  renderToStaticMarkup(createElement(MedicationChart, { ...common, chart: { ...chart, ...part }, ...props }));
const checked = { enabled: true, status: 'LISTED', notCompared: ['QA typed'], prescriptions: {
  [medicine.uuid]: { known: true, isNew: true, reason: null, warnings: [{ allergy: 'QA group', by: 'GROUP', ingredient: 'QA medicine' }] } } };
const open = { initialOpen: { medicine } };

console.log(JSON.stringify({
  list: render(),
  reader: render({ mayRecord: false, medicines: [{ ...medicine, canRecord: false }] }),
  stopped: render({ medicines: [{ ...medicine, canRecord: false, state: 'STOPPED' }] }),
  form: render({}, open),
  unread: render({ allergies: { status: 'NOT_READ' } }, open),
  unknown: render({ allergies: undefined }, open),
  notRecorded: render({ allergies: { status: 'NOT_RECORDED', names: [] } }),
  none: render({ allergies: { status: 'NONE', names: [] } }),
  earlier: renderToStaticMarkup(createElement(DoseForm, { ...common, chart, medicine, initialEarlier: [dose] })),
  history: render({ doses: [
    { ...dose, corrected: true, why: 'Wrong time', correctedBy: 'QA Midwife', correctedAt: chart.now },
    { ...dose, uuid: 'b', replaces: dose.uuid },
  ] }),
  notAdmitted: render({ admitted: false, admittedSince: null, medicines: [{ ...medicine, canRecord: false }] }),
  hidden: render({ medicines: [{ uuid: 'h', state: 'ACTIVE', canRecord: false, hidden: true }], doses: [{ uuid: 'd', time: chart.now, hidden: true }] }),
  others: render({ doses: [{ ...dose, same: 'x', medicine: 'QA other medicine' }] }, open),
  marked: render({ doses: [{ ...dose, amount: 500, prescribed: { amount: 250, unit: medicine.doseUnit, route: medicine.route } }] }),
  before: render({ medicines: [{ ...medicine, beforeAdmission: true, careSetting: 'OUTPATIENT' }] }),
  matches: render({ allergyCheck: checked }),
  matchesForm: render({ allergyCheck: checked }, open),
  notCompared: render({ allergyCheck: null }),
  zone: render({ utcOffset: -210 }),
  refusedForm: render({}, { ...open, trouble: 'refused' }),
  refusedList: render({}, { trouble: 'refused' }),
  stoppedForm: render({ medicines: [{ ...medicine, state: 'STOPPED', canRecord: false }] }, open),
  hiddenForm: render({ medicines: [{ uuid: medicine.uuid, state: 'ACTIVE', canRecord: false, hidden: true }] }, open),
  old: render({}, { trouble: 'failed' }),
}));
