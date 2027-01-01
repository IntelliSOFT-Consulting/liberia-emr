import React, { useState, useRef, useEffect, useCallback, useMemo } from 'react';
import classnames from 'classnames';
import { useLocation, useNavigate, Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Button, InlineLoading, InlineNotification, PasswordInput, TextInput, Tile } from '@carbon/react';
import {
  ArrowRightIcon,
  getCoreTranslation,
  interpolateUrl,
  refetchCurrentUser,
  navigate as openmrsNavigate,
  type Session,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { type ConfigSchema } from '../config-schema';
import { forgetPasswordChange } from '../change-password/password-change-required';
import { asUtf8 } from '../login.resource';
import Logo from '../logo.component';
import Footer from '../footer.component';
import { forgetTabUser, reloadIfUserLeft, rememberDocumentUser, wasUsedByAnother } from '../fresh-page/fresh-page';
import { forgetLogout, ownerOf, returnPage, type ReturnState } from '../return-address/return-address';
import { recordHumanActivity } from '../session-idle/idle-timeout';
import { signInWithCode, stoppedAtCode, type Stopped } from '../two-factor-auth/two-factor-auth.resource';
import CodeStep from './code-step.component';
import { pageAfterSignIn } from './page-after-sign-in';
import styles from './login.scss';

const Login: React.FC = () => {
  const {
    announcements = [],
    background = { image: '', color: '' },
    provider: loginProvider,
    links: loginLinks,
    showPasswordOnSeparateScreen = true,
    showPasswordReset = true,
  } = useConfig<ConfigSchema>();
  const isLoginEnabled = useConnectivity();
  const { t } = useTranslation();
  const { user } = useSession();
  const location = useLocation() as unknown as Omit<Location, 'state'> & {
    state: ReturnState | null;
  };
  const navigate = useNavigate();

  const [errorMessage, setErrorMessage] = useState('');
  const [isLoggingIn, setIsLoggingIn] = useState(false);
  const [password, setPassword] = useState('');
  const [username, setUsername] = useState('');
  const [showPasswordField, setShowPasswordField] = useState(false);
  /** The password was right, and the code of the authenticator app is asked for. */
  const [codeStep, setCodeStep] = useState<Stopped | null>(null);
  const passwordInputRef = useRef<HTMLInputElement>(null);
  const usernameInputRef = useRef<HTMLInputElement>(null);
  const formInUse = useRef(false);

  useEffect(() => {
    if (!user) {
      if (loginProvider.type === 'oauth2' || loginProvider.type === 'custom') {
        openmrsNavigate({ to: loginProvider.loginUrl });
      } else if (!username && location.pathname === '/login/confirm') {
        navigate('/login');
      }
    }
  }, [username, navigate, location, user, loginProvider]);

  // Notes whose page the referrer is, while that is still known. What is asked for from here on is another matter.
  const { referrer, owner } = location.state ?? {};
  useEffect(() => {
    if (referrer && !owner) {
      navigate(location.pathname + location.search, { replace: true, state: { referrer, owner: ownerOf(referrer) } });
    } else {
      forgetTabUser();
    }
  }, [location.pathname, location.search, navigate, owner, referrer]);

  // Every way of signing out ends here, except with an external provider, which loads its own page.
  // Once somebody types, the page stays: handleSubmit then loads the next page in full.
  const isBasicLogin = !loginProvider || loginProvider.type === 'basic';
  useEffect(() => {
    if (isBasicLogin && isLoginEnabled) {
      void reloadIfUserLeft(() => !formInUse.current);
    }
  }, [isBasicLogin, isLoginEnabled]);

  useEffect(() => {
    if (showPasswordOnSeparateScreen) {
      if (showPasswordField) {
        if (!passwordInputRef.current?.value) {
          passwordInputRef.current?.focus();
        }
      } else {
        usernameInputRef.current?.focus();
      }
    }
  }, [showPasswordField, showPasswordOnSeparateScreen]);

  const continueLogin = useCallback(() => {
    const currentUsername = usernameInputRef.current?.value?.trim();
    if (currentUsername) {
      // If credentials were autofilled, input onChange might not have been called
      setUsername(currentUsername);
      setShowPasswordField(true);
    } else {
      usernameInputRef.current?.focus();
    }
  }, []);

  const changeUsername = useCallback((evt: React.ChangeEvent<HTMLInputElement>) => setUsername(evt.target.value), []);
  const changePassword = useCallback((evt: React.ChangeEvent<HTMLInputElement>) => setPassword(evt.target.value), []);

  const containerClassName = classnames(styles.container, {
    [styles.containerWithImage]: !!background.image,
    [styles.containerWithColor]: !background.image && !!background.color,
  });

  const containerStyle = useMemo<React.CSSProperties | undefined>(() => {
    if (background.image) {
      return { '--login-bg-image': `url(${interpolateUrl(background.image)})` } as React.CSSProperties;
    }
    if (background.color) {
      return { '--login-bg-color': background.color } as React.CSSProperties;
    }
    return undefined;
  }, [background]);

  const finish = useCallback(
    (session: Session) => {
      // Signing in is human activity. A timestamp left by an earlier session in this browser
      // (tab closed without logging out) would otherwise end the new session at once.
      recordHumanActivity(Date.now());
      const isAnotherUser = wasUsedByAnother(session.user?.uuid);
      rememberDocumentUser(session.user?.uuid);
      forgetPasswordChange();
      forgetLogout();
      const page = returnPage(location.state, session.user?.uuid);
      const own: ReturnState | null = page ? { referrer: page, owner: session.user.uuid } : null;
      // This entry stays in the history of the tab, so from now on the page in it is this user's.
      navigate(location.pathname, { replace: true, state: own });
      const { route, to } = pageAfterSignIn(session, page, loginLinks?.loginSuccess);
      if (isAnotherUser) {
        window.location.replace(interpolateUrl(to));
      } else if (route) {
        navigate(route, { state: own });
      } else {
        openmrsNavigate({ to });
      }
    },
    [location, loginLinks, navigate],
  );

  const leaveCodeStep = useCallback(() => {
    setCodeStep(null);
    setUsername('');
    setPassword('');
    setShowPasswordField(false);
  }, []);

  const handleCode = useCallback(
    async (code: string) => {
      setIsLoggingIn(true);
      try {
        const answer = await signInWithCode(username, password, code);
        const stopped = stoppedAtCode(answer);
        if (answer?.authenticated) {
          finish((await refetchCurrentUser()).session);
        } else if (stopped) {
          setCodeStep(stopped);
        } else {
          // The password is no longer right, or the account is locked.
          leaveCodeStep();
          setErrorMessage(t('invalidCredentials', 'Invalid username or password'));
        }
      } catch (error: unknown) {
        leaveCodeStep();
        setErrorMessage(error instanceof Error ? error.message : t('invalidCredentials', 'Invalid username or password'));
      } finally {
        setIsLoggingIn(false);
      }
    },
    [finish, leaveCodeStep, password, t, username],
  );

  const handleSubmit = useCallback(
    async (evt: React.FormEvent<HTMLFormElement>) => {
      evt.preventDefault();
      evt.stopPropagation();
      formInUse.current = true;

      // If credentials were autofilled, input onChange might not have been called
      const currentUsername = usernameInputRef.current?.value?.trim() || username;
      const currentPassword = passwordInputRef.current?.value || password;

      if (showPasswordOnSeparateScreen && !showPasswordField) {
        continueLogin();
        return false;
      }

      if (!currentPassword || !currentPassword.trim()) {
        passwordInputRef.current?.focus();
        return false;
      }

      try {
        setIsLoggingIn(true);
        const sessionStore = await refetchCurrentUser(asUtf8(currentUsername), asUtf8(currentPassword));
        const session = sessionStore.session;
        const authenticated = sessionStore?.session?.authenticated;

        const stopped = stoppedAtCode(session);

        if (authenticated) {
          finish(session);
        } else if (stopped) {
          setErrorMessage('');
          setUsername(currentUsername);
          setPassword(currentPassword);
          setCodeStep(stopped);
        } else {
          setErrorMessage(t('invalidCredentials', 'Invalid username or password'));
          setUsername('');
          setPassword('');
          if (showPasswordOnSeparateScreen) {
            setShowPasswordField(false);
          }
        }

        return true;
      } catch (error: unknown) {
        if (error instanceof Error) {
          setErrorMessage(error.message);
        } else {
          setErrorMessage(t('invalidCredentials', 'Invalid username or password'));
        }
        setUsername('');
        setPassword('');
        if (showPasswordOnSeparateScreen) {
          setShowPasswordField(false);
        }
      } finally {
        setIsLoggingIn(false);
      }
    },
    [
      username,
      password,
      finish,
      showPasswordOnSeparateScreen,
      showPasswordField,
      t,
      continueLogin,
    ],
  );

  if (isBasicLogin) {
    return (
      <div className={containerClassName} style={containerStyle} data-testid="login-container">
        {announcements.length > 0 && (
          <div className={styles.announcements}>
            {announcements.map((announcement, i) => (
              <InlineNotification
                key={i}
                kind={announcement.kind}
                title={announcement.title ? t(announcement.title) : ''}
                subtitle={t(announcement.text)}
                lowContrast
                hideCloseButton
              />
            ))}
          </div>
        )}
        <Tile className={styles.loginCard}>
          {errorMessage && (
            <div className={styles.errorMessage}>
              <InlineNotification
                kind="error"
                subtitle={t(errorMessage)}
                title={getCoreTranslation('error')}
                onClick={() => setErrorMessage('')}
              />
            </div>
          )}
          <div className={styles.center}>
            <Logo t={t} />
          </div>
          {codeStep && <CodeStep stopped={codeStep} isBusy={isLoggingIn} onBack={leaveCodeStep} onSubmit={handleCode} />}
          <form hidden={Boolean(codeStep)} onSubmit={handleSubmit} onKeyDown={() => (formInUse.current = true)}>
            <div className={styles.inputGroup}>
              <TextInput
                id="username"
                type="text"
                name="username"
                autoComplete="username"
                labelText={t('username', 'Username')}
                value={username}
                onChange={changeUsername}
                ref={usernameInputRef}
                required
                autoFocus
              />
              {showPasswordOnSeparateScreen ? (
                <>
                  <div className={showPasswordField ? undefined : styles.hiddenPasswordField}>
                    <PasswordInput
                      id="password"
                      labelText={t('password', 'Password')}
                      name="password"
                      autoComplete="current-password"
                      onChange={changePassword}
                      ref={passwordInputRef}
                      required
                      value={password}
                      showPasswordLabel={t('showPassword', 'Show password')}
                      invalidText={t('validValueRequired', 'A valid value is required')}
                      aria-hidden={!showPasswordField}
                      tabIndex={showPasswordField ? 0 : -1}
                    />
                  </div>
                  {showPasswordField ? (
                    <>
                      <Button
                        type="submit"
                        className={styles.continueButton}
                        renderIcon={(props) => <ArrowRightIcon size={24} {...props} />}
                        iconDescription={t('loginButtonIconDescription', 'Log in button')}
                        disabled={!isLoginEnabled || isLoggingIn}
                      >
                        {isLoggingIn ? (
                          <InlineLoading className={styles.loader} description={t('loggingIn', 'Logging in') + '...'} />
                        ) : (
                          t('login', 'Log in')
                        )}
                      </Button>
                      {showPasswordReset && (
                        <div className={styles.forgotPasswordLink}>
                          <Link to="/login/forgot-password">{t('forgotPassword', 'Forgot password?')}</Link>
                        </div>
                      )}
                    </>
                  ) : (
                    <Button
                      type="submit"
                      className={styles.continueButton}
                      renderIcon={(props) => <ArrowRightIcon size={24} {...props} />}
                      iconDescription={t('continueToPassword', 'Continue to password')}
                      onClick={(evt) => {
                        evt.preventDefault();
                        continueLogin();
                      }}
                      disabled={!isLoginEnabled}
                    >
                      {t('continue', 'Continue')}
                    </Button>
                  )}
                </>
              ) : (
                <>
                  <PasswordInput
                    id="password"
                    labelText={t('password', 'Password')}
                    name="password"
                    autoComplete="current-password"
                    onChange={changePassword}
                    ref={passwordInputRef}
                    required
                    value={password}
                    showPasswordLabel={t('showPassword', 'Show password')}
                    invalidText={t('validValueRequired', 'A valid value is required')}
                  />
                  <Button
                    type="submit"
                    className={styles.continueButton}
                    renderIcon={(props) => <ArrowRightIcon size={24} {...props} />}
                    iconDescription={t('loginButtonIconDescription', 'Log in button')}
                    disabled={!isLoginEnabled || isLoggingIn}
                  >
                    {isLoggingIn ? (
                      <InlineLoading className={styles.loader} description={t('loggingIn', 'Logging in') + '...'} />
                    ) : (
                      t('login', 'Log in')
                    )}
                  </Button>
                  {showPasswordReset && (
                    <div className={styles.forgotPasswordLink}>
                      <Link to="/login/forgot-password">{t('forgotPassword', 'Forgot password?')}</Link>
                    </div>
                  )}
                </>
              )}
            </div>
            {(window as any).applicationVersion && <div className={styles.versionText}>{(window as any).applicationVersion}</div>}
          </form>
        </Tile>
        <Footer />
      </div>
    );
  }
  return null;
};

export default Login;
