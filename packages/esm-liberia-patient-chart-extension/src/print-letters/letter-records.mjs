/** Synthetic records in the shape the server returns, for the forms and the configuration that we ship. */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const packages = fileURLToPath(new URL('../../../../content-packages/', import.meta.url));
const read = (path) => readFileSync(`${packages}${path}`, 'utf8');
const national = 'content-liberia-national/configuration';
const opd = 'content-liberia-opd-ipd/configuration';

export const variables = {};
for (const path of ['content-common/configuration', national, opd]) {
  for (const line of read(`${path}/variables.properties`).split('\n')) {
    const [, key, value] = /^(var\.[^=\s]+)\s*=\s*(\S+)/.exec(line) ?? [];
    if (key) variables[key] = value;
  }
}
const v = (key) => {
  if (!variables[key]) throw new Error(`No variable ${key}`);
  return variables[key];
};
const json = (path) => JSON.parse(read(path).replace(/\$\{(var\.[^}]+)\}/g, (_, key) => v(key)));

const app = '@liberiaemr/esm-liberia-patient-chart-extension';
export const config = {
  ...json(`${national}/frontend_configuration/config-national.json`)[app].printLetters,
  ...json(`${opd}/frontend_configuration/config-opd.json`)[app].printLetters,
};
config.referral.keyQuestionsWhen = [];
config.dischargeSummary.leaveOut = [];

export const referralForm = json(`${national}/backend_configuration/ampathforms/referral-national.json`);
export const dischargeForm = json(`${opd}/backend_configuration/ampathforms/discharge_summary.json`);
/** Version 1.0, before LE-668: the same questions without the lists from the chart. */
export const dischargeFormV1 = structuredClone(dischargeForm);
dischargeFormV1.version = '1.0';
for (const section of dischargeFormV1.pages.flatMap((page) => page.sections)) {
  section.questions = section.questions.filter((question) => question.questionOptions.rendering !== 'liberia-admission-chart');
}

const national_ = (name) => v(`var.concept.national.referral-${name}.uuid`);
const ipd = (name) => v(`var.concept.ipd.${name}.uuid`);
let next = 0;
const obs = (concept, value, display = 'A concept') =>
  ({ uuid: `obs-${next++}`, voided: false, concept: { uuid: concept, display }, value });
const coded = (uuid, display = 'Dictionary name') => ({ uuid, display });
const day = (date) => `${date}T00:00:00.000+0000`;

const root = {
  uuid: 'facility', display: 'Example Health Center',
  tags: [{ uuid: v('var.locationtag.health-facility.uuid') }], parentLocation: null,
};
const place = (display) => ({ uuid: display, display, tags: [], parentLocation: root });
const provider = (name, dateCreated) => ({ voided: false, auditInfo: { dateCreated }, provider: { display: name, person: { display: name } } });

export const patient = (changes = {}, person = {}) => ({
  uuid: 'patient',
  identifiers: [
    { identifier: 'OLD-1', preferred: true, voided: true, identifierType: { display: 'Old number' } },
    { identifier: 'NID-000111', preferred: false, voided: false, identifierType: { display: 'National ID' } },
    { identifier: 'LBR-0001234', preferred: true, voided: false, identifierType: { display: 'MOH Health Record Number' } },
  ],
  person: { display: 'Korto Flomo Kpannah', gender: 'F', birthdate: day('1994-03-12'), birthdateEstimated: false, ...person },
  ...changes,
});
export const longNamed = patient({}, {
  display: 'Princess Wlemongar Massa-Yassah Tarnue-Gbessagee Kollie Johnson Nyenkan-Barchue ꕙꔤ محمد 陳大文',
  gender: 'M', birthdate: day('1958-01-01'), birthdateEstimated: true,
});

const encounter = (form, version, type, observations, changes) => ({
  uuid: 'encounter', voided: false, encounterDatetime: '2026-12-29T14:05:00.000+0000', patient: { uuid: 'patient' },
  form: { uuid: form, name: type, version }, location: place('Example OPD'), diagnoses: [],
  encounterProviders: [provider('Boakai Togba Sumo', '2026-12-29T14:05:00.000+0000')], obs: observations, ...changes,
});
const referral = (observations, changes) =>
  encounter(v('var.form.referral.uuid'), '1.0', 'Referral', observations, changes);
const discharge = (observations, changes) =>
  encounter(v('var.form.discharge-summary.uuid'), '1.1', 'Discharge Summary', observations, { location: place('Example Inpatient Ward'), ...changes });

const reason = v('var.concept.ciel.164359.uuid');
const required = [
  obs(national_('urgency'), coded(v('var.concept.ciel.queue-emergency.uuid'))),
  obs(national_('direction'), coded(national_('direction-up'))),
  obs(national_('receiving-facility'), 'Example County Referral Hospital'),
  obs(reason, 'Needs a review by a specialist that this facility does not have.'),
];
const feedback = [
  obs(national_('outcome'), 'FEEDBACK TEXT'),
  obs(national_('closed-date'), day('2026-12-30')),
];
const paragraph = 'Synthetic text for the layout of the page. The client came with a relative, who gave most of the history. ' +
  'It was written over two days by more than one person, and it is longer than most, so that the letter needs another page. ';

