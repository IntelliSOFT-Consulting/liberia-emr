import useSWR from 'swr';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';

/**
 * The overdue antenatal contacts endpoint in modules/liberiaemr (OverdueAntenatalController). The server
 * decides who may read it and answers 403 to anyone else; at central it answers available: false.
 */
export const overdueAntenatalUrl = `${restBaseUrl}/liberiaemr/overdueantenatal`;

export type SortDirection = 'asc' | 'desc';

export interface FollowupAttempt {
  /** yyyy-MM-dd */
  date: string;
  method: 'PHONE' | 'HOME_VISIT' | 'MESSAGE' | null;
  reached: boolean | null;
  /** A result that closes the follow-up takes the woman off the list, so it is never sent. */
  result: 'REBOOKED' | 'HANDED_OVER' | 'TRY_AGAIN' | null;
}

export interface OverdueWoman {
  patientUuid: string;
  name: string;
  identifier: string | null;
  phone: string | null;
  /** yyyy-MM-dd */
  dueDate: string;
  daysOverdue: number;
  /** yyyy-MM-dd */
  lastContactDate: string;
  attempts: number;
  lastAttempt: FollowupAttempt | null;
}

export interface OverdueAntenatalPage {
  available: boolean;
  totalCount?: number;
  /** Women with an open pregnancy and no return date to go by. */
  withoutDate?: number;
  /** The form that records an attempt. Null when this server does not offer it. */
  attemptForm?: { uuid: string; name: string } | null;
  results?: Array<OverdueWoman>;
}

export type OverdueAntenatalError = Error & { response?: { status?: number } };

export function useOverdueAntenatal(direction: SortDirection, startIndex: number, limit: number) {
  const { data, error, isLoading, mutate } = useSWR<{ data: OverdueAntenatalPage }, OverdueAntenatalError>(
    `${overdueAntenatalUrl}?direction=${direction}&startIndex=${startIndex}&limit=${limit}`,
    openmrsFetch,
    { keepPreviousData: true },
  );
  return { page: data?.data, error, isLoading, mutate };
}
