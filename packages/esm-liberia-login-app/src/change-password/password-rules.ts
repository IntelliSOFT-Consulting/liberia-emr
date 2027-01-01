import { type TFunction } from 'i18next';
import { z } from 'zod';

/**
 * The server cannot tell a colon in the password from the one that divides user name and password at sign-in. All other
 * characters can be used.
 */
export const WITHOUT_COLON = /^[^:]*$/;
export const colonMessage = (t: TFunction) => t('passwordWithColon', 'Password must not contain a colon (:).');

/** The password rules of the server (gp-security.xml), checked here first. The server has the last word. */
export function newPasswordSchema(t: TFunction) {
  return z
    .string()
    .min(13, { message: t('passwordTooShort', 'Password must be at least 13 characters long.') })
    .regex(/[A-Z]/, { message: t('passwordRequiresUpper', 'Password must contain at least one uppercase letter.') })
    .regex(/[a-z]/, { message: t('passwordRequiresLower', 'Password must contain at least one lowercase letter.') })
    .regex(/[0-9]/, { message: t('passwordRequiresDigit', 'Password must contain at least one number.') })
    .regex(WITHOUT_COLON, { message: colonMessage(t) });
}
