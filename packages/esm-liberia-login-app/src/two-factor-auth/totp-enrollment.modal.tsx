import React, { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Button,
  CodeSnippet,
  Form,
  InlineNotification,
  ModalBody,
  ModalFooter,
  ModalHeader,
  PasswordInput,
  TextInput,
} from '@carbon/react';
import { refetchCurrentUser } from '@openmrs/esm-framework';
import { outcomeMessage } from './outcome-message';
import RecoveryCodes from './recovery-codes.component';
import { confirmSetup, newRecoveryCodes, type Offer, startSetup, stoppedBy } from './two-factor-auth.resource';
import styles from './totp-enrollment.modal.scss';

interface TotpEnrollmentProps {
  close(): void;
  /** A first phone, another phone, or new recovery codes. The last two need a code of the phone that is set up. */
  purpose?: 'setup' | 'replace' | 'recovery';
}

const TotpEnrollment: React.FC<TotpEnrollmentProps> = ({ close, purpose = 'setup' }) => {
  const { t } = useTranslation();
  const [offer, setOffer] = useState<Offer | null>(null);
  const [recoveryCodes, setRecoveryCodes] = useState<Array<string> | null>(null);
  const [code, setCode] = useState('');
  const [password, setPassword] = useState('');
  const [error, setError] = useState('');
  const [isBusy, setIsBusy] = useState(false);
  const [isKept, setIsKept] = useState(false);

  const run = useCallback(
    async (action: () => Promise<void>) => {
      setIsBusy(true);
      setError('');
      try {
        await action();
        setCode('');
        setPassword('');
      } catch (reason: unknown) {
        const stopped = stoppedBy(reason);
        setError(
          (stopped && outcomeMessage(t, stopped)) ||
            t('setupFailed', 'The server did not answer as expected. Check the connection and try again.'),
        );
        if (stopped?.outcome === 'expired') {
          setOffer(null);
        }
      } finally {
        setIsBusy(false);
      }
    },
    [t],
  );

  const isCodeOfOldPhone = purpose !== 'setup' && !offer;

  const submit = (event: React.FormEvent) => {
    event.preventDefault();
    event.stopPropagation();
    if (recoveryCodes) {
      close();
      // The page shows the new state.
      void refetchCurrentUser().catch(() => {});
    } else if (purpose === 'recovery') {
      void run(async () => setRecoveryCodes((await newRecoveryCodes(code)).recoveryCodes));
    } else if (!offer) {
      void run(async () => setOffer(await startSetup(purpose === 'setup' ? { password } : { code })));
    } else {
      void run(async () => setRecoveryCodes((await confirmSetup(code)).recoveryCodes));
    }
  };

  const title =
    purpose === 'recovery'
      ? t('newRecoveryCodes', 'New recovery codes')
      : t('setupAuthenticatorApp', 'Set up Authenticator App');
  const isReady = recoveryCodes
    ? isKept
    : offer
      ? /^\d{6}$/.test(code)
      : isCodeOfOldPhone
        ? code.trim().length >= 6
        : Boolean(password);

  return (
    <Form onSubmit={submit}>
      {/* The codes are shown once, so they are closed with the button only. */}
      <ModalHeader closeModal={recoveryCodes ? undefined : close} title={title} />
      <ModalBody>
        {error && <InlineNotification hideCloseButton kind="error" lowContrast subtitle={error} title="" />}
        {recoveryCodes ? (
          <RecoveryCodes codes={recoveryCodes} onKept={setIsKept} />
        ) : (
          <>
            {offer && (
              <>
                <p className={styles.banner}>
                  {t(
                    'setupInstructions',
                    'Open an authenticator app on your phone, such as Google Authenticator, Microsoft Authenticator or Aegis. Add an account and scan this code. The app needs no internet.',
                  )}
                </p>
                <div className={styles.qrContainer}>
                  <img className={styles.qrImage} src={offer.qrCodeUri} alt={t('scanQrCode', 'Scan the QR Code')} />
                  <div className={styles.manualSetupContainer}>
                    <p className={styles.manualSetupLabel}>
                      {t('manualSetupKey', 'If you cannot scan it, type this key into the app')}
                    </p>
                    <CodeSnippet type="single" className={styles.secretSnippet} copyText={offer.secret}>
                      {offer.secret.match(/.{1,4}/g)?.join(' ') ?? ''}
                    </CodeSnippet>
                  </div>
                </div>
              </>
            )}
            {!offer && !isCodeOfOldPhone && (
              <PasswordInput
                id="present-password"
                autoComplete="current-password"
                disabled={isBusy}
                labelText={t('enterPresentPassword', 'Enter your password')}
                onChange={(event) => setPassword(event.target.value)}
                showPasswordLabel={t('showPassword', 'Show password')}
                value={password}
              />
            )}
            {(offer || isCodeOfOldPhone) && (
              <TextInput
                id="verification-code"
                autoComplete="one-time-code"
                className={styles.inputCode}
                disabled={isBusy}
                helperText={
                  isCodeOfOldPhone
                    ? t('codeOrRecoveryCode', 'From your phone, or one of your recovery codes.')
                    : undefined
                }
                inputMode={isCodeOfOldPhone ? 'text' : 'numeric'}
                labelText={
                  isCodeOfOldPhone
                    ? t('enterPresentCode', 'Enter your present code')
                    : t('enterVerificationCode', 'Enter 6-digit code from your app')
                }
                onChange={(event) => setCode(event.target.value)}
                value={code}
              />
            )}
          </>
        )}
      </ModalBody>
      <ModalFooter>
        {!recoveryCodes && (
          <Button kind="secondary" onClick={close}>
            {t('cancel', 'Cancel')}
          </Button>
        )}
        <Button type="submit" disabled={isBusy || !isReady}>
          {recoveryCodes
            ? t('done', 'Done')
            : offer
              ? t('confirmAndEnable', 'Confirm and enable authenticator app')
              : t('continue', 'Continue')}
        </Button>
      </ModalFooter>
    </Form>
  );
};

export default TotpEnrollment;
