import routes from './routes.json';

/**
 * The privilege that opens the indicator reports: the menu entry and the page.
 *
 * routes.json is the one place it is written. The app shell reads it there to decide whether to
 * mount the menu entry, and cannot read the frontend config, so the components read it from the
 * same file rather than from a config key that could drift from it. The reports module enforces
 * the same privilege on the server, where it is a constant too.
 */
export const EXPORT_PRIVILEGE: string = routes.extensions.find(
  (extension) => extension.name === 'indicator-reports-app-menu-item',
).privileges[0];

/**
 * The home page dashboard's name (/home/indicator-reports), from its link in routes.json. The
 * National Reporting Officer lands on it: config-national.json maps the role to it in
 * esm-home-app's defaultDashboardPerRole.
 */
export const REPORTS_DASHBOARD: string = (
  routes.extensions.find((extension) => extension.name === 'indicator-reports-dashboard-link') as {
    meta: { name: string };
  }
).meta.name;

/**
 * Open referrals (LE-667). The link and the dashboard name the read privilege of the module that owns the
 * Referral form, General Consultation. A test in modules/liberiaemr fails if the form moves to another
 * module and routes.json does not. The server decides again for every request.
 */
const openReferralsLink = routes.extensions.find(
  (extension) => extension.name === 'open-referrals-dashboard-link',
) as { privileges: Array<string>; meta: { name: string } };

export const REFERRAL_PRIVILEGE: string = openReferralsLink.privileges[0];

export const OPEN_REFERRALS_DASHBOARD: string = openReferralsLink.meta.name;

/**
 * Overdue antenatal contacts (LE-671). As above: the read privilege of the module that owns the antenatal
 * forms, checked by a test in modules/liberiaemr.
 */
const overdueAntenatalLink = routes.extensions.find(
  (extension) => extension.name === 'overdue-antenatal-dashboard-link',
) as { privileges: Array<string>; meta: { name: string } };

export const ANTENATAL_PRIVILEGE: string = overdueAntenatalLink.privileges[0];

export const OVERDUE_ANTENATAL_DASHBOARD: string = overdueAntenatalLink.meta.name;

/** Critical laboratory results (LE-720). The link is there only while the server says that the alerts are on. */
export const CRITICAL_RESULTS_DASHBOARD: string = (
  routes.extensions.find((extension) => extension.name === 'critical-results-dashboard-link') as { meta: { name: string } }
).meta.name;

/** Imaging requests (LE-716): for whoever does the examinations and reports them. */
const openImagingLink = routes.extensions.find(
  (extension) => extension.name === 'open-imaging-dashboard-link',
) as { privileges: Array<string>; meta: { name: string } };

export const IMAGING_PRIVILEGE: string = openImagingLink.privileges[0];

export const IMAGING_DASHBOARD: string = openImagingLink.meta.name;

/**
 * End of day takings (LE-34). A cashier reads their own takings and a holder of the second privilege those of
 * every cashier, so either one shows the link. routes.json asks for all of a list of privileges, so there it is an
 * expression. The server decides what each user reads (TakingsStore in modules/liberiaemr).
 */
export const TAKINGS_PRIVILEGES = ['Manage Cashier Bills', 'View All Cashier Takings'];

export const TAKINGS_DASHBOARD: string = (
  routes.extensions.find((extension) => extension.name === 'takings-dashboard-link') as { meta: { name: string } }
).meta.name;
