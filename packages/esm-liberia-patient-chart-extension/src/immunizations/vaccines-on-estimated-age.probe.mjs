import { getGlobalStore } from '@openmrs/esm-framework';
import { coded, concept, day, openForm, raw, savedVisit } from './immunization-form-engine.mjs';

const { evaluateExpression } = await import('@openmrs/esm-form-engine-lib/dist/utils/expression-runner.js');

const VACCINE = {
  bcg: concept('national.bcg'), opv0: concept('national.opv0-1-dose'), opv1: concept('national.opv1'), ipv: concept('national.ipv'),
  pfizer1: concept('national.pediatric-pfizer-covid-19-dose-1'), pfizer2: concept('national.pediatric-pfizer-covid-19-dose-2'),
};
const STRENGTH = { blue: concept('national.vit-a-blue-100-000iu'), red: concept('national.vit-a-red-200-000iu') };
const route = concept('national.intradermal');
const config = globalThis.__esmConfig.routineImmunizations;
const shippedSetting = config.vaccinesOnEstimatedAge;
const questions = raw.pages.flatMap((page) => page.sections).flatMap((section) => section.questions)
  .flatMap((item) => [item, ...(item.questions ?? [])]);
const isOffered = (id, answer, patient, values) => {
  const question = questions.find((item) => item.id === id);
  const hide = question.questionOptions.answers.find((item) => item.concept === answer).hide?.hideWhenExpression;
  return !hide || !evaluateExpression(hide, { value: question, type: 'field' }, [], values, { patient, mode: 'enter' });
};

const TODAY = day(2026, 12, 28, 9, 30);
/** As the chart gives it: a year and month, or only the year from the age of 6. `stored` is the date in registration. */
const estimated = (stored) => {
  const age = 2026 - Number(stored.slice(0, 4)) - (stored.slice(5) > '12-28' ? 1 : 0);
  return { birthDate: stored.slice(0, age < 6 ? 7 : 4), storedBirthDate: `${stored}T00:00:00.000+0000`, age, gender: 'female', sex: 'F' };
};
const exact = (date) => ({ ...estimated(date), birthDate: date, storedBirthDate: undefined });
const given = (vaccine, date) => savedVisit(`visit-${date}`, date, [{ vaccine: VACCINE[vaccine], route }]);

async function open(patient, { visitDate, ...options }) {
  const form = await openForm({ patient, opened: TODAY, ...options });
  if (!options.editing) {
    await form.enter('parent_caregiver', 'Test caregiver');
    await form.enter('caregiver_phone_number', '0770000000');
  }
  if (visitDate) await form.enter('tdEncounterDate', visitDate);
  return form;
}

async function vaccine(name, patient, { returnDate = day(2099, 1, 5), then, ...options } = {}) {
  const form = await open(patient, options);
  if (!options.editing) {
    await form.enter('vaccine_name', VACCINE[name]);
    await form.enter('route', route);
    if (returnDate) await form.enter('return_date', returnDate);
  }
  await then?.(form);
  const { saved, errors, warnings, encounter } = form.save();
  return {
    saved, errors, warning: warnings.vaccine_name ?? '', note: form.values.age_note || '',
    offered: isOffered('vaccine_name', VACCINE[name], patient, form.values),
    isNoteSent: JSON.stringify(encounter.obs).includes('estimated'),
  };
}

async function vitaminA(patient, strength, { dateGiven = TODAY, ...options } = {}) {
  const form = await open(patient, options);
  const offered = Object.keys(STRENGTH).filter((name) => isOffered('supp_activities', STRENGTH[name], patient, form.values));
  const note = form.values.vitamin_a_age_note || '';
  await form.enter('supp_activities', STRENGTH[strength]);
  await form.enter('vitamin_a_date_received', dateGiven);
  const { saved, errors, encounter } = form.save();
  const next = form.values.return_date;
  return {
    offered, note, saved, error: errors.supp_activities ?? '', returnDate: next ? [next.getFullYear(), next.getMonth() + 1, next.getDate()].join('-') : '',
    isNoteSent: JSON.stringify(encounter.obs).includes('estimated'),
  };
}

