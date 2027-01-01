import useSWR from 'swr';
import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';

/**
 * The takings endpoint in modules/liberiaemr (TakingsController). The server decides whose takings the user
 * may read, adds them up, and answers 403 to anyone else; at central it answers available: false.
 */
export const takingsUrl = `${restBaseUrl}/liberiaemr/takings`;

export interface Total {
  count: number;
  amount: number;
}

export interface TakingsRow {
  receiptNumber: string | null;
  /** yyyy-MM-dd HH:mm on the server's clock. Shown as sent: the browser's time zone plays no part. */
  time: string | null;
  cashPoint: string;
  cashierUuid: string;
  cashier: string;
  amount: number;
}

export interface Payment extends TakingsRow {
  uuid: string;
  /** The uuid of its bill. */
  bill: string;
  mode: string;
  reference: string | null;
  billAdjusted: boolean;
  /** On voided payments only. */
  voidedAt?: string | null;
  voidedBy?: string | null;
  voidReason?: string | null;
}

export interface Takings {
  available: true;
  date: string;
  today: string;
  readAt: string;
  scope: 'own' | 'all';
  /** Whether the user may cancel a payment. The server decides again when they do. */
  mayCancel: boolean;
  facility: string | null;
  currency: string;
  cashier: string | null;
  cashiers: Array<{ uuid: string; name: string }>;
  total: Total;
  groups: Array<Total & { cashPoint: string; cashierUuid: string; cashier: string; mode: string }>;
  byMode: Array<Total & { mode: string }>;
  byCashier: Array<Total & { cashierUuid: string; cashier: string }>;
  payments: Array<Payment>;
  voidedTotal: Total;
  voided: Array<Payment>;
  refundedTotal: Total;
  refunds: Array<TakingsRow>;
}

export type TakingsError = Error & { response?: { status?: number } };

/** Without a date the server answers for its own today. */
export function takingsQuery(date: string, cashier: string): string {
  const params = new URLSearchParams();
  if (date) {
    params.set('date', date);
  }
  if (cashier) {
    params.set('cashier', cashier);
  }
  const query = params.toString();
  return query ? `?${query}` : '';
}

/** The file link. The framework's makeUrl does this too, but its test mock does not provide it. */
export function exportUrl(date: string, cashier: string): string {
  const base: string = (window as { openmrsBase?: string }).openmrsBase ?? '/openmrs';
  return `${base.replace(/\/$/, '')}${takingsUrl}/export${takingsQuery(date, cashier)}`;
}

/** Voids the payment through the billing module, which also keeps the bill. */
export function cancelPayment({ bill, uuid }: Pick<Payment, 'bill' | 'uuid'>, reason: string) {
  return openmrsFetch(`${restBaseUrl}/billing/bill/${bill}/payment/${uuid}?${new URLSearchParams({ reason })}`, {
    method: 'DELETE',
  });
}

/** The user is part of the key, so the next person to sign in is never shown the last one's figures. */
export function useTakings(userUuid: string | undefined, date: string, cashier: string) {
  const { data, error, isLoading, isValidating, mutate } = useSWR<
    { data: Takings | { available: false } },
    TakingsError
  >(userUuid ? [`${takingsUrl}${takingsQuery(date, cashier)}`, userUuid] : null, ([url]: [string, string]) =>
    openmrsFetch(url),
  );
  return { answer: data?.data, error, isLoading, isValidating, mutate };
}