export const referrals = {
  minimal: referral(required),
  full: referral([
    ...required,
    obs(national_('contact-person'), 'Musu Zaizay-Dolo'),
    obs(national_('contact-phone'), '+231 000 000 000'),
    obs(national_('clinical-summary'), 'Example summary.\nSecond line, with <b>marks</b> & "quotes".'),
    obs(national_('treatment-given'), 'Example treatment A, one time.\nExample treatment B, one time.'),
    obs(national_('transport'), coded(national_('transport-ambulance'))),
  ]),
  /** Corrected and answered later: the server also returned the voided answer, and a second provider. */
  edited: referral([
    ...required.slice(0, 3),
    { ...obs(reason, 'OLD REASON'), voided: true },
    obs(reason, 'Corrected reason.'),
    ...feedback,
  ], {
    encounterProviders: [
      provider('Garmai Yarkpawolo', '2026-12-30T09:00:00.000+0000'),
      provider('Boakai Togba Sumo', '2026-12-29T14:05:00.000+0000'),
      { ...provider('Removed Person', '2026-12-28T09:00:00.000+0000'), voided: true },
    ],
  }),
  long: referral([
    ...required,
    obs(national_('contact-person'), 'Musu Zaizay-Dolo'),
    obs(national_('contact-phone'), '+231 000 000 000'),
    obs(national_('clinical-summary'), `${paragraph.repeat(9).trim()}\n\n${paragraph.repeat(7).trim()}\n\n${paragraph.repeat(22).trim()}`),
    obs(national_('treatment-given'), Array.from({ length: 14 }, (_, i) => `Example treatment ${i + 1}, given once on 29-Dec-2026, noted by the nurse on duty.`).join('\n')),
    obs(national_('transport'), coded(national_('transport-ambulance'))),
  ], { location: place('Example Outpatient and Emergency Department, East Wing') }),
  /** The value is hidden, and an answer whose question is hidden too. */
  hidden: referral([
    ...required.slice(0, 3),
    obs(reason, 'Hidden: sensitive'),
    obs('hidden-sensitive-value', coded('hidden-sensitive-value', 'Hidden: sensitive'), 'Hidden'),
  ]),
  unknownQuestion: referral([...required, obs('concept-of-another-form', 'KEPT ANSWER', 'Another question')]),
  notLoaded: referral(required, { diagnoses: null, encounterProviders: null, location: { uuid: 'x', display: 'Example Outpost', tags: [], parentLocation: null } }),
};

const diagnosis = (rank, display) => ({ voided: false, rank, display, diagnosis: { coded: { uuid: display, display }, nonCoded: null } });
const home = obs(ipd('discharge-type'), coded(ipd('discharge-home')));
const homePart = [
  obs(ipd('condition-at-discharge'), coded(ipd('condition-improved'))),
  obs(ipd('home-care-instructions'), 'Example instruction one, as the clinician wrote it.\nExample instruction two, as the clinician wrote it.'),
  obs(v('var.concept.ciel.followup-date.uuid'), day('2027-01-14')),
];
const results = Array.from({ length: 16 }, (_, i) => `Example test ${i + 1}: ${10 + i} units, ${20 + (i % 9)}-Dec-2026`).join('\n');

export const discharges = {
  minimal: discharge([home]),
  full: discharge([
    home, ...homePart,
    obs(ipd('procedures-performed'), 'Example procedure, 24-Dec-2026.'),
    obs(ipd('admission-results'), results),
    obs(ipd('admission-medicines'), 'Example medicine A, as ordered, STOPPED 28-Dec-2026\nExample medicine B, as ordered, Active'),
    obs(ipd('home-medicines'), 'Example medicine B, as ordered, Active\nExample medicine C, as ordered, Not started'),
  ], {
    diagnoses: [
      diagnosis(2, 'Example other diagnosis one'), diagnosis(1, 'Example main diagnosis'), diagnosis(2, 'Example other diagnosis two'),
      { ...diagnosis(2, 'REMOVED DIAGNOSIS'), voided: true },
    ],
  }),
  died: discharge([obs(ipd('discharge-type'), coded(v('var.concept.ciel.disposition-died.uuid')))]),
  versionOne: discharge([home, ...homePart], {
    form: { uuid: v('var.form.discharge-summary.v1-0.uuid'), name: 'Discharge Summary', version: '1.0' },
    diagnoses: [diagnosis(1, 'Example main diagnosis')],
  }),
  notLoaded: discharge([home], { diagnoses: undefined }),
  hiddenType: discharge([obs(ipd('discharge-type'), 'Hidden: sensitive')], {
    diagnoses: [{ voided: false, rank: 1, display: 'Hidden: sensitive', diagnosis: { coded: { uuid: 'hidden-sensitive-value', display: 'Hidden: sensitive' } } }],
  }),
};
