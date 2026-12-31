import React, { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Button,
  InlineLoading,
  InlineNotification,
  Pagination,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableHeader,
  TableRow,
  Tile,
} from '@carbon/react';
import { ConfigurableLink, formatDate, launchWorkspace2, parseDate } from '@openmrs/esm-framework';
import {
  type FollowupAttempt,
  type OverdueAntenatalError,
  type OverdueWoman,
  type SortDirection,
  useOverdueAntenatal,
} from './overdue-antenatal.resource';
import styles from './overdue-antenatal.scss';

const PAGE_SIZES = [10, 20, 50, 100];

/** The patient forms app's form for use outside the chart, registered in routes.json. */
export const ATTEMPT_WORKSPACE = 'overdue-antenatal-attempt-workspace';

const day = (date: string) => formatDate(parseDate(date), { time: false, noToday: true });

const noVisit = () => {};

function ErrorNotice({ error }: { error: OverdueAntenatalError }) {
  const { t } = useTranslation();
  const status = error.response?.status;
  if (status === 401 || status === 403) {
    return (
      <InlineNotification
        kind="warning"
        lowContrast
        hideCloseButton
        title={t('overdueAntenatalNotPermitted', 'You do not have permission to see antenatal records')}
      />
    );
  }
  return (
    <InlineNotification
      kind="error"
      lowContrast
      hideCloseButton
      title={t('overdueAntenatalLoadError', 'Overdue antenatal contacts could not be loaded')}
      subtitle={
        status === 503
          ? t('overdueAntenatalNotConfigured', 'This server does not know which facility it is. Contact ICT.')
          : t('overdueAntenatalTryLater', 'Reload the page. If it fails again, contact ICT.')
      }
    />
  );
}

function LastAttempt({ attempt, attempts }: { attempt: FollowupAttempt | null; attempts: number }) {
  const { t } = useTranslation();
  if (!attempt) {
    return <>{t('noAttempt', 'None')}</>;
  }
  const method = {
    PHONE: t('methodPhone', 'phone call'),
    HOME_VISIT: t('methodHomeVisit', 'home visit'),
    MESSAGE: t('methodMessage', 'message'),
  }[attempt.method];
  const result = {
    REBOOKED: t('resultRebooked', 'Re-booked'),
    HANDED_OVER: t('resultHandedOver', 'Handed over to the CHW'),
    TRY_AGAIN: t('resultTryAgain', 'Another attempt needed'),
  }[attempt.result];
  const reached =
    attempt.reached === null ? null : attempt.reached ? t('reached', 'reached') : t('notReached', 'not reached');
  return (
    <div className={styles.lines}>
      <div>
        {result ? <strong>{result}</strong> : null}
        {attempts > 1 ? ` (${t('attemptsMade', '{{count}} attempts', { count: attempts })})` : null}
      </div>
      <div>{[day(attempt.date), method, reached].filter(Boolean).join(', ')}</div>
    </div>
  );
}

/**
 * This facility's women with an open pregnancy whose next antenatal contact is overdue
 * (docs/metadata-specs/antenatal-followup.md, section 2). The server decides who is overdue, sorts and
 * pages. It sends no clinical answer, so none can be shown here.
 */
