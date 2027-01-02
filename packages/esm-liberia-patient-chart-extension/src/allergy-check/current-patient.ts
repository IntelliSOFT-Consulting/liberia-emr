import { useSyncExternalStore } from 'react';

/**
 * The client of the order basket. The slots at a medicine do not say whose it is, and outside the chart the address does
 * not either. Two other slots of the same pages do, so an extension there notes it.
 */
let current: string | null = null;
const listeners = new Set<() => void>();

export function setCurrentPatient(patient: string | null | undefined) {
  if (!patient || patient === current) return;
  current = patient;
  listeners.forEach((listener) => listener());
}

const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
};

export const useCurrentPatient = () => useSyncExternalStore(subscribe, () => current);
