import { type Session } from '@openmrs/esm-framework';
import { mustChangePassword } from '../change-password/password-change-required';

export interface PageAfterSignIn {
  /** Within the app, for the router of this module. Otherwise the address may belong to another module. */
  route?: '/change-password' | '/login/location';
  to: string;
}

/** Where a user goes who has signed in: a new password first, then a location, then the page itself. */
export function pageAfterSignIn(session: Session, referrer?: string, loginSuccess?: string): PageAfterSignIn {
  if (mustChangePassword(session)) {
    return { route: '/change-password', to: '${openmrsSpaBase}/change-password' };
  }
  if (!session.sessionLocation) {
    return { route: '/login/location', to: '${openmrsSpaBase}/login/location' };
  }
  // Only accept relative paths; absolute or protocol-relative referrers
  // are silently ignored to prevent open-redirect attacks after login.
  return { to: referrer?.startsWith('/') ? `\${openmrsSpaBase}${referrer}` : loginSuccess || '/home' };
}
