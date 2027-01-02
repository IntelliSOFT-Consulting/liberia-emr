/**
 * @liberiaemr/esm-liberia-patient-chart-extension
 *
 * A generic, fully configurable "Observations by Encounter" widget for the
 * LiberiaEMR O3 patient chart. All clinical content (concepts, encounter types,
 * the AMPATH form to launch) is supplied at runtime via content-package JSON
 * config — the package itself contains no programme-specific defaults.
 *
 * First consumer: TB Screening (content-liberia-national).
 * Also hosts globally loaded form-engine expression helpers (current-pregnancy
 * ANC numeric lookup for L&D Gravida/Parity prefill, the ANC contact schedule, Td pregnancy eligibility,
 * Pediatric Pfizer age, interval and duplicate checks, HPV sex, age,
 * sequence and duplicate checks, the cross-visit already-captured vaccine
 * check, the transient WHO
 * weight-for-length/height display, the MUAC completed-month check, and
 * Vitamin A supplementation age, history and return-date checks), and the
 * form-engine control that lists the results and medicines of an admission on
 * the Discharge Summary.
 * Planned consumers: Partograph obs summary, ANC summary.
 */
import { getAsyncLifecycle, defineConfigSchema } from '@openmrs/esm-framework';
import { routineConfigSchema } from './immunizations/routine-config';
import { configSchema } from './config-schema';
import { currentPregnancyAncConfigSchema } from './forms/current-pregnancy-anc-config-schema';
import { externalRecordsConfigSchema } from './external-records/external-records-config';
import { growthConfigSchema } from './growth-chart/growth-config';
import { printLettersConfigSchema } from './print-letters/print-config';
import { vitalNotificationsConfigSchema } from './vital-notifications/notification-config';
import { getCurrentPregnancyAncNumeric } from './forms/current-pregnancy-anc-obstetric-history';
import { ancContactSchedule } from './forms/anc-contact-schedule-helper';
import { admissionChartContext } from './discharge-chart/admission-chart-context';
import { registerFormEngineControl, registerFormEngineExpressionHelper } from './forms/register-form-engine-helpers';
import { calcLiberiaWhz, isMuacRequired } from './forms/who-whz';
import { loadVitaminAAdministrations } from './forms/vitamin-a-history';
import { vitaminAEditingEncounterUuid } from './forms/vitamin-a-session';
import {
  vitaminABlock,
  vitaminACurrentStrength,
  vitaminAReturnDateValue,
  siaAdministrationContext,
  vitaminARouteRejected,
  vitaminARouteValue,
  vitaminASharedReturnValue,
} from './forms/vitamin-a-supplementation';
import { alreadyCapturedVaccineGate, doseRecordedTwice } from './immunizations/already-captured-gate';
import { recordedTetanusDoses, ttAdministrationGate } from './immunizations/anc-tt-gate';
import { isBirthDateEstimated } from './immunizations/estimated-age';
import { estimatedAgeNote, estimatedBirthDate, vitaminAAgeNote } from './immunizations/estimated-age-gate';
import { hpvAdministrationGate } from './immunizations/hpv-gate';
import { hpvDoseId, hpvStatusLabel, isHpvDose } from './immunizations/hpv';
import { pediatricPfizerAdministrationGate } from './immunizations/pediatric-pfizer-gate';
import { isPediatricPfizerDose, pediatricPfizerDoseId, pediatricPfizerStatusLabel } from './immunizations/pediatric-pfizer';
import { savedVaccineCleared, vaccineRowChanged, vaccineRowOrDateChanged } from './immunizations/saved-row';
import { tdAdministrationGate } from './immunizations/td-administration-gate';
import { routineDoseNotYetDue, routineDoseOutsideWindow, routineNextDoseDate } from './immunizations/routine-dose-gate';
import { routeRequired, sameSubmissionVaccineDuplicate, vaccineNameRequired } from './immunizations/same-submission-vaccine';
import { isTdVaccine } from './immunizations/td-pregnancy';

export const importTranslation = require.context('../translations', false, /.json$/, 'lazy');

const moduleName = '@liberiaemr/esm-liberia-patient-chart-extension';

const options = {
  featureName: 'liberia-patient-chart-extension',
  moduleName,
};

