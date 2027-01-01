import { defineConfigSchema, getAsyncLifecycle, getSyncLifecycle } from '@openmrs/esm-framework';
import { configSchema } from './config-schema';
import changeLocationLinkComponent from './change-location-link/change-location-link.extension';
import changePasswordLinkComponent from './change-password/change-password-link.extension';
import passwordNoticeComponent from './change-password/password-notice.extension';
import { startPasswordChangeGuard } from './change-password/password-change-required';
import { checkUserWhenPageIsRestored } from './fresh-page/fresh-page';
import locationPickerComponent from './location-picker/location-picker-view.component';
import logoutButtonComponent from './logout/logout.extension';
import rootComponent from './root.component';
import sessionIdleComponent from './session-idle/session-idle.extension';
import twoFactorAuthLinkComponent from './two-factor-auth/two-factor-auth-link.extension';

const moduleName = '@liberiaemr/esm-liberia-login-app';

const options = {
  featureName: 'login',
  moduleName,
};

// @ts-ignore
export const importTranslation = require.context('../translations', false, /.json$/, 'lazy');

export function startupApp() {
  defineConfigSchema(moduleName, configSchema);
  checkUserWhenPageIsRestored();
  startPasswordChangeGuard();
}

export const root = getSyncLifecycle(rootComponent, options);
export const locationPicker = getSyncLifecycle(locationPickerComponent, options);
export const logoutButton = getSyncLifecycle(logoutButtonComponent, options);
export const sessionIdle = getSyncLifecycle(sessionIdleComponent, options);
export const passwordNotice = getSyncLifecycle(passwordNoticeComponent, options);
export const changeLocationLink = getSyncLifecycle(changeLocationLinkComponent, options);
export const changePasswordLink = getSyncLifecycle(changePasswordLinkComponent, options);
export const changePasswordModal = getAsyncLifecycle(() => import('./change-password/change-password.modal'), options);
export const twoFactorAuthLink = getSyncLifecycle(twoFactorAuthLinkComponent, options);
export const totpEnrollmentModal = getAsyncLifecycle(() => import('./two-factor-auth/totp-enrollment.modal'), options);
