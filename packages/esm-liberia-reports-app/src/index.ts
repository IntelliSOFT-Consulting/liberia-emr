/**
 * @liberiaemr/esm-liberia-reports-app
 *
 * CUSTOM BUILD (IMPLEMENTATION.md section 3). Runs the MOH indicator reports (LE-335): choose a
 * report, a month or quarter and a location; run it; follow its status; read the figures by
 * disaggregation; export CSV or Excel. The same bundle serves a facility, which reports on
 * itself, and central, which reports on any county, district or facility, or the nation.
 *
 * It also holds the open referrals list (LE-667), a home dashboard for the clinical roles that read
 * referrals, the overdue antenatal contacts list (LE-671) for those who read antenatal records, the open imaging
 * requests (LE-716) for those who do the examinations, the critical laboratory results (LE-720) that wait for a user, and the end of day takings (LE-34) for those who take payments.
 * These are not MOH reports: they read the live records through modules/liberiaemr.
 *
 * Why not @openmrs/esm-reports-app: docs/adr/0010-indicator-reporting-mamba-etl.md, decision 8.
 */
import { defineConfigSchema, getAsyncLifecycle, getSyncLifecycle } from '@openmrs/esm-framework';
import { configSchema } from './config-schema';
import { createHomeDashboardLink } from './home-dashboard/home-dashboard-link.component';
import {
  ANTENATAL_PRIVILEGE,
  EXPORT_PRIVILEGE,
  IMAGING_DASHBOARD,
  IMAGING_PRIVILEGE,
  OPEN_REFERRALS_DASHBOARD,
  OVERDUE_ANTENATAL_DASHBOARD,
  REFERRAL_PRIVILEGE,
  REPORTS_DASHBOARD,
  TAKINGS_DASHBOARD,
  TAKINGS_PRIVILEGES,
} from './privileges';

const moduleName = '@liberiaemr/esm-liberia-reports-app';

const options = { featureName: 'liberia-indicator-reports', moduleName };

export const importTranslation = require.context('../translations', false, /.json$/, 'lazy');

export function startupApp() {
  defineConfigSchema(moduleName, configSchema);
}

export const root = getAsyncLifecycle(() => import('./reports/report-runner.component'), options);

export const reportsAppMenuItem = getAsyncLifecycle(
  () => import('./reports/reports-app-menu-item.component'),
  options,
);

// The National Reporting Officer's home page (/home/indicator-reports), the same page as
// /indicator-reports; config-national.json names it in esm-home-app's defaultDashboardPerRole.
export const reportsDashboardLink = getSyncLifecycle(
  // t('indicatorReports', 'Indicator reports')
  createHomeDashboardLink({
    name: REPORTS_DASHBOARD,
    titleKey: 'indicatorReports',
    title: 'Indicator reports',
    privilege: EXPORT_PRIVILEGE,
  }),
  options,
);

export const openReferrals = getAsyncLifecycle(() => import('./open-referrals/open-referrals.component'), options);

export const openReferralsDashboardLink = getSyncLifecycle(
  // t('openReferrals', 'Open referrals')
  createHomeDashboardLink({
    name: OPEN_REFERRALS_DASHBOARD,
    titleKey: 'openReferrals',
    title: 'Open referrals',
    privilege: REFERRAL_PRIVILEGE,
  }),
  options,
);

export const overdueAntenatal = getAsyncLifecycle(
  () => import('./overdue-antenatal/overdue-antenatal.component'),
  options,
);

export const overdueAntenatalDashboardLink = getSyncLifecycle(
  // t('overdueAntenatal', 'Overdue antenatal contacts')
  createHomeDashboardLink({
    name: OVERDUE_ANTENATAL_DASHBOARD,
    titleKey: 'overdueAntenatal',
    title: 'Overdue antenatal contacts',
    privilege: ANTENATAL_PRIVILEGE,
  }),
  options,
);

export const openImaging = getAsyncLifecycle(() => import('./open-imaging/open-imaging.component'), options);

export const openImagingDashboardLink = getSyncLifecycle(
  // t('openImaging', 'Imaging requests')
  createHomeDashboardLink({
    name: IMAGING_DASHBOARD,
    titleKey: 'openImaging',
    title: 'Imaging requests',
    privilege: IMAGING_PRIVILEGE,
  }),
  options,
);

export const criticalResults = getAsyncLifecycle(() => import('./critical-results/critical-results.component'), options);

export const criticalResultsDashboardLink = getAsyncLifecycle(
  () => import('./critical-results/critical-results-link.component'),
  options,
);

export const takings = getAsyncLifecycle(() => import('./takings/takings.component'), options);

export const cancelPaymentModal = getAsyncLifecycle(() => import('./takings/cancel-payment.modal'), options);

export const takingsDashboardLink = getSyncLifecycle(
  // t('endOfDayTakings', 'End of day takings')
  createHomeDashboardLink({
    name: TAKINGS_DASHBOARD,
    titleKey: 'endOfDayTakings',
    title: 'End of day takings',
    privilege: TAKINGS_PRIVILEGES,
  }),
  options,
);
