import React, { useState } from 'react';
import { Button, InlineNotification, Tag } from '@carbon/react';
import { useTranslation } from 'react-i18next';
import { type Saved } from '../medication-chart/medication-chart.ts';
import { type ImagingPage, type ImagingRequest, type Result, type Status } from './imaging.ts';
import { Asked, line, RequestForm, ResultForm, when } from './imaging-forms.component.tsx';
import styles from './imaging.scss';

const ResultView: React.FC<{ result: Result }> = ({ result }) => {
  const { t } = useTranslation();
  const rows: Array<[string, string | null | undefined]> = [
    [t('imagingReason', 'Reason'), result.reason],
    [t('examinationTime', 'Examination'), result.outcome === 'DONE' ? when(result.time) : null],
    [t('imagingFindings', 'Findings'), result.findings],
    [t('imagingConclusion', 'Conclusion'), result.conclusion],
    [t('imagingLimits', 'Limits of the examination'), result.limits ?? (result.findings ? t('limitsNotStated', 'None stated') : null)],
    [t('imagingReporter', 'Reported by'), line(result.reporter, when(result.reportedAt))],
    [t('filmPlace', 'Where the film is kept'), result.filmPlace],
    [t('imagingRecorded', 'Recorded by'), line(result.recordedBy, when(result.recordedAt))],
  ];
  return (
    <dl className={styles.result}>
      {rows.filter(([, text]) => text).map(([label, text]) => (
        <div key={label}>
          <dt>{label}</dt>
          <dd>{text}</dd>
        </div>
      ))}
    </dl>
  );
};

export type Open = { form: 'request' } | { form: 'result' | 'cancel'; request: ImagingRequest };

interface ImagingProps {
  page: ImagingPage;
  save: (path: string, body: object) => Promise<Saved>;
  initialOpen?: Open | null;
}

const Imaging: React.FC<ImagingProps> = ({ page, save, initialOpen = null }) => {
  const { t } = useTranslation();
  const [open, setOpen] = useState<Open | null>(initialOpen);
  const statuses: Record<Status, string> = {
    REQUESTED: t('imagingRequested', 'Requested'),
    DONE: t('imagingDone', 'Done, no report yet'),
    REPORTED: t('reportReady', 'Report ready'),
    NOT_DONE: t('imagingNotDone', 'Not done'),
    CANCELLED: t('imagingCancelled', 'Cancelled'),
  };
  const actions: Partial<Record<Status, string>> = {
    REQUESTED: t('recordExamination', 'Record examination'),
    DONE: t('writeReport', 'Write report'),
    REPORTED: t('correctReport', 'Correct report'),
    NOT_DONE: t('correct', 'Correct'),
  };

  if (open) {
    const common = { save, onClose: () => setOpen(null) };
    return (
      <div className={styles.page}>
        {open.form === 'request' ? (
          <RequestForm page={page} {...common} />
        ) : (
          <ResultForm request={open.request} cancels={open.form === 'cancel'} now={new Date(page.now)} {...common} />
        )}
      </div>
    );
  }
  return (
    <div className={styles.page}>
      <div className={styles.row}>
        <h2 className={styles.title}>{t('imaging', 'Imaging')}</h2>
        {page.mayRequest && page.hasVisit && (
          <Button size="sm" onClick={() => setOpen({ form: 'request' })}>{t('requestImaging', 'Request imaging')}</Button>
        )}
      </div>
      {page.mayRequest && !page.hasVisit && (
        <InlineNotification kind="info" lowContrast hideCloseButton title={t('imagingNeedsVisit', 'Start a visit to request imaging.')} />
      )}
      {page.requests.length === 0 && <p>{t('noImaging', 'No imaging is requested.')}</p>}
      <ul className={styles.list}>
        {page.requests.map((request) => {
          const { uuid, status, hidden, result, earlier = [] } = request;
          const name = `${request.examination?.display}, ${when(request.requestedAt)}`;
          return (
            <li key={uuid} className={styles.request}>
              <Tag type={status === 'REPORTED' ? 'green' : 'outline'}>{statuses[status]}</Tag>
              <Asked request={request} />
              {result && <ResultView result={result} />}
              {earlier.length > 0 && (
                <details>
                  <summary>{t('earlierVersions', 'Earlier versions ({{count}})', { count: earlier.length })}</summary>
                  {earlier.map((version) => (
                    <div key={version.uuid} className={styles.earlier}>
                      <p>{t('changedBecause', 'Changed: {{why}}', { why: line(version.why, version.changedBy, when(version.changedAt)) })}</p>
                      <ResultView result={version} />
                    </div>
                  ))}
                </details>
              )}
              {!hidden && (
                <div className={styles.row}>
                  {page.mayReport && actions[status] && (
                    <Button kind="tertiary" size="sm" aria-label={`${actions[status]}: ${name}`} onClick={() => setOpen({ form: 'result', request })}>
                      {actions[status]}
                    </Button>
                  )}
                  {page.mayRequest && status === 'REQUESTED' && (
                    <Button kind="ghost" size="sm" aria-label={`${t('cancelRequest', 'Cancel request')}: ${name}`} onClick={() => setOpen({ form: 'cancel', request })}>
                      {t('cancelRequest', 'Cancel request')}
                    </Button>
                  )}
                </div>
              )}
            </li>
          );
        })}
      </ul>
    </div>
  );
};

export default Imaging;
