/** Prints the HTML of synthetic birth and death notifications, with the forms and the layout that we ship. */
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { createElement } from 'react';
import { renderToStaticMarkup } from 'react-dom/server';

const { buildSheet, chartFields } = await import('./notification.ts');
const { default: PrintedNotification } = await import('./notification.component.tsx');

const packages = fileURLToPath(new URL('../../../../content-packages/', import.meta.url));
const read = (path) => readFileSync(`${packages}${path}`, 'utf8');
const layers = ['content-common', 'content-liberia-national', 'content-liberia-mch', 'content-liberia-opd-ipd'];
const variables = {};
for (const layer of layers) {
  for (const line of read(`${layer}/configuration/variables.properties`).split('\n')) {
    const [, key, value] = /^(var\.[^=\s]+)\s*=\s*(\S+)/.exec(line) ?? [];
    if (key) variables[key] = value;
  }
}
const v = (key) => {
  if (!variables[key]) throw new Error(`No variable ${key}`);
  return variables[key];
};
const c = (name) => v(`var.concept.${name}.uuid`);
const json = (path) => JSON.parse(read(path).replace(/\$\{(var\.[^}]+)\}/g, (_, key) => v(key)));
const app = '@liberiaemr/esm-liberia-patient-chart-extension';
const mch = 'content-liberia-mch/configuration';
const opd = 'content-liberia-opd-ipd/configuration';
const config = {
  ...json(`${mch}/frontend_configuration/config-mch.json`)[app].vitalNotifications,
  ...json(`${opd}/frontend_configuration/config-opd.json`)[app].vitalNotifications,
};
for (const template of [config.birth, config.death]) {
  for (const section of template.sections) {
    section.hideWhenBlank ??= false;
    for (const line of section.lines) Object.assign(line, { from: line.from ?? [], writeIn: line.writeIn ?? false });
  }
}
const forms = {
  delivery: json(`${mch}/backend_configuration/ampathforms/third_stage_of_labor_and_delivery-mch.json`),
  late: json(`${mch}/backend_configuration/ampathforms/birth_record-mch.json`),
  death: json(`${opd}/backend_configuration/ampathforms/death_notification_form.json`),
};
/** Third Stage 1.3: the same form without the questions of 1.4. */
const added = ['birth_date', 'head_circumference', 'congenital_abnormality', 'congenital_abnormality_details', 'baby_name'];
forms.before = structuredClone(forms.delivery);
forms.before.version = '1.3';
forms.before.pages = forms.before.pages.filter((page) => page.label !== 'Birth notification');
for (const question of forms.before.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)) {
  if (question.questions) question.questions = question.questions.filter((one) => !added.includes(one.id));
}
const all = (questions = []) => questions.flatMap((question) => [question, ...all(question.questions)]);
const questionsOf = (form) => all(form.pages.flatMap((page) => page.sections).flatMap((section) => section.questions));

