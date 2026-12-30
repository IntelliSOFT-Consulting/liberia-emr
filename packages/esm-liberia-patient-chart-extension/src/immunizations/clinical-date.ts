import { addDateOffset } from './eligibility.ts';

/** Date-only values stay date-only. Timestamps are instants in Africa/Monrovia. */
export function clinicalDate(value: string): string {
  if (typeof value !== 'string' || !value) throw new Error('Missing clinical date');
  if (/^\d{4}-\d{2}-\d{2}$/.test(value)) return addDateOffset(value, { value: 0, unit: 'days' });
  if (!/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d+)?(Z|[+-]\d{2}:?\d{2})$/.test(value)) {
    throw new Error('A complete date or timestamp with timezone is required');
  }
  addDateOffset(value.slice(0, 10), { value: 0, unit: 'days' });
  const instant = new Date(value.replace(/([+-]\d{2})(\d{2})$/, '$1:$2'));
  if (!Number.isFinite(instant.getTime())) throw new Error('Invalid timestamp');
  const parts = new Intl.DateTimeFormat('en-US', {
    timeZone: 'Africa/Monrovia', year: 'numeric', month: '2-digit', day: '2-digit',
  }).formatToParts(instant);
  const part = (type: string) => parts.find((item) => item.type === type)?.value;
  const year = part('year');
  const month = part('month');
  const day = part('day');
  if (!year || !month || !day) throw new Error('Invalid timestamp');
  return addDateOffset(`${year}-${month}-${day}`, { value: 0, unit: 'days' });
}

/**
 * A date as a form question or the patient record gives it, as text for the readers of clinical dates.
 * The form engine holds a date question as a Date. That is the calendar day the user sees, so it is read
 * in the browser's own time zone. Text passes through. Anything else, or a Date that cannot be read, is
 * '', which no reader accepts.
 */
export function formDateText(value: unknown): string {
  if (typeof value === 'string') return value;
  if (!(value instanceof Date) || Number.isNaN(value.getTime())) return '';
  const year = String(value.getFullYear()).padStart(4, '0');
  const month = String(value.getMonth() + 1).padStart(2, '0');
  const day = String(value.getDate()).padStart(2, '0');
  return `${year}-${month}-${day}`;
}
