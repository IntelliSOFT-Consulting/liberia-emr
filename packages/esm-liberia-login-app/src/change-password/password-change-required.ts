import { getSessionStore, navigate, type Session } from '@openmrs/esm-framework';
import { mustSetUpSecondStep } from '../two-factor-auth/two-factor-auth.resource';

/**
 * A user who must change the password goes to the change password page after signing in, and to every other
 * page once the password is changed. The server marks the account with a user property.
 */
const MARK = 'forcePassword';

/** The user who changed the password while the server kept the mark, as a server without this feature does. */
const CHANGED_KEY = 'liberiaemr.passwordChangedBy';

/** The user who was told since the sign-in that the password ends soon. */
const TOLD_KEY = 'liberiaemr.passwordNoticeFor';

/** Pages that a user who still has to change the password may open. The location page is not one of them. */
const OPEN_PAGES = /^\/(logout|change-password|login(\/(confirm|forgot-password|reset-password|reset-success))?)\/?$/;

/** The same for a user who still has to set up an authenticator app, once the password is changed. */
const OPEN_PAGES_SECOND_STEP = /^\/(logout|change-password|two-factor-auth|login(\/(confirm|forgot-password|reset-password|reset-success))?)\/?$/;

export function mustChangePassword(session: Session | null | undefined): boolean {
  const user = session?.authenticated ? session.user : undefined;
  const mark = (user?.userProperties as Record<string, unknown> | null | undefined)?.[MARK];
  return String(mark).toLowerCase() === 'true' && sessionStorage.getItem(CHANGED_KEY) !== user.uuid;
}

/** Whether the server asks because the password is too old. An account can be marked as well. */
export function isPasswordTooOld(session: Session | null | undefined): boolean {
  return Boolean(session?.authenticated && (session as { passwordTooOld?: boolean }).passwordTooOld);
}

/** Days until the password must be changed. The server tells them when it is soon. */
export function daysLeft(session: Session | null | undefined): number | undefined {
  const days = session?.authenticated ? (session as { passwordDaysLeft?: unknown }).passwordDaysLeft : undefined;
  return typeof days === 'number' ? days : undefined;
}

/** Once for each sign-in. */
export function isNoticeDue(session: Session | null | undefined): boolean {
  return daysLeft(session) !== undefined && sessionStorage.getItem(TOLD_KEY) !== session.user?.uuid;
}

export function noteNotice(session: Session) {
  sessionStorage.setItem(TOLD_KEY, session.user?.uuid ?? '');
}

/** Call with the session that the server gave after the change. */
export function rememberPasswordChange(session: Session) {
  if (mustChangePassword(session)) {
    sessionStorage.setItem(CHANGED_KEY, session.user.uuid);
  }
}

/** A new sign-in counts what the server says now. */
export function forgetPasswordChange() {
  sessionStorage.removeItem(CHANGED_KEY);
  sessionStorage.removeItem(TOLD_KEY);
}

/**
 * Leads any address of the app to the change password page, and to the one for an authenticator app. Offline neither can be done, so a page
 * that is open stays, and the check runs again with the connection.
 */
export function startPasswordChangeGuard() {
  const store = getSessionStore();
  const check = () => {
    const { session } = store.getState();
    const page = window.location.pathname.slice(window.getOpenmrsSpaBase().length - 1);
    if (!navigator.onLine) {
      return;
    }
    if (mustChangePassword(session)) {
      if (!OPEN_PAGES.test(page)) {
        navigate({ to: '${openmrsSpaBase}/change-password' });
      }
    } else if (mustSetUpSecondStep(session) && !OPEN_PAGES_SECOND_STEP.test(page)) {
      navigate({ to: '${openmrsSpaBase}/two-factor-auth' });
    }
  };
  store.subscribe(check);
  window.addEventListener('single-spa:routing-event', check);
  window.addEventListener('online', check);
  check();
}
