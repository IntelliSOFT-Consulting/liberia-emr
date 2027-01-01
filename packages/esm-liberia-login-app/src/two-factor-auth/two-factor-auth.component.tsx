import React, { useEffect, useRef } from 'react';
import { useLocation, useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Button, Tag, Tile } from '@carbon/react';
import {
  navigate as openmrsNavigate,
  PageHeader,
  PageHeaderContent,
  showModal,
  useConfig,
  useSession,
} from '@openmrs/esm-framework';
import type { ConfigSchema } from '../config-schema';
import { pageAfterSignIn } from '../login/page-after-sign-in';
import { returnPage, type ReturnState } from '../return-address/return-address';
import { mustSetUpSecondStep, secondStepOf } from './two-factor-auth.resource';
import styles from './two-factor-auth.scss';

interface TwoFactorAuthProps {
  title?: string | JSX.Element;
}

const launch = (purpose: 'setup' | 'replace' | 'recovery') => showModal('totp-enrollment-modal', { purpose, size: 'md' });

/** Whether the second step is on is a setting of the server, which tells it in the session. */
const TwoFactorAuth: React.FC<TwoFactorAuthProps> = ({ title }) => {
  const { t } = useTranslation();
  const { links, twoFactorAuth } = useConfig<ConfigSchema>();
  const { dashboardTitle } = twoFactorAuth;
  const session = useSession();
  const secondStep = secondStepOf(session);
  const navigate = useNavigate();
  const state = useLocation().state as ReturnState | null;
  const isRequired = mustSetUpSecondStep(session);
  const wasRequired = useRef(false);

  // The rest of the sign-in, once it is set up. The session is asked for when the recovery codes are closed.
  useEffect(() => {
    if (isRequired) {
      wasRequired.current = true;
    } else if (wasRequired.current && session?.authenticated) {
      wasRequired.current = false;
      const { route, to } = pageAfterSignIn(session, returnPage(state, session.user?.uuid), links?.loginSuccess);
      if (route) {
        navigate(route, { replace: true, state });
      } else {
        openmrsNavigate({ to });
      }
    }
  }, [isRequired, links?.loginSuccess, navigate, session, state]);

  if (!secondStep?.available) {
    return null;
  }

  return (
    <div>
      <PageHeader className={styles.header}>
        <PageHeaderContent title={title ?? t(dashboardTitle.key, dashboardTitle.value)} illustration={null} />
      </PageHeader>

      <main className={styles.pageContainer}>
        <div className={styles.mainCard}>
          <div className={styles.descriptionText}>
            <h3>{t('protectAccountTitle', 'Protect your account with an extra verification step.')}</h3>
            <p>{t('protectAccountDescription', 'After your password, you enter a code that your phone shows.')}</p>
            {isRequired && (
              <p>
                <strong>
                  {t('secondStepRequired', 'You must set up an authenticator app before you can continue.')}
                </strong>
              </p>
            )}
          </div>
          <Tile className={styles.methodTile}>
            <div className={styles.textContainer}>
              <div className={styles.titleRow}>
                <h4>{t('authenticatorApp', 'Authenticator App')}</h4>
                {secondStep.enrolled && (
                  <Tag type="green" size="sm">
                    {t('enabled', 'Enabled')}
                  </Tag>
                )}
              </div>
              <p>
                {secondStep.enrolled
                  ? t('authenticatorAppRemoval', 'An administrator can take it away if you lose your phone and your recovery codes.')
                  : t('authenticatorAppDescription', 'Use an authentication app to generate one-time codes')}
              </p>
            </div>
            <div>
              {secondStep.enrolled ? (
                <>
                  <Button kind="ghost" onClick={() => launch('replace')}>
                    {t('useAnotherPhone', 'Use another phone')}
                  </Button>
                  <Button kind="ghost" onClick={() => launch('recovery')}>
                    {t('newRecoveryCodes', 'New recovery codes')}
                  </Button>
                </>
              ) : (
                <Button kind="ghost" onClick={() => launch('setup')}>
                  {t('setup', 'Set up')}
                </Button>
              )}
            </div>
          </Tile>
          {isRequired && (
            <Button kind="ghost" onClick={() => openmrsNavigate({ to: '${openmrsSpaBase}/logout' })}>
              {t('logout', 'Logout')}
            </Button>
          )}
        </div>
      </main>
    </div>
  );
};

export default TwoFactorAuth;
