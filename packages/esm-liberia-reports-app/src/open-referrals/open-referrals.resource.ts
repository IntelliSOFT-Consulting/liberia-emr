import useSWR from 'swr';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';

/**
 * The open referrals endpoint in modules/liberiaemr (OpenReferralsController). The server decides who
 * may read it and answers 403 to anyone else; at central it answers available: false.
 */
export const openReferralsUrl = `${restBaseUrl}/liberiaemr/openreferrals`;

export type ReferralSort = 'daysOpen' | 'urgency';
export type SortDirection = 'asc' | 'desc';

export interface OpenReferral {
  encounterUuid: string;
  patientUuid: string;
  name: string;
  identifier: string | null;
  deceased: boolean;
  /** yyyy-MM-dd */
  referralDate: string;
  daysOpen: number;
  urgency: 'EMERGENCY' | 'ROUTINE' | null;
  destination: string | null;
}

export interface OpenReferralsPage {
  available: boolean;
  totalCount?: number;
  results?: Array<OpenReferral>;
}

export type OpenReferralsError = Error & { response?: { status?: number } };

export function useOpenReferrals(sort: ReferralSort, direction: SortDirection, startIndex: number, limit: number) {
  const { data, error, isLoading } = useSWR<{ data: OpenReferralsPage }, OpenReferralsError>(
    `${openReferralsUrl}?sort=${sort}&direction=${direction}&startIndex=${startIndex}&limit=${limit}`,
    openmrsFetch,
    { keepPreviousData: true },
  );
  return { page: data?.data, error, isLoading };
}
