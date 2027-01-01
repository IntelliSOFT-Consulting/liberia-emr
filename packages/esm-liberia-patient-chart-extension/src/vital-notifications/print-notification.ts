import { NotPrintable } from '../print-letters/load-letter.ts';
import type { NotificationList } from './load-notification.ts';
import type { NotifiedRecord, Sheet } from './notification.ts';

export interface Paper {
  sheet: Sheet;
  saved: NotifiedRecord;
}

/** The print was recorded, and the paper could not be made. */
export class RecordedOnly extends Error {}

/**
 * Makes the paper from what the server holds after the print was recorded. What the card showed can be old: somebody else
 * may have corrected the record, or added the second twin, in the meantime.
 */
export async function printNotification(record: NotifiedRecord, { list, make, send }: {
  list: () => Promise<NotificationList>;
  /** Reads the record and fills the layout. */
  make: (record: NotifiedRecord, list: NotificationList) => Promise<Sheet>;
  /** Records the print. */
  send: (record: NotifiedRecord) => Promise<NotifiedRecord>;
}): Promise<Paper> {
  const read = async (wanted: NotifiedRecord) => {
    const now = await list();
    // A corrected record has another uuid. Its number does not change.
    const found = now.results?.find((one) => one.valid && one.encounter === wanted.encounter
      && (one.record === wanted.record || (wanted.number !== null && one.number === wanted.number)));
    if (!found) throw new NotPrintable('gone');
    return { found, sheet: await make(found, now) };
  };
  // First once without recording: a print that cannot be made is not recorded.
  const before = await read(record);
  const saved = await send(before.found);
  if (!saved.number) throw new Error('The server gave no number');
  for (let attempt = 1; ; attempt++) {
    try {
      const { found, sheet } = await read(saved);
      if (found.number !== saved.number) throw new Error('The server gave another number');
      // The prints up to this one: another user may have printed it since.
      return { sheet, saved };
    } catch (error) {
      if (attempt === 2) {
        console.error('The print was recorded and not made', error);
        throw new RecordedOnly();
      }
    }
  }
}