const OverdueAntenatal: React.FC = () => {
  const { t } = useTranslation();
  const [direction, setDirection] = useState<SortDirection>('desc');
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const { page: result, error, isLoading, mutate } = useOverdueAntenatal(direction, (page - 1) * pageSize, pageSize);
  const total = result?.totalCount ?? 0;
  const women = result?.results ?? [];
  const withoutDate = result?.withoutDate ?? 0;
  const attemptForm = result?.attemptForm;
  const lastPage = Math.max(1, Math.ceil(total / pageSize));

  // Women who left the list since the last look can leave this page past the end.
  useEffect(() => {
    if (result && page > lastPage) {
      setPage(lastPage);
    }
  }, [result, page, lastPage]);

  // No visit is passed on: a phone call is not an attendance. The title names her, because the form does not.
  const recordAttempt = (woman: OverdueWoman) =>
    launchWorkspace2(
      ATTEMPT_WORKSPACE,
      {
        form: { ...attemptForm, display: `${attemptForm.name}: ${woman.name}` },
        encounterUuid: '',
        handlePostResponse: () => mutate(),
      },
      { patientUuid: woman.patientUuid, patient: null, visitContext: null, mutateVisitContext: noVisit },
    );

  let content: React.ReactNode;
  if (error) {
    content = <ErrorNotice error={error} />;
  } else if (isLoading && !result) {
    content = <InlineLoading description={t('overdueAntenatalLoading', 'Loading overdue antenatal contacts...')} />;
  } else if (result?.available === false) {
    content = (
      <InlineNotification
        kind="info"
        lowContrast
        hideCloseButton
        title={t('overdueAntenatalFacilityOnly', 'Each facility keeps its own list of overdue antenatal contacts')}
        subtitle={t('overdueAntenatalFacilityOnlyBody', 'It is not shown on the national server.')}
      />
    );
  } else if (total === 0) {
    content = (
      <Tile className={styles.empty}>
        <p className={styles.emptyTitle}>{t('noOverdueAntenatal', 'No antenatal contact is overdue')}</p>
        <p>
          {t('noOverdueAntenatalBody', 'A woman is listed here from the day after the return date on her last antenatal form.')}
        </p>
      </Tile>
    );
  } else {
    content = (
      <>
        <TableContainer>
          <Table size="lg" aria-label={t('overdueAntenatal', 'Overdue antenatal contacts')}>
            <TableHead>
              <TableRow>
                <TableHeader>{t('clientAndIdentifier', 'Client and identifier')}</TableHeader>
                <TableHeader>{t('phone', 'Phone')}</TableHeader>
                <TableHeader>{t('dateDue', 'Date due')}</TableHeader>
                <TableHeader
                  isSortable
                  isSortHeader
                  sortDirection={direction === 'desc' ? 'DESC' : 'ASC'}
                  onClick={() => {
                    setDirection(direction === 'desc' ? 'asc' : 'desc');
                    setPage(1);
                  }}>
                  {t('daysOverdue', 'Days overdue')}
                </TableHeader>
                <TableHeader>{t('lastContact', 'Last contact')}</TableHeader>
                <TableHeader>{t('lastAttempt', 'Last follow-up attempt')}</TableHeader>
                {attemptForm ? <TableHeader aria-label={t('actions', 'Actions')} /> : null}
              </TableRow>
            </TableHead>
            <TableBody>
              {women.map((woman) => (
                <TableRow key={woman.patientUuid}>
                  <TableCell>
                    <div className={styles.lines}>
                      <ConfigurableLink to={`\${openmrsSpaBase}/patient/${woman.patientUuid}/chart/visits`}>
                        {woman.name || t('openChart', 'Open chart')}
                      </ConfigurableLink>
                      <div className={styles.nowrap}>{woman.identifier}</div>
                    </div>
                  </TableCell>
                  <TableCell className={styles.nowrap}>{woman.phone ?? '-'}</TableCell>
                  <TableCell className={styles.nowrap}>{day(woman.dueDate)}</TableCell>
                  <TableCell>{woman.daysOverdue}</TableCell>
                  <TableCell className={styles.nowrap}>{day(woman.lastContactDate)}</TableCell>
                  <TableCell>
                    <LastAttempt attempt={woman.lastAttempt} attempts={woman.attempts} />
                  </TableCell>
                  {attemptForm ? (
                    <TableCell>
                      <Button
                        kind="ghost"
                        size="sm"
                        className={styles.nowrap}
                        aria-label={t('recordAttemptFor', 'Record attempt for {{name}}', { name: woman.name })}
                        onClick={() => recordAttempt(woman)}>
                        {t('recordAttempt', 'Record attempt')}
                      </Button>
                    </TableCell>
                  ) : null}
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
        <Pagination
          page={Math.min(page, lastPage)}
          pageSize={pageSize}
          pageSizes={PAGE_SIZES}
          totalItems={total}
          onChange={({ page: nextPage, pageSize: nextSize }) => {
            setPage(nextSize === pageSize ? nextPage : 1);
            setPageSize(nextSize);
          }}
        />
      </>
    );
  }

  return (
    <main className={styles.container}>
      <h1 className={styles.heading}>{t('overdueAntenatal', 'Overdue antenatal contacts')}</h1>
      <p className={styles.explainer}>
        {t(
          'overdueAntenatalExplainer',
          'Pregnant women whose return date has passed with no antenatal contact since. Check the chart first, then call. Record every attempt here: no visit is started.',
        )}
      </p>
      {content}
      {!error && withoutDate > 0 ? (
        <InlineNotification
          className={styles.notice}
          kind="info"
          lowContrast
          hideCloseButton
          title={t('withoutReturnDate', 'Pregnant women with no return date recorded: {{count}}', { count: withoutDate })}
          subtitle={t('withoutReturnDateBody', 'They are not listed, because it is not known when their next contact is due.')}
        />
      ) : null}
    </main>
  );
};

export default OverdueAntenatal;