/** A saved visit with Vitamin A Blue only, reopened to correct the caregiver. */
async function vitaminAEdited(patient) {
  const path = (id) => ({ formFieldPath: `rfe-forms-${id}` });
  const visit = savedVisit('visit-blue', '2026-12-10', []);
  visit.obs.push(
    { ...coded('strength', concept('national.supplementary-immunization-activities'), STRENGTH.blue), ...path('supp_activities') },
    { ...coded('context', concept('national.immunization-administration-context'), concept('national.supplementary-immunization-activity')), ...path('administration_context') },
    { uuid: 'received', concept: { uuid: concept('national.date-received') }, value: '2026-12-10T00:00:00.000+0000', ...path('vitamin_a_date_received') },
    {
      uuid: 'group', concept: { uuid: concept('national.vaccine-administration') }, ...path('vaccine_administration'),
      groupMembers: [
        { ...coded('route', concept('national.route'), concept('ciel.oral')), ...path('route') },
        { uuid: 'return', concept: { uuid: concept('national.return-date-for-the-next-vaccination') }, value: '2027-01-20T00:00:00.000+0000', ...path('return_date') },
      ],
    },
  );
  const form = await open(patient, { history: [visit], editing: visit });
  await form.enter('parent_caregiver', 'Corrected caregiver');
  const { saved, errors, encounter } = form.save();
  const sent = JSON.stringify(encounter.obs);
  return { saved, error: errors.supp_activities ?? '', note: form.values.vitamin_a_age_note || '', isAnythingVoided: sent.includes('"voided":true') };
}

