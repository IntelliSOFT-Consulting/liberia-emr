import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import type { AuditUser } from './audit-log.resource';

/**
 * Who opened a client's record: ViewLogController in modules/liberiaemr. It needs Get Audit Logs, as the audit log does,
 * and each search is itself written to the audit log. So a search is sent once, when the reader asks for it, and never
 * repeated in the background. The filters go in the body, because addresses are kept by the web server.
 */
export const searchUrl = `${restBaseUrl}/liberiaemr/viewlog/search`;

export type Way = 'PAGE' | 'REST' | 'FHIR' | 'EXPORT' | 'OLDER';

export interface OpenedRecord {
  uuid: string;
  user: AuditUser;
  patientUuid: string;
  /** Only for a record of a module with its own view privilege, and only for a reader who holds it. */
  encounterUuid: string | null;
  record: string | null;
  module: string | null;
  roles: string;
  location: string | null;
  facility: string | null;
  ways: Array<Way>;
  answers: number;
  first: string;
  last: string;
}

export interface OpenedPage {
  startIndex: number;
  limit: number;
  hasMore: boolean;
  /** False while the server cannot write this log. */
  writing: boolean;
  results: Array<OpenedRecord>;
}

export interface OpenedFilters {
  client?: string;
  user?: string;
  /** yyyy-MM-dd, inclusive */
  from?: string;
  /** yyyy-MM-dd, inclusive */
  to?: string;
}

export async function searchOpened(filters: OpenedFilters, startIndex: number, limit: number): Promise<OpenedPage> {
  const { data } = await openmrsFetch<OpenedPage>(searchUrl, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: { ...filters, startIndex, limit },
  });
  return data;
}