let next = 0;
/** Answers by the id of the question. A coded answer comes back with the name in the dictionary, not the label. */
const answers = (form, values) => Object.entries(values).map(([id, value]) => {
  const concept = questionsOf(form).find((one) => one.id === id).questionOptions.concept;
  const isCoded = /^[0-9a-f-]{36}$|^\d+A+$/i.test(value);
  return { uuid: `obs-${next++}`, voided: false, concept: { uuid: concept, display: 'Question' }, value: isCoded ? { uuid: value, display: 'Dictionary name' } : value };
});
const day = (date) => `${date}T00:00:00.000+0000`;
const time = (value) => `1970-01-01T${value}:00.000+0000`;
const baby = (form, uuid, values) => ({ uuid, voided: false, concept: { uuid: c('mch.baby-delivered') }, value: null, groupMembers: answers(form, values) });
const facility = {
  uuid: 'facility', display: 'Example Health Center', tags: [{ uuid: v('var.locationtag.health-facility.uuid') }],
  stateProvince: 'Example County', countyDistrict: null, cityVillage: 'Example District', parentLocation: null,
};
const encounter = (form, type, obs, changes) => ({
  uuid: 'encounter', voided: false, encounterDatetime: '2026-12-30T00:20:00.000+0000', patient: { uuid: 'patient' },
  encounterType: { uuid: v(`var.encountertype.${type}.uuid`) }, visit: { uuid: 'visit' },
  form: { uuid: 'form', name: form.name, version: form.version },
  location: { uuid: 'ward', display: 'Example Maternity', tags: [], parentLocation: facility },
  encounterProviders: [{ voided: false, provider: { person: { display: 'Boakai Togba Sumo' } } }], obs, ...changes,
});
const patient = (changes) => ({
  uuid: 'patient',
  identifiers: [
    { identifier: '1234567890', preferred: false, voided: false, identifierType: { uuid: v('var.identifiertype.national-id.uuid'), display: 'National ID' } },
    { identifier: 'LBR-0001234', preferred: true, voided: false, identifierType: { uuid: 'moh', display: 'MOH Health Record Number' } },
  ],
  person: {
    display: 'Korto Flomo Kpannah', gender: 'F', birthdate: day('1994-03-12'), birthdateEstimated: true, dead: false, deathDate: null,
    preferredAddress: { address1: 'House 4', address2: null, cityVillage: 'Example District', countyDistrict: null, stateProvince: 'Example County' },
    attributes: [{ voided: false, value: '+231 000 000 000', attributeType: { uuid: v('var.personattributetypes.telephone-number.uuid') } }],
    ...changes,
  },
});
const two = (value) => String(value).padStart(2, '0');
const date = (value) => `${two(value.getDate())}-${two(value.getMonth() + 1)}-${value.getFullYear()}`;
const format = { date, dateTime: date, age: (birth, on) => `${Math.floor((Date.parse(on) - Date.parse(birth)) / (365.25 * 86_400_000))} yrs` };
const words = {
  estimated: 'estimated', dateOfRecord: 'date of the record', single: 'Single', babyOf: (order, of) => `Baby ${order} of ${of}`,
  sexes: { F: 'Female', M: 'Male' },
};
const t = (key, text, values = {}) => text.replace(/{{(\w+)}}/g, (_, name) => values[name]);

function html(kind, form, saved, { record = {}, person = {}, number = 'BN-AAAAA-BBBBB-CCCCC-D', reprint = null, change = (one) => one, ...more } = {}) {
  const sheet = buildSheet({
    record: { kind, encounter: 'encounter', record: 'baby-1', date: saved.encounterDatetime, order: 1, of: 1, valid: true, number: null, prints: [], ...record },
    encounter: saved, patient: patient(person), schema: form, delivery: '', config, words, format, hidesCause: false, severalDeaths: false,
    template: change(structuredClone(kind === 'BIRTH' ? config.birth : config.death)),
    facilityTag: v('var.locationtag.health-facility.uuid'), ...more,
  });
  return renderToStaticMarkup(createElement(PrintedNotification, {
    sheet, number, reprint, printedBy: 'Garmai Yarkpawolo', printedAt: '31-12-2026, 08:15', canNumberPages: true, t,
  }));
}

const first = {
  birth_outcome: c('ciel.liveborn'), birth_date: day('2026-12-29'), time_at_which_baby_delivered: time('23:50'), sex: c('ciel.1535'),
  birth_weight: 2.4, length: 47, total_apgar_score: 9, head_circumference: 33.5, baby_name: 'Musu',
};
const second = { ...first, birth_date: day('2026-12-30'), time_at_which_baby_delivered: time('00:05'), sex: c('ciel.1534'), birth_weight: 2.1, baby_name: 'SECOND NAME' };
const twins = (form, ...more) => encounter(form, 'labor-delivery', [baby(form, 'baby-1', first), baby(form, 'baby-2', second), ...more]);
const family = answers(forms.delivery, { father_name: 'Saye Kpannah', birth_attendant: c('mch.birth-attendant-midwife'), gestational_age_at_birth: 36 });
const { birth_date: _date, head_circumference: _head, baby_name: _name, ...old } = first;
const print = {
  uuid: 'print', voided: false, concept: { uuid: c('national.notification-print') }, value: null,
  groupMembers: [{ uuid: 'n', voided: false, concept: { uuid: c('national.notification-source') }, value: 'SOURCE OF A PRINT' }],
};
const hiddenAnswer = { uuid: 'hidden', voided: false, concept: { uuid: 'hidden-sensitive-value', display: 'Hidden' }, value: { uuid: 'hidden-sensitive-value', display: 'Hidden: sensitive' } };
const death = (values, changes) => encounter(forms.death, 'death-notification', answers(forms.death, values), changes);
const dead = { dead: true, deathDate: day('2026-12-29'), causeOfDeath: { uuid: 'x', display: 'Example cause in the chart' } };
const causes = {
  date_of_death: day('2026-12-29'), time_of_death: time('14:30'), place_of_death: c('ciel.health-facility'),
  cause_a: 'Example condition A', interval_a: '2 hours', cause_b: 'Example condition B <script>alert(1)</script>', interval_b: '3 days',
  other_conditions: 'Example other condition', manner_of_death: c('death.manner-disease'), certifier_name: 'Example Certifier',
};

