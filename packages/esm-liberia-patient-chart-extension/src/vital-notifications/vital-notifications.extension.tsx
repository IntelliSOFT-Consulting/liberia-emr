import React, { useCallback, useState } from 'react';
import { Button, InlineNotification, TextInput } from '@carbon/react';
import { openmrsFetch, PrinterIcon, restBaseUrl, showSnackbar, useConfig, useSession } from '@openmrs/esm-framework';
import { CardHeader } from '@openmrs/esm-patient-common-lib';
import { useTranslation } from 'react-i18next';
import useSWR from 'swr';
import { NotPrintable } from '../print-letters/load-letter';
import type { PrintLettersConfig } from '../print-letters/print-config';
import { canNumberPages, format, get, PrintFrame } from '../print-letters/print-frame';
import letterStyles from '../print-letters/print-letters.scss';
import { isPermissionDenied } from '../restricted-summary/permission';
import { endpoint, loadNotification, type NotificationList } from './load-notification';
import type { VitalNotificationsConfig } from './notification-config';
import PrintedNotification from './notification.component';
import { buildSheet, type NotifiedRecord, type Sheet } from './notification';
import styles from './vital-notifications.scss';

const LONGEST_REASON = 255;

interface Paper {
  sheet: Sheet;
  saved: NotifiedRecord;
}

/**
 * On the Visits page: the births and deaths that can be notified on paper (LE-709), each with its number and its prints.
 * The server lists only what this user may open, and records every print before the paper is made.
 */