export function startupApp() {
  defineConfigSchema('liberia-obs-widget', configSchema);
  defineConfigSchema('liberia-immunization-history', configSchema);
  defineConfigSchema('liberia-rbs-history', configSchema);
  defineConfigSchema(moduleName, {
    ...currentPregnancyAncConfigSchema,
    routineImmunizations: routineConfigSchema,
    externalRecords: externalRecordsConfigSchema,
    growthChart: growthConfigSchema,
    printLetters: printLettersConfigSchema,
    vitalNotifications: vitalNotificationsConfigSchema,
  });
  registerFormEngineExpressionHelper('getCurrentPregnancyAncNumeric', getCurrentPregnancyAncNumeric);
  registerFormEngineExpressionHelper('ancContactSchedule', ancContactSchedule);
  // Discharge Summary (LE-668): results and medicines of the admission.
  registerFormEngineExpressionHelper('admissionChartContext', admissionChartContext);
  registerFormEngineControl('liberia-admission-chart', () => import('./discharge-chart/admission-chart.component'));
  registerFormEngineExpressionHelper('calcLiberiaWhz', calcLiberiaWhz);
  registerFormEngineExpressionHelper('isMuacRequired', isMuacRequired);
  registerFormEngineExpressionHelper('tdAdministrationGate', tdAdministrationGate);
  registerFormEngineExpressionHelper('isTdVaccine', isTdVaccine);
  registerFormEngineExpressionHelper('sameSubmissionVaccineDuplicate', sameSubmissionVaccineDuplicate);
  registerFormEngineExpressionHelper('vaccineNameRequired', vaccineNameRequired);
  registerFormEngineExpressionHelper('routeRequired', routeRequired);
  registerFormEngineExpressionHelper('routineDoseOutsideWindow', routineDoseOutsideWindow);
  registerFormEngineExpressionHelper('routineDoseNotYetDue', routineDoseNotYetDue);
  registerFormEngineExpressionHelper('routineNextDoseDate', routineNextDoseDate);
  registerFormEngineExpressionHelper('alreadyCapturedVaccineGate', alreadyCapturedVaccineGate);
  registerFormEngineExpressionHelper('doseRecordedTwice', doseRecordedTwice);
  registerFormEngineExpressionHelper('savedVaccineCleared', savedVaccineCleared);
  registerFormEngineExpressionHelper('vaccineRowChanged', vaccineRowChanged);
  registerFormEngineExpressionHelper('vaccineRowOrDateChanged', vaccineRowOrDateChanged);
  registerFormEngineExpressionHelper('ttAdministrationGate', ttAdministrationGate);
  registerFormEngineExpressionHelper('recordedTetanusDoses', recordedTetanusDoses);
  registerFormEngineExpressionHelper('pediatricPfizerAdministrationGate', pediatricPfizerAdministrationGate);
  registerFormEngineExpressionHelper('isPediatricPfizerDose', isPediatricPfizerDose);
  registerFormEngineExpressionHelper('pediatricPfizerDoseId', pediatricPfizerDoseId);
  registerFormEngineExpressionHelper('pediatricPfizerStatusLabel', pediatricPfizerStatusLabel);
  registerFormEngineExpressionHelper('hpvAdministrationGate', hpvAdministrationGate);
  registerFormEngineExpressionHelper('isHpvDose', isHpvDose);
  registerFormEngineExpressionHelper('isBirthDateEstimated', isBirthDateEstimated);
  registerFormEngineExpressionHelper('estimatedBirthDate', estimatedBirthDate);
  registerFormEngineExpressionHelper('estimatedAgeNote', estimatedAgeNote);
  registerFormEngineExpressionHelper('vitaminAAgeNote', vitaminAAgeNote);
  registerFormEngineExpressionHelper('hpvDoseId', hpvDoseId);
  registerFormEngineExpressionHelper('hpvStatusLabel', hpvStatusLabel);
  registerFormEngineExpressionHelper('vitaminACurrentStrength', vitaminACurrentStrength);
  registerFormEngineExpressionHelper('vitaminABlock', vitaminABlock);
  registerFormEngineExpressionHelper('vitaminAReturnDateValue', vitaminAReturnDateValue);
  registerFormEngineExpressionHelper('vitaminASharedReturnValue', vitaminASharedReturnValue);
  registerFormEngineExpressionHelper('vitaminARouteValue', vitaminARouteValue);
  registerFormEngineExpressionHelper('siaAdministrationContext', siaAdministrationContext);
  registerFormEngineExpressionHelper('vitaminARouteRejected', vitaminARouteRejected);
  registerFormEngineExpressionHelper('vitaminAEditingEncounterUuid', vitaminAEditingEncounterUuid);
  registerFormEngineExpressionHelper('loadVitaminAAdministrations', loadVitaminAAdministrations);
}

