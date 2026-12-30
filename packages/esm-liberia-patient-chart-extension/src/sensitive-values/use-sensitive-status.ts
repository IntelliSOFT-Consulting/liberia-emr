import { useEffect, useState } from 'react';
import { getGlobalStore, openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';
import { endpoint, RevealWatch, type SensitiveStatus } from './sensitive-values';

const url = `${restBaseUrl}/${endpoint}`;

export function useSensitiveStatus(patientUuid: string): SensitiveStatus | null {
  const [status, setStatus] = useState<SensitiveStatus | null>(null);
  useEffect(() => {
    const controller = new AbortController();
    setStatus(null);
    openmrsFetch<SensitiveStatus>(`${url}?patient=${encodeURIComponent(patientUuid)}`, { signal: controller.signal })
      .then(({ data }) => setStatus(data))
      // The server hides values whether or not this control is there.
      .catch(() => undefined);
    return () => controller.abort();
  }, [patientUuid]);
  return status;
}

export function hasOpenWorkspace(): boolean {
  const store = getGlobalStore<{ openedWindows?: unknown[] }>('workspace2', { openedWindows: [] });
  return Boolean(store.getState().openedWindows?.length);
}

let current: RevealWatch | null = null;

/** One reveal at a time, as on the server. It outlives the banner, which goes before the address changes. */
export function watchReveal(patientUuid: string, secondsLeft: number): RevealWatch {
  if (current && !current.ended) return current;
  const watch = new RevealWatch(patientUuid, Date.now() + secondsLeft * 1000, {
    pathname: () => window.location.pathname,
    end: () => openmrsFetch(url, { method: 'DELETE', keepalive: true } as Parameters<typeof openmrsFetch>[1]),
    reload: () => window.location.reload(),
    hasOpenForm: hasOpenWorkspace,
    now: () => Date.now(),
  });
  current = watch;
  const timer = window.setInterval(() => (watch.ended ? stop() : watch.tick()), 1000);
  const navigated = () => watch.navigated();
  const left = () => watch.left();
  window.addEventListener('single-spa:routing-event', navigated);
  window.addEventListener('pagehide', left);
  function stop() {
    window.clearInterval(timer);
    window.removeEventListener('single-spa:routing-event', navigated);
    window.removeEventListener('pagehide', left);
  }
  return watch;
}

/** Shows the values and loads the page again, so that every screen reads them. */
export async function showSensitiveValues(patientUuid: string) {
  await openmrsFetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: { patient: patientUuid },
  });
  window.location.reload();
}