const VitalNotifications: React.FC<{ patientUuid: string }> = ({ patientUuid }) => {
  const { t } = useTranslation();
  const { printLetters, vitalNotifications: config } = useConfig<{
    printLetters: PrintLettersConfig; vitalNotifications: VitalNotificationsConfig;
  }>();
  const session = useSession();
  const [busy, setBusy] = useState(false);
  /** The record that is about to be printed again. */
  const [again, setAgain] = useState<string | null>(null);
  const [reason, setReason] = useState('');
  const [paper, setPaper] = useState<Paper | null>(null);

  // The chart reads encounter addresses like this one again after a form is saved.
  const list = useSWR<NotificationList, Error>(
    patientUuid ? `${restBaseUrl}/encounter?patient=${patientUuid}&for=vital-notifications` : null,
    () => get<NotificationList>(`${restBaseUrl}/${endpoint}?patient=${encodeURIComponent(patientUuid)}`),
  );

  const print = async (record: NotifiedRecord, why: string) => {
    setBusy(true);
    try {
      const template = record.kind === 'BIRTH' ? config.birth : config.death;
      const sheet = buildSheet({
        ...(await loadNotification(record, patientUuid, config, restBaseUrl, get)),
        record, template, config, format,
        facilityTag: printLetters.healthFacilityTagUuid,
        words: {
          estimated: t('printEstimated', 'estimated'),
          dateOfRecord: t('notificationRecordDate', 'date of the record'),
          single: t('notificationSingle', 'Single'),
          babyOf: (order, of) => t('notificationBabyOf', 'Baby {{order}} of {{of}}', { order, of }),
          sexes: {
            M: t('printMale', 'Male'), F: t('printFemale', 'Female'), O: t('printOther', 'Other'), U: t('printUnknown', 'Unknown'),
          },
        },
      });
      // Only now: a print that cannot be made is not recorded. One that cannot be recorded is not made.
      const { data: saved } = await openmrsFetch<NotifiedRecord>(`${restBaseUrl}/${endpoint}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: { encounter: record.encounter, record: record.record, reason: why },
      });
      if (!saved.number) throw new Error('The server gave no number');
      setPaper({ sheet, saved });
      setAgain(null);
      setReason('');
    } catch (error) {
      setBusy(false);
      const status = (error as { response?: { status?: number } })?.response?.status;
      // Another user printed it in the meantime. The list now asks for a reason.
      if (status === 409) setAgain(record.record);
      showSnackbar({
        kind: 'error',
        title: t('printFailed', 'Nothing was printed'),
        subtitle:
          error instanceof NotPrintable && error.reason === 'valuesShown'
            ? t('printValuesShown', 'Sensitive values are being shown. Choose "Hide now" in the patient banner, then print.')
            : (error instanceof NotPrintable && error.reason === 'gone') || status === 404
              ? t('printGone', 'This record has been deleted.')
              : status === 409
                ? t('notificationPrintedBefore', 'It was printed before. Give the reason for printing it again.')
                : t('notificationNotRead', 'The record could not be read, or the print could not be recorded. Try again.'),
      });
    }
    list.mutate();
  };

  const done = useCallback(() => {
    setPaper(null);
    setBusy(false);
  }, []);

  const denied = isPermissionDenied(list.error);
  const { results = [], hidden, deathWithoutForm } = list.data ?? {};
  if (!results.length && !hidden && !deathWithoutForm && (!list.error || denied)) return null;
  const nameOf = (record: NotifiedRecord) => [
    record.kind === 'BIRTH' ? t('notificationBirth', 'Birth notification') : t('notificationDeath', 'Death notification'),
    record.of > 1 && t('notificationBabyOf', 'Baby {{order}} of {{of}}', { order: record.order, of: record.of }),
    format.date(new Date(record.date)),
  ].filter(Boolean).join(', ');

  return (
    <div className={letterStyles.card}>
      <CardHeader title={t('notifications', 'Birth and death notifications')}>{null}</CardHeader>
      {list.error && !denied && (
        <InlineNotification kind="error" lowContrast hideCloseButton title={t('notificationListFailed', 'The birth and death notifications could not be loaded')} />
      )}
      {hidden && (
        <InlineNotification kind="info" lowContrast hideCloseButton title={t('notificationHiddenRecord', 'A record is hidden as sensitive, so it cannot be printed here')} />
      )}
      {deathWithoutForm && (
        <InlineNotification kind="info" lowContrast hideCloseButton title={t('notificationNoForm', 'A death is recorded. Fill in the Death Notification form to print the notification')} />
      )}
      <ul>
        {results.map((record) => {
          const name = nameOf(record);
          const isAgain = again === record.record;
          return (
            <li key={record.record} className={styles.record}>
              <div className={styles.line}>
                <span>{name}</span>
                <Button
                  kind="ghost" size="sm" renderIcon={PrinterIcon} disabled={busy || isAgain}
                  aria-label={t('printThis', 'Print: {{name}}', { name, interpolation: { escapeValue: false } })}
                  onClick={() => (record.prints.length ? setAgain(record.record) : print(record, ''))}
                >
                  {record.prints.length ? t('notificationPrintAgain', 'Print again') : t('print', 'Print')}
                </Button>
              </div>
              {isAgain && (
                <form
                  className={styles.line}
                  onSubmit={(event) => {
                    event.preventDefault();
                    if (reason.trim() && !busy) print(record, reason.trim());
                  }}
                >
                  <TextInput
                    id={`reason-${record.record}`} size="sm" maxLength={LONGEST_REASON} value={reason}
                    labelText={t('notificationWhyAgain', 'Reason for printing it again')}
                    onChange={(event: React.ChangeEvent<HTMLInputElement>) => setReason(event.target.value)}
                  />
                  <Button type="submit" size="sm" disabled={busy || !reason.trim()}>{t('print', 'Print')}</Button>
                  <Button kind="ghost" size="sm" disabled={busy} onClick={() => { setAgain(null); setReason(''); }}>
                    {t('notificationCancel', 'Cancel')}
                  </Button>
                </form>
              )}
              {record.number && (
                <div className={styles.history}>
                  <p>{t('notificationNumber', 'Notification number')}: {record.number}</p>
                  <ol>
                    {record.prints.map((one, index) => (
                      <li key={index}>
                        {format.dateTime(new Date(one.date))}, {one.by}{one.reason ? `: ${one.reason}` : ''}
                      </li>
                    ))}
                  </ol>
                </div>
              )}
            </li>
          );
        })}
      </ul>
      {paper && (
        <PrintFrame onDone={done}>
          <PrintedNotification
            sheet={paper.sheet} number={paper.saved.number ?? ''} t={t} canNumberPages={canNumberPages()}
            reprint={paper.saved.prints.length > 1
              ? { count: paper.saved.prints.length - 1, reason: paper.saved.prints[paper.saved.prints.length - 1].reason ?? '' } : null}
            printedBy={session?.user?.person?.display || session?.user?.display || ''} printedAt={format.dateTime(new Date())}
          />
        </PrintFrame>
      )}
    </div>
  );
};

export default VitalNotifications;
