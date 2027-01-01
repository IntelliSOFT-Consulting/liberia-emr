import React from 'react';
import useSWR from 'swr';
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
import { ConfigurableLink, formatDatetime, openmrsFetch, parseDate, restBaseUrl } from '@openmrs/esm-framework';
import styles from '../open-referrals/open-referrals.scss';

/** ImagingController in modules/liberiaemr. It sends every open request in one answer, emergencies first and then the oldest. */
export const openImagingUrl = `${restBaseUrl}/liberiaemr/imaging/open`;

export interface OpenImaging {
  uuid: string;
  patientUuid: string;
  name: string | null;
  identifier: string | null;
  deceased: boolean;
  requestedAt: string;
  status: 'REQUESTED' | 'DONE';
  urgency: 'EMERGENCY' | 'ROUTINE';
  /** Its examination and answers are hidden from this user (ADR 0016). */
  hidden?: boolean;
  examination?: { display: string };
  xray?: boolean;
  side?: { display: string } | null;
  pregnancy?: { display: string } | null;
}

type Failure = Error & { response?: { status?: number } };

/** Imaging requests that wait for an examination or a report (docs/metadata-specs/radiology.md, section 3). */
const OpenImagingList: React.FC = () => {
  const { t } = useTranslation();
  const { data, error } = useSWR<{ data: { available: boolean; results?: Array<OpenImaging> } }, Failure>(openImagingUrl, openmrsFetch, {
    refreshInterval: 60_000,
  });
  const isDenied = [401, 403].includes(error?.response?.status);
  const rows = isDenied ? [] : data?.data.results ?? [];
  return (
    <main className={styles.container}>
      <h1 className={styles.heading}>{t('openImaging', 'Imaging requests')}</h1>
      <p className={styles.explainer}>
        {t('openImagingExplainer', 'Requests that wait for an examination or a report, emergencies first and then the oldest. Open the client to record one.')}
      </p>
      {error && (
        <InlineNotification
          kind={isDenied ? 'warning' : 'error'}
          lowContrast
          hideCloseButton
          title={
            isDenied
              ? t('openImagingNotPermitted', 'You do not have permission to see imaging requests')
              : t('openImagingLoadError', 'The list could not be read. Requests can be missing here. Reload the page. If it fails again, contact ICT.')
          }
        />
      )}
      {!data && !error && <InlineLoading description={t('openImagingLoading', 'Loading imaging requests...')} />}
      {data?.data.available === false && (
        <InlineNotification
          kind="info"
          lowContrast
          hideCloseButton
          title={t('openImagingFacilityOnly', 'Each facility keeps its own list of imaging requests')}
        />
      )}
      {data?.data.available && !error && rows.length === 0 && (
        <Tile className={styles.empty}>{t('noOpenImaging', 'No imaging request is open')}</Tile>
      )}
      {rows.length > 0 && (
        <TableContainer>
          <Table size="lg" aria-label={t('openImaging', 'Imaging requests')}>
            <TableHead>
              <TableRow>
                <TableHeader>{t('client', 'Client')}</TableHeader>
                <TableHeader>{t('identifier', 'Identifier')}</TableHeader>
                <TableHeader>{t('urgency', 'Urgency')}</TableHeader>
                <TableHeader>{t('examination', 'Examination')}</TableHeader>
                <TableHeader>{t('possiblePregnancy', 'Possible pregnancy')}</TableHeader>
                <TableHeader>{t('requestedOn', 'Requested')}</TableHeader>
                <TableHeader>{t('waitsFor', 'Waits for')}</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {rows.map((row) => (
                <TableRow key={row.uuid}>
                  <TableCell>
                    <ConfigurableLink to={`\${openmrsSpaBase}/patient/${row.patientUuid}/chart/imaging`}>
                      {row.name || t('openChart', 'Open chart')}
                    </ConfigurableLink>{' '}
                    {row.deceased ? <Tag type="outline">{t('deceased', 'Deceased')}</Tag> : null}
                  </TableCell>
                  <TableCell>{row.identifier ?? '-'}</TableCell>
                  <TableCell>
                    {row.urgency === 'EMERGENCY' ? (
                      <Tag type="red">{t('urgencyEmergency', 'Emergency')}</Tag>
                    ) : (
                      <Tag type="gray">{t('urgencyRoutine', 'Routine')}</Tag>
                    )}
                  </TableCell>
                  <TableCell>
                    {row.hidden
                      ? t('hiddenSensitive', 'Hidden: sensitive')
                      : [row.examination?.display, row.side?.display].filter(Boolean).join(', ')}
                  </TableCell>
                  <TableCell>
                    {row.hidden
                      ? t('hiddenSensitive', 'Hidden: sensitive')
                      : row.xray
                        ? row.pregnancy?.display ?? t('notAsked', 'Not asked')
                        : '-'}
                  </TableCell>
                  <TableCell>{formatDatetime(parseDate(row.requestedAt), { noToday: true })}</TableCell>
                  <TableCell>{row.status === 'DONE' ? t('waitsReport', 'Report') : t('examination', 'Examination')}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      )}
    </main>
  );
};

export default OpenImagingList;
