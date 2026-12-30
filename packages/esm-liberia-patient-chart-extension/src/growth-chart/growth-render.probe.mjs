/** Renders the growth chart in the states a user can meet and prints the HTML of each. */
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { default: GrowthChart } = await import('./growth-chart.component.tsx');
const { default: Extension } = await import('./growth-chart.extension.tsx');
const { indexTables } = await import('./growth.ts');
const { loadGrowthTables } = await import('./who-tables.ts');

const tables = indexTables(await loadGrowthTables());
const dayMs = 86_400_000;
const birth = new Date(Date.now() - 800 * dayMs).toISOString().slice(0, 10);
const on = (day) => new Date(Date.parse(`${birth}T10:00:00Z`) + day * dayMs).toISOString();
let next = 0;
const m = (kind, value, day, oedema = false) =>
  ({ id: `m${next++}`, kind, value, recorded: on(day), encounter: `Encounter/${day}`, oedema });
const measurements = [
  m('birthWeight', 3.1, 6), m('weight', 6.1, 105), m('height', 61, 105), m('weight', 94, 400),
  m('weight', 10.5, 750), m('height', 86, 750), m('weight', 9.9, 600, true),
];
const boy = { sex: 'M', birthDate: birth };
const chart = (props) => renderToStaticMarkup(createElement(GrowthChart, {
  child: boy, measurements, tables, withHeadCircumference: true, ...props,
}));

const config = {
  growthChart: {
    weightConceptUuid: 'w', heightConceptUuid: 'h', birthWeightConceptUuid: 'b', headCircumferenceConceptUuid: 'hc',
    oedemaConceptUuid: 'oe', noOedemaConceptUuid: 'none',
  },
};
/** The whole extension, with what each of its three requests has answered. */
function extension({ birthDate = birth, person = { data: { data: { person: { gender: 'M', birthdate: `${birthDate}T00:00:00.000+0000`, birthdateEstimated: false } } } }, observations = { data: [] } } = {}) {
  const asked = [];
  globalThis.growthProbe = {
    config,
    swr(key) {
      if (key === null) return {};
      asked.push(Array.isArray(key) ? key[0] : key.split('?')[0]);
      if (Array.isArray(key)) return observations;
      return key.startsWith('/ws/rest') ? person : { data: tables };
    },
  };
  const html = renderToStaticMarkup(createElement(Extension, { patientUuid: 'p', patient: { birthDate } }));
  return { html, asked };
}
const weight = {
  id: 'o', status: 'final', code: { coding: [{ code: 'w' }] }, effectiveDateTime: on(100), valueQuantity: { value: 6 },
};

console.log(JSON.stringify({
  chart: chart(),
  table: chart({ initialView: 'table' }),
  both: chart({ initialIndicator: 'weightForLengthHeight' }),
  noHead: chart({ initialIndicator: 'headCircumferenceForAge' }),
  noHeadConcept: chart({ withHeadCircumference: false }),
  noSex: chart({ child: { sex: null, birthDate: birth } }),
  estimated: chart({ child: { sex: 'M', birthDate: null } }),
  estimatedByHeight: chart({ child: { sex: 'M', birthDate: null }, initialIndicator: 'weightForLengthHeight' }),
  shown: extension({ observations: { data: [weight] } }),
  none: extension(),
  loading: extension({ observations: {} }),
  failed: extension({ observations: { error: { response: { status: 500 } } } }),
  personFailed: extension({ person: { error: new Error('network') } }),
  denied: extension({ observations: { error: { response: { status: 403 } } } }),
  adult: extension({ birthDate: '1990-01-01' }),
  justFive: extension({ birthDate: `${new Date().getUTCFullYear() - 5}-01-01` }),
}));
