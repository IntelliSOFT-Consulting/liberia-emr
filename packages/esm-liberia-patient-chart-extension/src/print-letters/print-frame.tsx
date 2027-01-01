/** What everything that we print from the chart shares: the frame, how dates are written, and how the server is read. */
import React, { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { age, formatDate, formatDatetime, openmrsFetch } from '@openmrs/esm-framework';
import type { DateFormat } from './letter';
import type { Get } from './load-letter';
import styles from './print-letters.scss';

export const get: Get = async <T,>(url: string) => (await openmrsFetch<T>(url)).data;

export const format: DateFormat = {
  date: (value) => formatDate(value, { noToday: true, time: false }),
  dateTime: (value) => formatDatetime(value, { noToday: true }),
  age: (birthDate, on) => age(birthDate, on),
};

/** Margin boxes, which hold the page numbers, are in Chrome and Edge 131 and later. */
export const canNumberPages = () => 'CSSMarginRule' in window;

/** Prints its children from a frame that nobody sees, as the identifier sticker does. The page stays as it is. */
export const PrintFrame: React.FC<{ onDone: () => void; children: React.ReactNode }> = ({ onDone, children }) => {
  const [page, setPage] = useState<Window | null>(null);

  useEffect(() => {
    if (!page) return;
    page.document.documentElement.lang = document.documentElement.lang || 'en';
    page.addEventListener('afterprint', onDone, { once: true });
    page.focus();
    // Most browsers wait here until the user has printed or cancelled.
    page.print();
    return () => page.removeEventListener('afterprint', onDone);
  }, [page, onDone]);

  return createPortal(
    <>
      <iframe
        className={styles.frame} title="print" aria-hidden tabIndex={-1}
        srcDoc="<!doctype html>" onLoad={(event) => setPage(event.currentTarget.contentWindow)}
      />
      {page && createPortal(children, page.document.body)}
    </>,
    document.body,
  );
};
