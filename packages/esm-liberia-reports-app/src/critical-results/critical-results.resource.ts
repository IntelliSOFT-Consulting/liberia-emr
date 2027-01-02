import useSWR from 'swr';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';

/**
 * CriticalResultsController in modules/liberiaemr. It sends every alert that waits for this user in one answer, the longest open
 * first, and `enabled: false` while the alerts are switched off and at central.
 */
export const criticalResultsUrl = `${restBaseUrl}/liberiaemr/criticalresults/open`;

export interface CriticalResult {
  uuid: string;
  patientUuid: string;
  name: string | null;
  identifier: string | null;
  deceased: boolean;
  since: string;
  orderedBy: string | null;
  overdue: boolean;
  /** Hidden from this user (ADR 0016). */
  hidden?: boolean;
  test?: string;
  value?: number | string | null;
  units?: string | null;
  level?: 'LOW' | 'HIGH';
}

export interface CriticalResultsAnswer {
  enabled: boolean;
  /** A setting that cannot be used, for the administrator. */
  problem?: string;
  results?: Array<CriticalResult>;
}

export type CriticalResultsError = Error & { response?: { status?: number } };

export function useCriticalResults(asks = true) {
  const { data, error } = useSWR<{ data: CriticalResultsAnswer }, CriticalResultsError>(asks ? criticalResultsUrl : null, openmrsFetch, {
    refreshInterval: (latest) => (latest?.data.enabled ? 60_000 : 0),
  });
  return { answer: data?.data, error };
}