process.stdout.write(JSON.stringify({
  first: html('BIRTH', forms.delivery, twins(forms.delivery, ...family, print), { record: { of: 2 }, delivery: 'Cesarean section' }),
  second: html('BIRTH', forms.delivery, twins(forms.delivery, ...family), { record: { record: 'baby-2', order: 2, of: 2 }, number: 'BN-EEEEE-FFFFF-GGGGG-H' }),
  versionBefore: html('BIRTH', forms.before, encounter(forms.before, 'labor-delivery', [baby(forms.before, 'baby-1', old)]), { delivery: null }),
  late: html('BIRTH', forms.late, encounter(forms.late, 'birth-record', [
    baby(forms.late, 'baby-1', { birth_outcome: c('ciel.liveborn'), birth_date: day('2026-12-20'), sex: c('ciel.1534') }),
    ...answers(forms.late, { place_of_birth: c('national.place-of-delivery-home'), place_of_birth_details: 'Example Town, Example County' }),
  ])),
  hidden: html('BIRTH', forms.delivery, encounter(forms.delivery, 'labor-delivery', [
    { ...baby(forms.delivery, 'baby-1', { birth_outcome: c('ciel.liveborn') }), groupMembers: [hiddenAnswer] },
  ])),
  reprint: html('BIRTH', forms.delivery, twins(forms.delivery), { record: { of: 2 }, reprint: { count: 2, reason: 'The paper was lost' } }),
  official: html('BIRTH', forms.delivery, twins(forms.delivery), {
    record: { of: 2 },
    change: (template) => ({
      ...template, isOfficial: true, title: 'Changed <b>title</b>', heading: ['Changed heading'], signatures: [],
      sections: [{ label: 'One section', hideWhenBlank: false, lines: [{ label: 'Weight', from: ['birth_weight'], writeIn: false }, { label: 'Typed by hand', from: [], writeIn: true }] }],
    }),
  }),
  death: html('DEATH', forms.death, death(causes), { person: dead, number: 'DN-AAAAA-BBBBB-CCCCC-D' }),
  deathOtherDate: html('DEATH', forms.death, death({ ...causes, date_of_death: day('2026-12-28') }), { person: dead }),
  deathNotMarked: html('DEATH', forms.death, death({ date_of_death: day('2026-12-29') }, { location: { uuid: 'x', display: 'Example Outpost', tags: [], parentLocation: null } })),
  deathTwice: html('DEATH', forms.death, death(causes), { person: dead, severalDeaths: true }),
  changed: (() => {
    try { return html('BIRTH', forms.delivery, twins(forms.delivery)); } catch (error) { return error.message; }
  })(),
  deathHiddenCause: html('DEATH', forms.death, death(causes), { person: dead, hidesCause: true }),
  shipped: {
    chartFields,
    official: [config.birth.isOfficial, config.death.isOfficial],
    birthForms: [forms.delivery, forms.late].map((form) => questionsOf(form).map((one) => one.id)),
    deathForm: questionsOf(forms.death).map((one) => one.id),
    birthFrom: config.birth.sections.flatMap((section) => section.lines).flatMap((line) => line.from),
    deathFrom: config.death.sections.flatMap((section) => section.lines).flatMap((line) => line.from),
    emptyLines: [config.birth, config.death].flatMap((one) => one.sections).flatMap((one) => one.lines).filter((one) => !one.from.length && !one.writeIn).length,
    dateOfDeathQuestion: config.dateOfDeathQuestion,
  },
}));
