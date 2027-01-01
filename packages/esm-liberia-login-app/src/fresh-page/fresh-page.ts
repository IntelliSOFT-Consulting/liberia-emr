import { interpolateUrl, openmrsFetch, restBaseUrl, type Session } from '@openmrs/esm-framework';

/**
 * Signing out changes the route but keeps the document. These helpers load the page again after
 * the user of the document has left, so the app starts fresh.
 *
 * The user is remembered in memory only, by a sign-in and by the top navigation, which the login
 * page does not show. A page that was just loaded at the login address therefore remembers nobody
 * and never loads itself again.
 */
let documentUser: string | undefined;

/** The same for the tab. It outlives loading the page again, until the login page has taken note of it. */
const TAB_USER_KEY = 'liberiaemr.tabUser';

export function rememberDocumentUser(userUuid: string | undefined) {
  documentUser = userUuid;
  if (userUuid) {
    sessionStorage.setItem(TAB_USER_KEY, userUuid);
  }
}

/** The last user of this page or tab, as far as the login page has not yet taken note. */
export function lastUser(): string | undefined {
  return documentUser ?? sessionStorage.getItem(TAB_USER_KEY) ?? undefined;
}

export function forgetTabUser() {
  sessionStorage.removeItem(TAB_USER_KEY);
}

/** True when somebody other than this user has used the app since the page was loaded. */
export function wasUsedByAnother(userUuid: string | undefined) {
  return documentUser !== undefined && documentUser !== userUuid;
}

/** Another user signed in from another tab. The page that is open here is not theirs, so they get the start page. */
export function openStartPage() {
  window.location.replace(interpolateUrl('${openmrsSpaBase}/home'));
}

/**
 * Asks the server who is signed in, and loads the page again if that is no longer the user of this
 * document. The address, its query and the history state stay the same, except when another user has signed in.
 *
 * Nothing happens without a clear answer: with the server out of reach, loading the page again
 * would leave the user with a browser error page.
 */
export async function reloadIfUserLeft(canReload: () => boolean = () => true) {
  if (documentUser === undefined) {
    return;
  }
  let session: Session | null;
  try {
    session = (await openmrsFetch<Session>(`${restBaseUrl}/session`)).data;
  } catch (error) {
    console.warn('Could not check the session, so the page is not loaded again:', error);
    return;
  }
  if (typeof session?.authenticated !== 'boolean') {
    return;
  }
  if (!wasUsedByAnother(session.authenticated ? session.user?.uuid : undefined) || !canReload()) {
    return;
  }
  const isLoginPage = window.location.pathname === interpolateUrl('${openmrsSpaBase}/login');
  if (session.authenticated && !isLoginPage) {
    openStartPage();
  } else {
    window.location.reload();
  }
}

/** The browser can bring back a page it kept in memory, for example with its Back button. */
export function checkUserWhenPageIsRestored() {
  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      void reloadIfUserLeft();
    }
  });
}
