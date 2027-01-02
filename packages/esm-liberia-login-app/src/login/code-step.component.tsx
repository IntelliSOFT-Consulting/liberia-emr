import React, { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, InlineLoading, InlineNotification, TextInput } from '@carbon/react';
import { outcomeMessage } from '../two-factor-auth/outcome-message';
import { type Stopped } from '../two-factor-auth/two-factor-auth.resource';
import styles from './login.scss';

interface CodeStepProps {
  stopped: Stopped;
  isBusy: boolean;
  onBack: () => void;
  onSubmit: (code: string) => void;
}

/** The page after the password, for a user who has set up an authenticator app. */
const CodeStep: React.FC<CodeStepProps> = ({ stopped, isBusy, onBack, onSubmit }) => {
  const { t } = useTranslation();
  const [code, setCode] = useState('');
  const input = useRef<HTMLInputElement>(null);
  const message = outcomeMessage(t, stopped);

  // After each answer: a code that was refused is not entered again.
  useEffect(() => {
    setCode('');
    input.current?.focus();
  }, [stopped]);

  return (
    <form
      onSubmit={(event) => {
        event.preventDefault();
        if (code.trim()) {
          onSubmit(code);
        }
      }}
    >
      {message && (
        <div className={styles.errorMessage}>
          <InlineNotification hideCloseButton kind="error" subtitle={message} title="" />
        </div>
      )}
      <div className={styles.inputGroup}>
        <TextInput
          id="code"
          autoComplete="one-time-code"
          helperText={t('codeOrRecoveryCode', 'From your phone, or one of your recovery codes.')}
          labelText={t('enterCode', 'Code of your authenticator app')}
          onChange={(event) => setCode(event.target.value)}
          ref={input}
          value={code}
        />
        <Button type="submit" className={styles.continueButton} disabled={isBusy || !code.trim()}>
          {isBusy ? <InlineLoading description={t('loggingIn', 'Logging in') + '...'} /> : t('login', 'Log in')}
        </Button>
        <Button kind="ghost" onClick={onBack}>
          {t('backToLogin', 'Back to login')}
        </Button>
      </div>
    </form>
  );
};

export default CodeStep;
