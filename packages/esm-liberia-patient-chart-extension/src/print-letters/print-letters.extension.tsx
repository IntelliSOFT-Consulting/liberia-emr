import React, { useCallback, useState } from 'react';
import { Button, InlineNotification } from '@carbon/react';
import {
  PrinterIcon, restBaseUrl, showSnackbar, useConfig, useSession,
} from '@openmrs/esm-framework';
import { CardHeader } from '@openmrs/esm-patient-common-lib';
import { useTranslation } from 'react-i18next';
import useSWR from 'swr';
import { isPermissionDenied } from '../restricted-summary/permission';
import { buildLetter, type Letter } from './letter';
import PrintedLetter from './letter.component';
import { loadLetter, loadSavedRecords, NotPrintable, type SavedRecord } from './load-letter';
import type { LetterKind, PrintLettersConfig } from './print-config';
import { canNumberPages, format, get, PrintFrame } from './print-frame';
import styles from './print-letters.scss';

const FEW = 3;

/**
 * On the Visits page: the saved referrals and discharge summaries of the patient, each with a Print button.
 * The server lists only what this user may view. Pressing the button reads the record again and prints that.
 */
const PrintLetters: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const { printLetters: config } = useConfig<{ printLetters: PrintLettersConfig }>();
  const session = useSession();
  const [showAll, setShowAll] = useState(false);
  const [busy, setBusy] = useState<string | null>(null);
  const [sheet, setSheet] = useState<{ letter: Letter; title: string } | null>(null);

  const titles: Record<LetterKind, string> = {
    referral: t('printReferral', 'Referral letter'),
    dischargeSummary: t('printDischarge', 'Discharge summary'),
  };

  // The chart reads encounter addresses like this one again after a form is saved.
  const saved = useSWR<SavedRecord[], Error>(
    patientUuid ? `${restBaseUrl}/encounter?patient=${patientUuid}&for=print-letters` : null,
    () => loadSavedRecords(patientUuid, config, restBaseUrl, get),
  );

  const print = async (record: SavedRecord) => {
    setBusy(record.uuid);
    try {
      const { encounter, patient, schema } = await loadLetter(record.uuid, patientUuid, restBaseUrl, get);
      const letter = buildLetter({
        encounter, patient, schema, format,
        config: config[record.kind],
        facilityTag: config.healthFacilityTagUuid,
        printedBy: session?.user?.person?.display || session?.user?.display || '',
        now: new Date(),
      });
      setSheet({ letter, title: titles[record.kind] });
    } catch (error) {
      setBusy(null);
      const reason = error instanceof NotPrintable ? error.reason : null;
      showSnackbar({
        kind: 'error',
        title: t('printFailed', 'Nothing was printed'),
        subtitle:
          reason === 'valuesShown'
            ? t('printValuesShown', 'Sensitive values are being shown. Choose "Hide now" in the patient banner, then print.')
            : reason === 'gone'
              ? t('printGone', 'This record has been deleted.')
              : t('printNotRead', 'The record could not be read from the server. Try again.'),
      });
    }
  };

  const done = useCallback(() => {
    setSheet(null);
    setBusy(null);
  }, []);

  // A user who may not read encounters has nothing to print, and the page says so elsewhere.
  if (!saved.data?.length && (!saved.error || isPermissionDenied(saved.error))) return null;
  const records = saved.data ?? [];
  return (
    <div className={styles.card}>
      <CardHeader title={t('printLetters', 'Print a saved document')}>{null}</CardHeader>
      {saved.error && !isPermissionDenied(saved.error) && (
        <InlineNotification
          kind="error" lowContrast hideCloseButton
          title={t('printListFailed', 'The list of saved referrals and discharge summaries could not be loaded')}
        />
      )}
      <ul>
        {(showAll ? records : records.slice(0, FEW)).map((record) => {
          const name = `${titles[record.kind]}, ${format.date(new Date(record.encounterDatetime))}`;
          return (
            <li key={record.uuid}>
              <span>{name}</span>
              <Button
                kind="ghost" size="sm" renderIcon={PrinterIcon} disabled={busy !== null}
                aria-label={t('printThis', 'Print: {{name}}', { name, interpolation: { escapeValue: false } })}
                onClick={() => print(record)}
              >
                {busy === record.uuid ? t('printPreparing', 'Preparing…') : t('print', 'Print')}
              </Button>
            </li>
          );
        })}
      </ul>
      {!showAll && records.length > FEW && (
        <Button kind="ghost" size="sm" onClick={() => setShowAll(true)}>
          {t('printShowAll', 'Show all ({{total}})', { total: records.length })}
        </Button>
      )}
      {sheet && (
        <PrintFrame onDone={done}>
          <PrintedLetter {...sheet} canNumberPages={canNumberPages()} t={t} />
        </PrintFrame>
      )}
    </div>
  );
};

export default PrintLetters;
