import React, { useEffect, useState } from 'react';
import { Button, Tag } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import { showSnackbar } from '@openmrs/esm-framework';
import { markHiddenValues } from './mark-hidden';
import { clock, controlState } from './sensitive-values';
import { hasOpenWorkspace, showSensitiveValues, useSensitiveStatus, watchReveal } from './use-sensitive-status';
import './sensitive-values.scss';

interface SensitiveControlProps {
  patientUuid: string;
  /** The banner is also used in search results; only the chart's has this control. */
  renderedFrom?: string;
}

const SensitiveControl: React.FC<SensitiveControlProps> = ({ patientUuid, renderedFrom }) =>
  !patientUuid || renderedFrom?.toLowerCase().includes('search') ? null : <Control patientUuid={patientUuid} />;

/** In the patient banner: shows this patient's sensitive values for a few minutes, and hides them again. */
const Control: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const status = useSensitiveStatus(patientUuid);
  const [secondsLeft, setSecondsLeft] = useState(0);
  const [isBusy, setIsBusy] = useState(false);
  const enabled = Boolean(status?.enabled);
  const granted = status?.secondsLeft ?? 0;

  useEffect(() => (enabled ? markHiddenValues() : undefined), [enabled]);

  useEffect(() => {
    if (!granted) return;
    const watch = watchReveal(patientUuid, granted);
    const update = () => setSecondsLeft(watch.secondsLeft());
    update();
    const timer = window.setInterval(update, 1000);
    return () => window.clearInterval(timer);
  }, [granted, patientUuid]);

  /** The page is loaded again, and that would lose what is typed in an open form. */
  const withoutOpenForm = (action: () => Promise<unknown>) => async () => {
    if (hasOpenWorkspace()) {
      showSnackbar({ kind: 'warning', title: t('closeOpenForms', 'Save or close the open form first') });
      return;
    }
    setIsBusy(true);
    try {
      await action();
    } catch (error) {
      setIsBusy(false);
      showSnackbar({
        kind: 'error',
        title: t('sensitiveNotShown', 'The sensitive values stay hidden'),
        subtitle: error?.responseBody?.error ?? error?.message,
      });
    }
  };

  switch (controlState(status, secondsLeft)) {
    case 'problem':
      return <Tag type="red">{t('sensitiveProblem', 'All values are hidden: the sensitive value settings need an administrator')}</Tag>;
    case 'hidden':
      return <Tag type="gray">{t('sensitiveHidden', 'Sensitive values are hidden')}</Tag>;
    case 'canShow':
      return (
        <Button kind="ghost" size="sm" disabled={isBusy} onClick={withoutOpenForm(() => showSensitiveValues(patientUuid))}>
          {t('showSensitive', 'Show sensitive values')}
        </Button>
      );
    case 'shown':
      return (
        <>
          <Tag type="magenta">{t('sensitiveShown', 'Sensitive values shown: {{time}}', { time: clock(secondsLeft) })}</Tag>
          <Button kind="ghost" size="sm" onClick={withoutOpenForm(() => watchReveal(patientUuid, granted).hide())}>
            {t('hideSensitive', 'Hide now')}
          </Button>
        </>
      );
    default:
      return null;
  }
};

export default SensitiveControl;
