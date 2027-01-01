import { lastUser } from '../fresh-page/fresh-page';

/**
 * After signing in, a user goes to the page they asked for, or to the start page.
 *
 * The page asked for travels in the history entry of the login page, as `referrer`. Next to it stands whose it is:
 * the uuid of the user who had it open, or VISITOR when somebody opened a link or a bookmark before signing in.
 * It is used for that user only. Each tab has its own history, so tabs do not mix, and the entry keeps it when the
 * page is loaded again.
 */
export interface ReturnState {
  referrer?: string;
  owner?: string;
}

const VISITOR = 'visitor';
const NOBODY = 'nobody';

/** The user who logged out last, in any tab. That user starts at the start page. */
const LOGGED_OUT_KEY = 'liberiaemr.loggedOutUser';

export function rememberLogout(userUuid: string | undefined) {
  if (userUuid) {
    localStorage.setItem(LOGGED_OUT_KEY, userUuid);
  }
}

export function forgetLogout() {
  localStorage.removeItem(LOGGED_OUT_KEY);
}

const spaBase = () => window.getOpenmrsSpaBase().replace(/\/$/, '');

/** A page of this app as the part of its address after /openmrs/spa, or undefined for anything else. */
export function pageOfApp(address: string | null | undefined): string | undefined {
  if (!address) {
    return undefined;
  }
  let url: URL;
  try {
    // Resolves dots and backslashes as the browser would.
    url = new URL(address, window.location.origin);
  } catch {
    return undefined;
  }
  if (url.origin !== window.location.origin || !url.pathname.startsWith(`${spaBase()}/`)) {
    return undefined;
  }
  const page = url.pathname.slice(spaBase().length);
  // Pages of signing in and out are no destination, and the root leads to the start page anyway.
  return /^\/(?:$|(?:login|logout|change-password|two-factor-auth)(?:\/|$))/.test(page) ? undefined : page + url.search + url.hash;
}

/** Whether this document was opened at the page, by a link, a bookmark or typing, and not from inside the app. */
function wasOpenedAt(referrer: string) {
  const opened = performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming | undefined;
  if (opened?.type !== 'navigate') {
    return false;
  }
  const page = pageOfApp(opened.name)?.replace(/[?#].*$/, '').replace(/\/$/, '');
  // The app may have opened the first view of the page before it asked for a sign-in.
  return page !== undefined && (referrer === page || referrer.startsWith(`${page}/`));
}

/** Whose page this is, asked as soon as the login page shows. */
export function ownerOf(referrer: string): string {
  const user = lastUser();
  if (user) {
    return localStorage.getItem(LOGGED_OUT_KEY) === user ? NOBODY : user;
  }
  return wasOpenedAt(referrer) ? VISITOR : NOBODY;
}

/** The page to open for this user, as the part of its address after /openmrs/spa. */
export function returnPage(state: ReturnState | null | undefined, userUuid: string | undefined): string | undefined {
  if (!state?.referrer || !userUuid || (state.owner !== VISITOR && state.owner !== userUuid)) {
    return undefined;
  }
  return pageOfApp(spaBase() + (state.referrer.startsWith('/') ? '' : '/') + state.referrer);
}
