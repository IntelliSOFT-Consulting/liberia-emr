import { type TFunction } from 'i18next';
import { z } from 'zod';

/** The password rules of the server (gp-security.xml), checked here first. The server has the last word. */
export function newPasswordSchema(t: TFunction) {
  return z
    .string()
    .min(13, { message: t('passwordTooShort', 'Password must be at least 13 characters long.') })
    .regex(/[A-Z]/, { message: t('passwordRequiresUpper', 'Password must contain at least one uppercase letter.') })
    .regex(/[a-z]/, { message: t('passwordRequiresLower', 'Password must contain at least one lowercase letter.') })
    .regex(/[0-9]/, { message: t('passwordRequiresDigit', 'Password must contain at least one number.') });
}
