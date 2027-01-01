import React, { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  Button,
  InlineLoading,
  InlineNotification,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableHeader,
  TableRow,
  TextInput,
} from '@carbon/react';
import { type AuditLogError, statusOf } from './audit-log.resource';
import { formatDate, userLabel } from './audit-log.shared';
import { type OpenedFilters, type OpenedPage, searchOpened, type Way } from './opened-records.resource';
import styles from './audit-log.scss';

const PAGE_SIZE = 50;

/**
 * Who opened a client's record, and when (LE-717). Nothing is loaded until the reader searches: each search is written
 * to the audit log.
 */
const OpenedRecords: React.FC = () => {
  const { t } = useTranslation();
  const [draft, setDraft] = useState<OpenedFilters>({});
  const [filters, setFilters] = useState<OpenedFilters>({});
  const [page, setPage] = useState<OpenedPage | null>(null);
  const [error, setError] = useState<AuditLogError | null>(null);
  const [isLoading, setIsLoading] = useState(false);
  const latest = useRef(0);

  const load = async (wanted: OpenedFilters, startIndex: number) => {
    const request = ++latest.current;
    setIsLoading(true);
    setError(null);
    try {
      const found = await searchOpened(wanted, startIndex, PAGE_SIZE);
      if (request === latest.current) {
        setPage(found);
      }
    } catch (failure) {
      if (request === latest.current) {
        setPage(null);
        setError(failure as AuditLogError);
      }
    } finally {
      if (request === latest.current) {
        setIsLoading(false);
      }
    }
  };

  const search = (event: React.FormEvent) => {
    event.preventDefault();
    setFilters(draft);
    load(draft, 0);
  };

  const ways: Record<Way, string> = {
    PAGE: t('wayPage', 'Application page'),
    REST: t('wayRest', 'Server, REST'),
    FHIR: t('wayFhir', 'Server, FHIR'),
    EXPORT: t('wayExport', 'Export or print'),
    OLDER: t('wayOlder', 'Older page'),
  };
  const field = (name: keyof OpenedFilters) => ({
    id: `opened-${name}`,
    value: draft[name] ?? '',
    onChange: (event: React.ChangeEvent<HTMLInputElement>) => setDraft({ ...draft, [name]: event.target.value }),
  });
  const status = error ? statusOf(error) : undefined;

  return (
    <div className={styles.container}>
      <h3 className={styles.heading}>{t('openedRecords', 'Opened records')}</h3>
      <p className={styles.explainer}>
        {t(
          'openedExplainer',
          'Who opened a client’s record on this server, and when. One line covers what one user opened of one client in one sitting. Each search here is written to the audit log.',
        )}
      </p>
      <p className={styles.explainer} data-testid="opened-note">
        {t(
          'openedLeftOut',
          'Some kinds of records have lines of their own, which are shown only to a reader who may view such records. This note is the same for every client.',
        )}
      </p>

      <form className={styles.filters} onSubmit={search} aria-label={t('filters', 'Filters')}>
        <TextInput
          labelText={t('client', 'Client')}
          placeholder={t('clientPlaceholder', 'Whole identifier or UUID')}
          autoComplete="off"
          {...field('client')}
        />
        <TextInput labelText={t('user', 'User')} placeholder={t('userPlaceholder', 'Username or system ID')} {...field('user')} />
        <TextInput type="date" labelText={t('from', 'From')} {...field('from')} />
        <TextInput type="date" labelText={t('to', 'To')} {...field('to')} />
        <div className={styles.filterActions}>
          <Button type="submit" size="md" disabled={isLoading}>
            {t('search', 'Search')}
          </Button>
        </div>
      </form>

      {page && !page.writing ? (
        <InlineNotification
          kind="error"
          lowContrast
          hideCloseButton
          title={t('openedNotWritten', 'The latest lines may be missing')}
          subtitle={t('openedNotWrittenBody', 'The server cannot write this log at the moment. Contact ICT.')}
        />
      ) : null}
      {isLoading ? <InlineLoading description={t('loading', 'Loading…')} /> : null}
      {error ? (
        <InlineNotification
          kind={status === 403 || status === 401 ? 'warning' : 'error'}
          lowContrast
          hideCloseButton
          title={
            status === 403 || status === 401
              ? t('notPermitted', 'You cannot read the audit log')
              : t('openedLoadFailed', 'The opened records could not be loaded')
          }
          subtitle={error.responseBody?.error ?? error.message}
        />
      ) : null}

      {page && page.results.length === 0 ? (
        <p className={styles.empty}>{t('noOpened', 'No line can be shown for this search.')}</p>
      ) : null}
      {page && page.results.length > 0 ? (
        <TableContainer>
          <Table size="sm" useZebraStyles aria-label={t('openedRecords', 'Opened records')}>
            <TableHead>
              <TableRow>
                <TableHeader>{t('firstOpened', 'First')}</TableHeader>
                <TableHeader>{t('lastOpened', 'Last')}</TableHeader>
                <TableHeader>{t('user', 'User')}</TableHeader>
                <TableHeader>{t('rolesThen', 'Roles at that time')}</TableHeader>
                <TableHeader>{t('place', 'Location and facility')}</TableHeader>
                <TableHeader>{t('client', 'Client')}</TableHeader>
                <TableHeader>{t('record', 'Record')}</TableHeader>
                <TableHeader>{t('way', 'How')}</TableHeader>
                <TableHeader>{t('answers', 'Answers')}</TableHeader>
              </TableRow>
            </TableHead>
            <TableBody>
              {page.results.map((line) => (
                <TableRow key={line.uuid} data-testid="opened-row">
                  <TableCell>{formatDate(line.first)}</TableCell>
                  <TableCell>{formatDate(line.last)}</TableCell>
                  <TableCell>{userLabel(line, '')}</TableCell>
                  <TableCell>{line.roles}</TableCell>
                  <TableCell>{[line.location, line.facility].filter(Boolean).join(', ')}</TableCell>
                  <TableCell>{line.patientUuid}</TableCell>
                  <TableCell>
                    {line.encounterUuid ? `${line.record} (${line.encounterUuid})` : t('clientRecord', 'Client’s record')}
                  </TableCell>
                  <TableCell>{line.ways.map((way) => ways[way] ?? way).join(', ')}</TableCell>
                  <TableCell>{line.answers}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      ) : null}
      {page && (page.startIndex > 0 || page.hasMore) ? (
        <div className={styles.filterActions}>
          <Button
            kind="secondary"
            size="md"
            disabled={isLoading || page.startIndex === 0}
            onClick={() => load(filters, Math.max(0, page.startIndex - PAGE_SIZE))}
          >
            {t('newer', 'Newer')}
          </Button>
          <Button
            kind="secondary"
            size="md"
            disabled={isLoading || !page.hasMore}
            onClick={() => load(filters, page.startIndex + PAGE_SIZE)}
          >
            {t('older', 'Older')}
          </Button>
        </div>
      ) : null}
    </div>
  );
};

export default OpenedRecords;
