import React, { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Checkbox, CodeSnippet, InlineNotification } from '@carbon/react';
import styles from './totp-enrollment.modal.scss';

interface RecoveryCodesProps {
  codes: Array<string>;
  onKept: (kept: boolean) => void;
}

/** Shown once. The server has only hashes of them. */
const RecoveryCodes: React.FC<RecoveryCodesProps> = ({ codes, onKept }) => {
  const { t } = useTranslation();
  const [kept, setKept] = useState(false);

  return (
    <>
      <InlineNotification
        hideCloseButton
        kind="warning"
        lowContrast
        title={t('recoveryCodesOnce', 'Write these codes down now. They are not shown again.')}
      />
      <p className={styles.banner}>
        {t(
          'recoveryCodesExplanation',
          'If you do not have your phone, enter one of them in place of the code. Each works once. Keep them where nobody else finds them, and not on the phone.',
        )}
      </p>
      <CodeSnippet type="multi" feedback={t('copied', 'Copied')} className={styles.recoveryCodes}>
        {codes.join('\n')}
      </CodeSnippet>
      <Checkbox
        id="recovery-codes-kept"
        labelText={t('recoveryCodesKept', 'I have written the codes down')}
        checked={kept}
        onChange={(_, { checked }) => {
          setKept(checked);
          onKept(checked);
        }}
      />
    </>
  );
};

export default RecoveryCodes;
