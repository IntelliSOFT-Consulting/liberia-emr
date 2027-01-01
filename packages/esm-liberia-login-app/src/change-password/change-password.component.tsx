import React, { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { z } from 'zod';
import { zodResolver } from '@hookform/resolvers/zod';
import { Controller, useForm, type SubmitHandler } from 'react-hook-form';
import { Button, Form, PasswordInput, InlineLoading, InlineNotification, Tile } from '@carbon/react';
import {
  navigate as openmrsNavigate,
  refetchCurrentUser,
  type Session,
  showSnackbar,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { type ConfigSchema } from '../config-schema';
import { pageAfterSignIn } from '../login/page-after-sign-in';
import { returnPage, type ReturnState } from '../return-address/return-address';
import SessionIdle from '../session-idle/session-idle.extension';
import { changeUserPassword, refusalReason } from './change-password.resource';
import { isPasswordTooOld, mustChangePassword, rememberPasswordChange } from './password-change-required';
import { newPasswordSchema } from './password-rules';
import Logo from '../logo.component';
import Footer from '../footer.component';
import styles from './change-password.scss';

const ChangePassword: React.FC = () => {
  const { t } = useTranslation();
  const session = useSession();
  const { links } = useConfig<ConfigSchema>();
  const isOnline = useConnectivity();
  const navigate = useNavigate();
  const state = useLocation().state as ReturnState | null;
  const [isChangingPassword, setIsChangingPassword] = useState(false);
  const [errorMessage, setErrorMessage] = useState('');
  /** The new password is stored, and the page after this one could not be loaded yet. */
  const [isChanged, setIsChanged] = useState(false);

  const authenticated = Boolean(session?.authenticated);
  const isRequired = mustChangePassword(session);
  const wasRequired = useRef(false);
  const hasLeft = useRef(false);

  const goOn = useCallback(
    (current: Session) => {
      if (hasLeft.current) {
        return;
      }
      hasLeft.current = true;
      const { route, to } = pageAfterSignIn(
        current,
        returnPage(state, current.user?.uuid),
        links?.loginSuccess,
      );
      if (route) {
        navigate(route, { replace: true, state });
      } else {
        openmrsNavigate({ to });
      }
    },
    [links?.loginSuccess, navigate, state],
  );

  useEffect(() => {
    if (!authenticated) {
      navigate('/login', { replace: true });
    } else if (isRequired) {
      wasRequired.current = true;
    } else if (wasRequired.current) {
      // Changed in another window, or no longer asked for.
      goOn(session);
    }
  }, [authenticated, goOn, isRequired, navigate, session]);

  // Another window may have changed the password meanwhile.
  useEffect(() => {
    if (!isRequired) {
      return undefined;
    }
    const ask = () => void refetchCurrentUser().catch(() => {});
    window.addEventListener('focus', ask);
    return () => window.removeEventListener('focus', ask);
  }, [isRequired]);

  const formSchema = useMemo(
    () =>
      z
        .object({
          oldPassword: z.string().min(1, t('oldPasswordRequired', 'Old password is required')),
          newPassword: newPasswordSchema(t),
          passwordConfirmation: z
            .string()
            .min(1, t('passwordConfirmationRequired', 'Password confirmation is required')),
        })
        .refine((data) => data.newPassword !== data.oldPassword, {
          message: t('newPasswordSameAsOld', 'The new password must be different from the old one.'),
          path: ['newPassword'],
        })
        .refine((data) => data.newPassword === data.passwordConfirmation, {
          message: t('passwordsDoNotMatch', 'Passwords do not match'),
          path: ['passwordConfirmation'],
        }),
    [t],
  );
  type FormValues = z.infer<typeof formSchema>;

  const {
    handleSubmit,
    control,
    formState: { errors },
  } = useForm<FormValues>({
    resolver: zodResolver(formSchema),
    defaultValues: { oldPassword: '', newPassword: '', passwordConfirmation: '' },
  });

  /** Asks the server for the user as it is now: an older copy would still ask for a new password. */
  const continueWithNewPassword = useCallback(async () => {
    setIsChangingPassword(true);
    try {
      const { session: current } = await refetchCurrentUser();
      if (!current?.authenticated) {
        return;
      }
      rememberPasswordChange(current);
      goOn(current);
    } catch {
      setIsChanged(true);
    } finally {
      setIsChangingPassword(false);
    }
  }, [goOn]);

  const onSubmit: SubmitHandler<FormValues> = useCallback(
    async ({ oldPassword, newPassword }) => {
      setIsChangingPassword(true);
      setErrorMessage('');
      try {
        await changeUserPassword(oldPassword, newPassword);
      } catch (error: any) {
        setIsChangingPassword(false);
        setErrorMessage(
          error?.response
            ? (refusalReason(error) ??
                t('passwordNotChanged', 'The password was not changed. Check the old password and the rules, and try again.'))
            : t(
                'noAnswerToPasswordChange',
                'The server did not answer, so the new password may or may not be saved. Check the connection and try again. If the old password is then refused, log out and log in with the new one.',
              ),
        );
        return;
      }
      showSnackbar({
        title: t('passwordChangedSuccessfully', 'Password changed successfully'),
        kind: 'success',
      });
      await continueWithNewPassword();
    },
    [continueWithNewPassword, t],
  );

  const logOut = useCallback(() => openmrsNavigate({ to: '${openmrsSpaBase}/logout' }), []);

  if (!authenticated) {
    return null;
  }

  const field = (name: keyof FormValues, label: string, autoComplete: string) => (
    <Controller
      name={name}
      control={control}
      render={({ field: { onChange, value } }) => (
        <PasswordInput
          id={name}
          autoComplete={autoComplete}
          className={styles.field}
          invalid={!!errors[name]}
          invalidText={errors[name]?.message}
          labelText={label}
          onChange={onChange}
          showPasswordLabel={t('showPassword', 'Show password')}
          value={value}
        />
      )}
    />
  );

  return (
    <div className={styles.container}>
      {/* This page has no top navigation, which holds the idle timeout elsewhere. */}
      <SessionIdle />
      <Tile className={styles.changePasswordCard}>
        <div className={styles.alignCenter}>
          <Logo t={t} />
        </div>
        {isRequired && !isChanged && (
          <>
            <h2 className={styles.heading}>{t('passwordChangeRequired', 'Choose a new password')}</h2>
            <p className={styles.explanation}>
              {isPasswordTooOld(session)
                ? t('passwordTooOldMessage', 'Your password is too old. You must change it before you can continue.')
                : t('passwordChangeRequiredMessage', 'You must change your password before you can continue.')}
            </p>
          </>
        )}
        {!isOnline && (
          <InlineNotification
            hideCloseButton
            kind="warning"
            lowContrast
            title={t('offlinePasswordChange', 'You are offline. Your password can be changed once you are connected.')}
          />
        )}
        {errorMessage && (
          <InlineNotification
            hideCloseButton
            kind="error"
            lowContrast
            subtitle={errorMessage}
            title={t('errorChangingPassword', 'Error changing password')}
          />
        )}
        {isChanged ? (
          <>
            <InlineNotification
              hideCloseButton
              kind="success"
              lowContrast
              subtitle={t('passwordSavedNoConnection', 'Check the connection, then continue.')}
              title={t('passwordSaved', 'Your new password is saved.')}
            />
            <Button className={styles.submitButton} disabled={isChangingPassword} onClick={continueWithNewPassword}>
              {t('continue', 'Continue')}
            </Button>
          </>
        ) : (
          <Form onSubmit={handleSubmit(onSubmit)}>
            {/* Tells a password manager whose password this is. */}
            <input
              aria-hidden
              autoComplete="username"
              className={styles.visuallyHidden}
              name="username"
              readOnly
              tabIndex={-1}
              type="text"
              value={session.user?.username || session.user?.systemId || ''}
            />
            {field('oldPassword', t('oldPassword', 'Old password'), 'current-password')}
            <p className={styles.explanation}>
              {t(
                'passwordRules',
                'Use at least 13 characters, with an uppercase letter, a lowercase letter and a number. Do not use your username or a colon (:).',
              )}
            </p>
            {field('newPassword', t('newPassword', 'New password'), 'new-password')}
            {field('passwordConfirmation', t('confirmPassword', 'Confirm new password'), 'new-password')}
            <Button className={styles.submitButton} disabled={isChangingPassword || !isOnline} type="submit">
              {isChangingPassword ? (
                <InlineLoading description={t('changingPassword', 'Changing password') + '...'} />
              ) : (
                <span>{t('changePassword', 'Change password')}</span>
              )}
            </Button>
          </Form>
        )}
        <Button className={styles.logoutButton} kind="ghost" onClick={logOut}>
          {t('logout', 'Logout')}
        </Button>
      </Tile>
      <Footer />
    </div>
  );
};

export default ChangePassword;
