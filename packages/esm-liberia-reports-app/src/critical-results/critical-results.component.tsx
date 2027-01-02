import React from 'react';
import { useTranslation } from 'react-i18next';
import {
  InlineLoading,
  InlineNotification,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableHeader,
  TableRow,
  Tag,
  Tile,
} from '@carbon/react';
import { ConfigurableLink, formatDatetime, parseDate } from '@openmrs/esm-framework';
import { useCriticalResults } from './critical-results.resource';
import styles from '../open-referrals/open-referrals.scss';

/** Critical laboratory results that wait for a confirmation (docs/metadata-specs/critical-results.md). They are confirmed in the chart. */
const CriticalResultsList: React.FC = () => {
  const { t } = useTranslation();
  const { answer, error } = useCriticalResults();
  const rows = answer?.results ?? [];
  return (
    <main className={styles.container}>
      <h1 className={styles.heading}>{t('criticalResults', 'Critical results')}</h1>
      <p className={styles.explainer}>
        {t(
          'criticalResultsExplainer',
          'Laboratory results outside their critical limits that nobody has confirmed: those you ordered, and for some roles those that were not confirmed in time. Open the client to confirm one.',
        )}
      </p>
      {error && (
        <InlineNotification kind="error" lowContrast hideCloseButton
          title={t('criticalResultsLoadError', 'The list could not be read. Results can be missing here. Reload the page. If it fails again, contact ICT.')} />
      )}
      {answer?.problem && <InlineNotification kind="warning" lowContrast hideCloseButton title={answer.problem} />}
      {!answer && !error && <InlineLoading description={t('criticalResultsLoading', 'Loading critical results...')} />}
      {answer?.enabled === false && (
        <InlineNotification kind="info" lowContrast hideCloseButton title={t('criticalResultsOff', 'There are no alerts for critical results here: they are switched off, or your role does not read laboratory results')} />
      )}
      {answer?.enabled && !error && rows.length === 0 && (
        <Tile className={styles.empty}>{t('noCriticalResults', 'No critical result waits for you')}</Tile>
      )}
      {rows.length > 0 && (
        <TableContainer>
          <Table size="lg" aria-label={t('criticalResults', 'Critical results')}>
            <TableHead>
              <TableRow>
                <TableHeader>{t('client', 'Client')}</TableHeader>
                <TableHeader>{t('identifier', 'Identifier')}</TableHeader>
                <TableHeader>{t('result', 'Result')}</TableHeader>
                <TableHeader>{t('orderedBy', 'Ordered by')}</TableHeader>
                <TableHeader>{t('resultSaved', 'Saved')}</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((row) => (
                <TableRow key={row.uuid}>
                  <TableCell>
                    <ConfigurableLink to={`\${openmrsSpaBase}/patient/${row.patientUuid}/chart`}>
                      {row.name || t('openChart', 'Open chart')}
                    </ConfigurableLink>{' '}
                    {row.deceased ? <Tag type="outline">{t('deceased', 'Deceased')}</Tag> : null}
                  </TableCell>
                  <TableCell>{row.identifier ?? '-'}</TableCell>
                  <TableCell>
                    {row.hidden ? (
                      t('hiddenSensitive', 'Hidden: sensitive')
                    ) : (
                      <>
                        {`${row.test}: ${[row.value, typeof row.value === 'number' ? row.units : null].filter((part) => part != null).join(' ')}`}{' '}
                        <Tag type="red">{row.level === 'LOW' ? t('criticallyLow', 'Critically low') : t('criticallyHigh', 'Critically high')}</Tag>
                      </>
                    )}
                  </TableCell>
                  <TableCell>{row.orderedBy ?? '-'}</TableCell>
                  <TableCell>
                    {formatDatetime(parseDate(row.since), { noToday: true })}{' '}
                    {row.overdue ? <Tag type="outline">{t('notInTime', 'Not confirmed in time')}</Tag> : null}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </main>
  );
};

export default CriticalResultsList;