const edit = (date) => ({ history: [given('bcg', date)], editing: given('bcg', date) });
const onEstimate = async () => ({
  // 11 months on 29 December, the day after the visit.
  bcgLastDay: await vaccine('bcg', estimated('2026-01-29')),
  bcgFirstDayOver: await vaccine('bcg', estimated('2026-01-28')),
  bcgDaysOver: await vaccine('bcg', estimated('2026-01-25')),
  bcgBabyToday: await vaccine('bcg', estimated('2026-12-28')),
  // The age is the age on the visit date.
  bcgEarlierVisit: await vaccine('bcg', estimated('2026-01-25'), { visitDate: day(2026, 12, 24) }),
  bcgBeforeBirth: await vaccine('bcg', estimated('2026-10-20'), { visitDate: day(2026, 10, 1) }),
  bcgTwice: await vaccine('bcg', estimated('2026-10-20'), { history: [given('bcg', '2026-11-02')] }),
  bcgNotRead: await vaccine('bcg', { ...estimated('2026-10-20'), storedBirthDate: undefined }),
  // A saved visit, opened again when the child is older than the limit.
  bcgEdited: await vaccine('bcg', estimated('2026-01-20'), edit('2026-12-10')),
  bcgEditedDate: await vaccine('bcg', estimated('2026-01-20'), { ...edit('2026-12-10'), then: (form) => form.enter('tdEncounterDate', day(2026, 12, 22)) }),
  opv0: await vaccine('opv0', estimated('2026-12-27')),
  pfizer1Fifth: await vaccine('pfizer1', estimated('2021-12-28')),
  pfizer1Young: await vaccine('pfizer1', estimated('2021-12-29')),
  pfizer1LastDay: await vaccine('pfizer1', estimated('2014-12-29')),
  pfizer1Twelfth: await vaccine('pfizer1', estimated('2014-12-28')),
  pfizer1EarlierVisit: await vaccine('pfizer1', estimated('2014-12-20'), { visitDate: day(2026, 12, 10) }),
  pfizer1NotRead: await vaccine('pfizer1', { ...estimated('2018-08-28'), storedBirthDate: undefined }),
  pfizer2: await vaccine('pfizer2', estimated('2014-12-01'), { history: [given('pfizer1', '2026-11-20')] }),
  pfizer2TooSoon: await vaccine('pfizer2', estimated('2018-08-28'), { history: [given('pfizer1', '2026-12-10')] }),
  // OPV1 is due at 42 days, OPV2 at 70 days and 28 days after OPV1.
  opv1Early: await vaccine('opv1', estimated('2026-11-17'), { returnDate: null }),
  opv1OnTime: await vaccine('opv1', estimated('2026-11-16')),
  ipv: await vaccine('ipv', estimated('2026-11-17')),
  blueTooYoung: await vitaminA(estimated('2026-06-29'), 'blue'),
  blueFirstDay: await vitaminA(estimated('2026-06-28'), 'blue'),
  blueLastDay: await vitaminA(estimated('2025-12-29'), 'blue'),
  blueNowRed: await vitaminA(estimated('2025-12-28'), 'blue'),
  redFirstDay: await vitaminA(estimated('2025-12-28'), 'red'),
  redLastDay: await vitaminA(estimated('2021-12-29'), 'red'),
  redFifth: await vitaminA(estimated('2021-12-28'), 'red'),
  blueEarlierVisit: await vitaminA(estimated('2025-12-20'), 'blue', { visitDate: day(2026, 12, 15), dateGiven: day(2026, 12, 15) }),
  vitaminAEdited: await vitaminAEdited(estimated('2026-01-20')),
  vitaminANotRead: await vitaminA({ ...estimated('2026-02-10'), storedBirthDate: undefined }, 'blue'),
});
const onExact = async () => ({
  bcgLastDay: await vaccine('bcg', exact('2026-01-29')),
  bcgFirstDayOver: await vaccine('bcg', exact('2026-01-28')),
  // The estimate was corrected to an exact date after the visit: he was 18 months old.
  bcgCorrected: await vaccine('bcg', exact('2025-06-10'), edit('2026-12-10')),
  opv0: await vaccine('opv0', exact('2026-12-21')),
  opv0Day8: await vaccine('opv0', exact('2026-12-20')),
  pfizer1LastDay: await vaccine('pfizer1', exact('2014-12-29')),
  pfizer1Young: await vaccine('pfizer1', exact('2021-12-29')),
  pfizer1Twelfth: await vaccine('pfizer1', exact('2014-12-28')),
  opv1Early: await vaccine('opv1', exact('2026-11-17'), { returnDate: null }),
  blueLastDay: await vitaminA(exact('2025-12-29'), 'blue'),
  blueNowRed: await vitaminA(exact('2025-12-28'), 'blue'),
  redFifth: await vitaminA(exact('2021-12-28'), 'red'),
});

const out = { shippedSetting };
config.vaccinesOnEstimatedAge = false;
out.off = await onEstimate();
out.exactOff = await onExact();
config.vaccinesOnEstimatedAge = true;
out.on = await onEstimate();
out.exactOn = await onExact();

// Form 1.18 with this extension: it does not pass the last argument, so nothing changes for it.
const { expressionHelpers } = getGlobalStore('forms-engine-store', {}).getState();
const gate = expressionHelpers.pediatricPfizerAdministrationGate;
expressionHelpers.pediatricPfizerAdministrationGate = (...args) => gate(...args.slice(0, 7));
out.olderForm = { pfizer1: await vaccine('pfizer1', estimated('2018-08-28')) };

// This form with the extension of LE-681, which has none of the new helpers.
for (const name of ['estimatedBirthDate', 'estimatedAgeNote', 'vitaminAAgeNote']) delete expressionHelpers[name];
out.olderExtension = {
  bcg: await vaccine('bcg', estimated('2026-10-20')),
  opv0: await vaccine('opv0', estimated('2026-12-27')),
  pfizer1: await vaccine('pfizer1', estimated('2018-08-28')),
  opv1: await vaccine('opv1', estimated('2026-11-17'), { returnDate: null }),
  blue: await vitaminA(estimated('2026-02-10'), 'blue'),
  exact: await vaccine('bcg', exact('2026-10-20')),
};

process.stdout.write(JSON.stringify(out));
