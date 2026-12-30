import React, { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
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
  Tag,
  Tile,
} from '@carbon/react';
import { ConfigurableLink, formatDate, parseDate } from '@openmrs/esm-framework';
import {
  type OpenReferral,
  type OpenReferralsError,
  type ReferralSort,
  type SortDirection,
  useOpenReferrals,
} from './open-referrals.resource';
import styles from './open-referrals.scss';

const PAGE_SIZES = [10, 20, 50, 100];

function ErrorNotice({ error }: { error: OpenReferralsError }) {
  const { t } = useTranslation();
  const status = error.response?.status;
  if (status === 401 || status === 403) {
    return (
      <InlineNotification
        kind="warning"
        lowContrast
        hideCloseButton
        title={t('openReferralsNotPermitted', 'You do not have permission to see referrals')}
      />
    );
  }
  return (
    <InlineNotification
      kind="error"
      lowContrast
      hideCloseButton
      title={t('openReferralsLoadError', 'Open referrals could not be loaded')}
      subtitle={
        status === 503
          ? t('openReferralsNotConfigured', 'This server does not know which facility it is. Contact ICT.')
          : t('openReferralsTryLater', 'Reload the page. If it fails again, contact ICT.')
      }
    />
  );
}

function Urgency({ value }: { value: OpenReferral['urgency'] }) {
  const { t } = useTranslation();
  if (value === 'EMERGENCY') {
    return <Tag type="red">{t('urgencyEmergency', 'Emergency')}</Tag>;
  }
  return value === 'ROUTINE' ? <Tag type="gray">{t('urgencyRoutine', 'Routine')}</Tag> : <>-</>;
}

/**
 * This facility's open referrals, one row for each referral (docs/metadata-specs/referral.md, section 3).
 * The server filters, sorts and pages. It sends no clinical text, so none can be shown here.
 */
const OpenReferrals: React.FC = () => {
  const { t } = useTranslation();
  const [sort, setSort] = useState<ReferralSort>('daysOpen');
  const [direction, setDirection] = useState<SortDirection>('desc');
  const [page, setPage] = useState(1);
  const [pageSize, setPageSize] = useState(20);
  const { page: result, error, isLoading } = useOpenReferrals(sort, direction, (page - 1) * pageSize, pageSize);
  const total = result?.totalCount ?? 0;
  const referrals = result?.results ?? [];
  const lastPage = Math.max(1, Math.ceil(total / pageSize));

  // Referrals closed since the last look can leave this page past the end.
  useEffect(() => {
    if (result && page > lastPage) {
      setPage(lastPage);
    }
  }, [result, page, lastPage]);

  const sortBy = (column: ReferralSort) => {
    setDirection(column === sort && direction === 'desc' ? 'asc' : 'desc');
    setSort(column);
    setPage(1);
  };

  const sortable = (column: ReferralSort, label: string) => (
    <TableHeader
      isSortable
      isSortHeader={sort === column}
      sortDirection={sort === column ? (direction === 'desc' ? 'DESC' : 'ASC') : 'NONE'}
      onClick={() => sortBy(column)}>
      {label}
    </TableHeader>
  );

  let content: React.ReactNode;
  if (error) {
    content = <ErrorNotice error={error} />;
  } else if (isLoading && !result) {
    content = <InlineLoading description={t('openReferralsLoading', 'Loading open referrals...')} />;
  } else if (result?.available === false) {
    content = (
      <InlineNotification
        kind="info"
        lowContrast
        hideCloseButton
        title={t('openReferralsFacilityOnly', 'Each facility keeps its own list of open referrals')}
        subtitle={t('openReferralsFacilityOnlyBody', 'It is not shown on the national server.')}
      />
    );
  } else if (total === 0) {
    content = (
      <Tile className={styles.empty}>
        <p className={styles.emptyTitle}>{t('noOpenReferrals', 'There are no open referrals')}</p>
        <p>
          {t('noOpenReferralsBody', 'A referral is listed here until its outcome and closing date are entered.')}
        </p>
      </Tile>
    );
  } else {
    content = (
      <>
        <TableContainer>
          <Table size="lg" aria-label={t('openReferrals', 'Open referrals')}>
            <TableHead>
              <TableRow>
                <TableHeader>{t('client', 'Client')}</TableHeader>
                <TableHeader>{t('identifier', 'Identifier')}</TableHeader>
                <TableHeader>{t('referralDate', 'Date of referral')}</TableHeader>
                {sortable('urgency', t('urgency', 'Urgency'))}
                <TableHeader>{t('receivingFacility', 'Receiving facility')}</TableHeader>
                {sortable('daysOpen', t('daysOpen', 'Days open'))}
              </TableRow>
            </TableHead>
            <TableBody>
              {referrals.map((referral) => (
                <TableRow key={referral.encounterUuid}>
                  <TableCell>
                    <ConfigurableLink to={`\${openmrsSpaBase}/patient/${referral.patientUuid}/chart/visits`}>
                      {referral.name || t('openChart', 'Open chart')}
                    </ConfigurableLink>
                    {' '}
                    {referral.deceased ? <Tag type="outline">{t('deceased', 'Deceased')}</Tag> : null}
                  </TableCell>
                  <TableCell>{referral.identifier ?? '-'}</TableCell>
                  <TableCell>{formatDate(parseDate(referral.referralDate), { time: false, noToday: true })}</TableCell>
                  <TableCell>
                    <Urgency value={referral.urgency} />
                  </TableCell>
                  <TableCell className={styles.destination}>{referral.destination ?? '-'}</TableCell>
                  <TableCell>{referral.daysOpen}</TableCell>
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
      <h1 className={styles.heading}>{t('openReferrals', 'Open referrals')}</h1>
      <p className={styles.explainer}>
        {t(
          'openReferralsExplainer',
          'Clients referred to another facility whose feedback is not complete. To add it, open the chart, find the Referral under All encounters and edit it.',
        )}
      </p>
      {content}
    </main>
  );
};

export default OpenReferrals;
