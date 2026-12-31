/** Prints the HTML of each synthetic letter, as the browser would get it in the print frame. */
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';
import * as records from './letter-records.mjs';

const { buildLetter } = await import('./letter.ts');
const { default: PrintedLetter } = await import('./letter.component.tsx');

const months = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];
const two = (value) => String(value).padStart(2, '0');
const date = (value) => `${two(value.getDate())}-${months[value.getMonth()]}-${value.getFullYear()}`;
const format = {
  date,
  dateTime: (value) => `${date(value)}, ${two(value.getHours())}:${two(value.getMinutes())}`,
  age: (birth, on) => `${Math.floor((Date.parse(on) - Date.parse(birth)) / (365.25 * 86_400_000))} yrs`,
};
const t = (key, text) => text;

function html(kind, encounter, { schema, patient = records.patient(), canNumberPages = true } = {}) {
  const letter = buildLetter({
    encounter, patient, format, config: records.config[kind], facilityTag: records.config.healthFacilityTagUuid,
    schema: schema === undefined ? (kind === 'referral' ? records.referralForm : records.dischargeForm) : schema,
    printedBy: 'Garmai Yarkpawolo', now: new Date(2026, 11, 31, 8, 15),
  });
  const title = kind === 'referral' ? 'Referral letter' : 'Discharge summary';
  return `<!doctype html><html lang="en"><body>${renderToStaticMarkup(createElement(PrintedLetter, { letter, title, canNumberPages, t }))}</body></html>`;
}
const { referrals: r, discharges: d } = records;

console.log(JSON.stringify({
  referral: html('referral', r.full),
  referralMinimal: html('referral', r.minimal),
  referralLong: html('referral', r.long, { patient: records.longNamed }),
  referralHidden: html('referral', r.hidden),
  referralEdited: html('referral', r.edited),
  referralUnknownQuestion: html('referral', r.unknownQuestion),
  referralNoForm: html('referral', r.edited, { schema: null, canNumberPages: false }),
  referralNotLoaded: html('referral', r.notLoaded),
  referralNoPerson: html('referral', r.minimal, { patient: records.patient({}, { gender: null, birthdate: null }) }),
  discharge: html('dischargeSummary', d.full),
  dischargeMinimal: html('dischargeSummary', d.minimal),
  dischargeDied: html('dischargeSummary', d.died),
  dischargeVersionOne: html('dischargeSummary', d.versionOne, { schema: records.dischargeFormV1 }),
  dischargeNotLoaded: html('dischargeSummary', d.notLoaded),
  dischargeHidden: html('dischargeSummary', d.hiddenType),
}));
