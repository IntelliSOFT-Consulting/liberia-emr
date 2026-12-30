/**
 * Sensitive values (ADR 0016). The server decides and hides. This module only recognises the placeholder,
 * and says when a shown patient has to be hidden again. No value is ever kept here.
 */

/** What the server sends in place of a uuid. The same constants are in SensitiveJson.java. */
export const hiddenToken = 'hidden-sensitive-value';
export const hiddenText = 'Hidden: sensitive';

export const endpoint = 'liberiaemr/sensitivevalues';

export interface SensitiveStatus {
  enabled: boolean;
  permitted?: boolean;
  minutes?: number;
  secondsLeft?: number;
  /** Why the server hides every value, when its rules cannot be used. */
  problem?: string;
}

/**
 * Whether a response, or a part of one, holds the placeholder. A rule that decides from recorded answers
 * must treat this as "cannot tell", never as "none".
 */
export function holdsHiddenValue(payload: unknown): boolean {
  if (typeof payload === 'string') return payload === hiddenToken || payload.includes(hiddenText);
  if (Array.isArray(payload)) return payload.some(holdsHiddenValue);
  if (payload && typeof payload === 'object') return Object.values(payload).some(holdsHiddenValue);
  return false;
}

export type ControlState = 'none' | 'problem' | 'hidden' | 'canShow' | 'shown';

export function controlState(status: SensitiveStatus | null, secondsLeft: number): ControlState {
  if (!status?.enabled) return 'none';
  if (secondsLeft > 0) return 'shown';
  if (status.problem) return status.permitted ? 'canShow' : 'problem';
  return status.permitted ? 'canShow' : 'hidden';
}

export function clock(seconds: number): string {
  const left = Math.max(0, Math.ceil(seconds));
  return `${Math.floor(left / 60)}:${String(left % 60).padStart(2, '0')}`;
}

export function isChartOf(pathname: string, patientUuid: string): boolean {
  return new RegExp(`/patient/${patientUuid}/chart(/|$)`, 'i').test(pathname);
}

interface Browser {
  pathname: () => string;
  /** Asks the server to end the reveal. It must survive the page going away. */
  end: () => Promise<unknown>;
  reload: () => void;
  hasOpenForm: () => boolean;
  now: () => number;
}

/**
 * Follows one reveal to its end: the time is up, the user hides the values, the chart closes, or the page
 * goes away. Screens keep what they have read in several caches of their own, so the page is loaded again
 * each time. That is the one way to be sure that nothing shown is left in the browser.
 */
export class RevealWatch {
  private done = false;
  private readonly patientUuid: string;
  private readonly until: number;
  private readonly browser: Browser;

  constructor(patientUuid: string, until: number, browser: Browser) {
    this.patientUuid = patientUuid;
    this.until = until;
    this.browser = browser;
  }

  get ended() {
    return this.done;
  }

  secondsLeft() {
    return this.done ? 0 : Math.max(0, (this.until - this.browser.now()) / 1000);
  }

  /** Each second. An open form is not thrown away: the page waits for it, and the server refuses its save. */
  tick() {
    if (!this.done && this.secondsLeft() <= 0 && !this.browser.hasOpenForm()) void this.hide();
  }

  /** After each change of address. */
  navigated() {
    if (!this.done && !isChartOf(this.browser.pathname(), this.patientUuid)) void this.hide();
  }

  /** The tab closes, or the user loads the page again. */
  left() {
    if (this.done) return;
    this.done = true;
    void this.browser.end().catch(() => undefined);
  }

  async hide() {
    if (this.done) return;
    this.done = true;
    try {
      await this.browser.end();
    } catch {
      // The server ends it by itself when the time is up. The page must still forget it now.
    }
    this.browser.reload();
  }
}
