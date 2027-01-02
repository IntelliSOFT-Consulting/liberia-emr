/** Critical laboratory results (LE-720), without the screen. CriticalResults.java decides which there are and who confirms them. */
export interface CriticalResult {
  uuid: string;
  /** When it was saved. */
  since: string;
  orderedBy: string | null;
  overdue: boolean;
  mayConfirm?: boolean;
  seenBy?: string | null;
  seenAt?: string;
  /** Hidden from this user (ADR 0016): it has nothing of the following. */
  hidden?: boolean;
  test?: string;
  value?: number | string | null;
  units?: string | null;
  level?: 'LOW' | 'HIGH';
  limit?: number | null;
  time?: string;
}

export interface CriticalResults {
  /** False while the alerts are switched off. Then the pages show nothing. */
  enabled: boolean;
  /** A setting that cannot be used, for the administrator. */
  problem?: string;
  results?: CriticalResult[];
}

/** "6.5 g/dL" */
export const valueOf = ({ value, units }: CriticalResult): string =>
  [value, typeof value === 'number' ? units : null].filter((part) => part != null && part !== '').join(' ');

export const open = (data?: CriticalResults) => (data?.results ?? []).filter(({ seenAt }) => !seenAt);
export const confirmed = (data?: CriticalResults) => (data?.results ?? []).filter(({ seenAt }) => seenAt);
