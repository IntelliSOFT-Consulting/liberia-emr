import React, { useState } from 'react';
import { Button, InlineNotification, Tag } from '@carbon/react';
import { formatDatetime } from '@openmrs/esm-framework';
import { useTranslation } from 'react-i18next';
import { type Saved } from '../medication-chart/medication-chart.ts';
import { hiddenText } from '../sensitive-values/sensitive-values.ts';
import { confirmed, open, valueOf, type CriticalResult, type CriticalResults } from './critical-results.ts';
import styles from './critical-results.scss';

const when = (date: string) => formatDatetime(new Date(date), { noToday: true });

const ResultLine: React.FC<{ result: CriticalResult }> = ({ result }) => {
  const { t } = useTranslation();
  if (result.hidden) return <strong>{hiddenText}</strong>;
  return (
    <>
      <strong>{result.test}: {valueOf(result)}</strong>{' '}
      <Tag size="sm" type="red">{result.level === 'LOW' ? t('criticallyLow', 'Critically low') : t('criticallyHigh', 'Critically high')}</Tag>
      {result.limit != null && (
        <span className={styles.quiet}>{t('criticalLimit', 'Limit: {{limit}}', { limit: valueOf({ ...result, value: result.limit }) })}</span>
      )}
    </>
  );
};

/** The alerts of this client that nobody confirmed. Above every page of the chart, and nothing at all when there are none. */
export const OpenResults: React.FC<{ data?: CriticalResults; failed?: boolean; confirm: (uuid: string) => Promise<Saved> }> = ({ data, failed, confirm }) => {
  const { t } = useTranslation();
  const [saving, setSaving] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const results = open(data);
  const submit = async (uuid: string) => {
    setSaving(uuid);
    setError(null);
    const saved = await confirm(uuid);
    setSaving(null);
    if (saved.result === 'refused') setError(saved.message || t('notConfirmed', 'This was not saved.'));
    else if (saved.result !== 'saved') setError(t('mayBeConfirmed', 'The server did not answer. Look whether the result is still listed here.'));
  };
  if (!results.length && !error && !failed) return null;
  return (
    <section aria-label={t('criticalResults', 'Critical laboratory results')} className={results.length ? styles.open : undefined}>
      {failed && (
        <InlineNotification kind="warning" lowContrast hideCloseButton
          title={t('criticalNotRead', 'Critical laboratory results could not be read. There may be one that is not shown here.')} />
      )}
      {results.length > 0 && <h2 className={styles.title}>{t('criticalResults', 'Critical laboratory results')}</h2>}
      <ul className={styles.list}>
        {results.map((result) => (
          <li key={result.uuid} className={styles.result}>
            <div>
              <ResultLine result={result} />
              <div>
                {[
                  t('resultSaved', 'Saved {{date}}', { date: when(result.since) }),
                  result.orderedBy && t('orderedBy', 'Ordered by {{name}}', { name: result.orderedBy }),
                  result.overdue ? t('notSeenInTime', 'Not confirmed in time') : t('notSeenYet', 'Not confirmed yet'),
                ].filter(Boolean).join(' · ')}
              </div>
            </div>
            {result.mayConfirm && !result.hidden && (
              <Button size="sm" disabled={saving !== null} aria-label={`${t('confirmSeen', 'I have seen this result')}: ${result.test}`} onClick={() => submit(result.uuid)}>
                {t('confirmSeen', 'I have seen this result')}
              </Button>
            )}
          </li>
        ))}
      </ul>
      {error && <InlineNotification kind="error" lowContrast hideCloseButton title={error} />}
    </section>
  );
};

/** Who confirmed which result, on the results page. Nothing when there are none. */
export const ConfirmedResults: React.FC<{ data?: CriticalResults }> = ({ data }) => {
  const { t } = useTranslation();
  const results = confirmed(data);
  if (!results.length) return null;
  return (
    <details className={styles.confirmed}>
      <summary>{t('confirmedResults', 'Critical results that were confirmed ({{count}})', { count: results.length })}</summary>
      <ul className={styles.list}>
        {results.map((result) => (
          <li key={result.uuid} className={styles.result}>
            <div>
              <ResultLine result={result} />
              <div>
                {t('seenBy', 'Seen by {{name}}, {{date}}. Saved {{saved}}.', {
                  name: result.seenBy ?? '-', date: when(result.seenAt ?? ''), saved: when(result.since),
                })}
              </div>
            </div>
          </li>
        ))}
      </ul>
    </details>
  );
};