/**
 * Generic obs-by-encounter widget. Renders a configurable Carbon DataTable
 * (columns = encounters, rows = configured concepts) with an "Add" button that
 * opens the configured AMPATH form in the standard patient-form-entry-workspace.
 *
 * Display mode (table / graph / switchable) is controlled
 * by runtime config — no rebuild needed to switch between them.
 */
export const liberiaObsWidget = getAsyncLifecycle(
  () => import('./liberia-obs-widget/liberia-obs-widget.component'),
  {
    featureName: 'liberia-obs-widget',
    moduleName: 'liberia-obs-widget',
  },
);

/** History of initial blood sugar, and the Add action that opens the blood sugar workspace. */
export const liberiaRbsHistory = getAsyncLifecycle(
  () => import('./liberia-obs-widget/liberia-obs-widget.component'),
  {
    featureName: 'liberia-rbs-history',
    moduleName: 'liberia-rbs-history',
  },
);

/** Unit and value for initial blood sugar. One vitals observation, CIEL 887 or CIEL 1458. */
export const liberiaRbsWorkspace = getAsyncLifecycle(() => import('./vitals/rbs-form.workspace'), {
  featureName: 'liberia-rbs-history',
  moduleName: 'liberia-rbs-history',
});

/** Immunization history through REST encounters, so module read can authorize it without Get Encounters. */
export const liberiaImmunizationHistory = getAsyncLifecycle(
  () => import('./liberia-obs-widget/liberia-obs-widget.component'),
  {
    featureName: 'liberia-immunization-history',
    moduleName: 'liberia-immunization-history',
  },
);

// External records (LE-386): another facility's history for an imported patient, read-only.
export const externalRecordsSummary = getAsyncLifecycle(
  () => import('./external-records/external-records-summary.extension'),
  options,
);

export const externalRecordsBannerTag = getAsyncLifecycle(
  () => import('./external-records/external-records-banner-tag.extension'),
  options,
);

export const externalRecordsDashboardLink = getAsyncLifecycle(
  () => import('./external-records/external-records-dashboard-link.extension'),
  options,
);

export const externalRecordsDashboard = getAsyncLifecycle(
  () => import('./external-records/external-records-dashboard.extension'),
  options,
);

/** Medication chart of an admitted client (LE-710): a page of the patient chart, and its link. */
export const medicationChartLink = getAsyncLifecycle(() => import('./medication-chart/medication-chart-link.extension'), options);
export const medicationChart = getAsyncLifecycle(() => import('./medication-chart/medication-chart.extension'), options);

/** A medicine and the recorded allergies (LE-721): in the prescription form, the order basket and Dispensing. */
export const allergyNotePatient = getAsyncLifecycle(() => import('./allergy-check/note-patient.extension'), options);
export const allergyOrderForm = getAsyncLifecycle(() => import('./allergy-check/order-form-check.extension'), options);
export const allergyBasket = getAsyncLifecycle(() => import('./allergy-check/basket-check.extension'), options);
export const allergyDispense = getAsyncLifecycle(() => import('./allergy-check/dispense-check.extension'), options);

/** Imaging requests and reports (LE-716): a page of the patient chart, and its link. */
export const imagingLink = getAsyncLifecycle(() => import('./imaging/imaging-link.extension'), options);
export const imaging = getAsyncLifecycle(() => import('./imaging/imaging.extension'), options);

/** Growth of a child under 5 on the WHO standards (LE-665), on the Vitals & Biometrics page. */
export const growthChart = getAsyncLifecycle(() => import('./growth-chart/growth-chart.extension'), options);

/** Prints a saved referral or discharge summary (LE-673), on the Visits page. */
export const printLetters = getAsyncLifecycle(() => import('./print-letters/print-letters.extension'), options);

/** Prints birth and death notifications, with their numbers and prints (LE-709), on the Visits page. */
export const vitalNotifications = getAsyncLifecycle(() => import('./vital-notifications/vital-notifications.extension'), options);

export const routineImmunizationSchedule = getAsyncLifecycle(
  () => import('./immunizations/routine-schedule.extension'),
  options,
);

// Sensitive values (ADR 0016): the control in the patient banner, and the cover over a form with hidden answers.
export const sensitiveControl = getAsyncLifecycle(() => import('./sensitive-values/sensitive-control.extension'), options);
export const sensitiveFormGate = getAsyncLifecycle(() => import('./sensitive-values/sensitive-form-gate.extension'), options);

/** No-access cards for upstream summary widgets a privilege denial would otherwise render as ErrorState. */
export const restrictedSummary = getAsyncLifecycle(() => import('./restricted-summary/restricted-summary.component'), options);
