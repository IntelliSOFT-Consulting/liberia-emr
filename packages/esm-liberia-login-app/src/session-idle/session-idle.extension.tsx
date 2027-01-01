import { useEffect, useRef } from 'react';
import { openmrsFetch, restBaseUrl, useConfig, useSession } from '@openmrs/esm-framework';
import { clearHistory } from '@openmrs/esm-framework/src/internal';
import { type ConfigSchema } from '../config-schema';
import { openStartPage, reloadIfUserLeft, rememberDocumentUser, wasUsedByAnother } from '../fresh-page/fresh-page';
import { completeLogout, navigateAfterLogout } from '../redirect-logout/logout.resource';
import {
  HUMAN_ACTIVITY_STORAGE_KEY,
  readHumanActivity,
  recordHumanActivity,
  resolveIdleTimeoutMinutes,
} from './idle-timeout';

/** Writes to localStorage at most this often. Mouse movement must not update React state. */
const ACTIVITY_THROTTLE_MS = 1000;

/**
 * How often an open tab compares the clock with the shared timestamp.
 * Background tabs may delay this; visibility and focus re-check immediately.
 */
const CHECK_INTERVAL_MS = 15000;

/**
 * How often human activity is passed on to the server. The servlet session-timeout is
 * 10 minutes since the last request, and typing into a form sends none, so without this a
 * person who is working would lose the server session before the client deadline.
 *
 * The last refresh can come up to this interval plus one CHECK_INTERVAL_MS after the last
 * input. If the browser dies before the client logs out, the server session outlives the
 * person's last input by that much. One minute keeps it near 11 minutes, at one small GET
 * a minute while someone is working.
 */
const KEEPALIVE_INTERVAL_MS = 60 * 1000;

/** Smallest response that still touches the servlet session. */
const KEEPALIVE_URL = `${restBaseUrl}/session?v=custom:(authenticated)`;

const ACTIVITY_EVENTS = ['pointerdown', 'pointermove', 'keydown', 'touchstart', 'wheel', 'scroll'] as const;

/**
 * Invisible watcher mounted from `top-nav-info-slot`, which stays on screen for
 * authenticated O3 use. The login route does not.
 */
const SessionIdle: React.FC = () => {
  const config = useConfig<ConfigSchema>();
  const session = useSession();
  const loggingOut = useRef(false);
  const lastWriteAt = useRef(0);
  const lastKeepaliveAt = useRef(0);
  const timeoutMinutes = resolveIdleTimeoutMinutes(config?.session?.idleTimeoutMinutes);
  const providerType = config?.provider?.type;
  const loginUrl = config?.provider?.loginUrl;
  const authenticated = Boolean(session?.authenticated);
  const userUuid = session?.user?.uuid;

  useEffect(() => {
    // Not cleared when the user goes: the login page needs to know that somebody was here.
    if (!userUuid) {
      return;
    }
    if (wasUsedByAnother(userUuid)) {
      // Somebody else signed in from another tab.
      openStartPage();
      return;
    }
    rememberDocumentUser(userUuid);
  }, [userUuid]);

  useEffect(() => {
    if (!authenticated || !providerType) {
      return undefined;
    }

    const provider = { type: providerType, loginUrl };
    const timeoutMs = timeoutMinutes * 60 * 1000;

    const expire = (peerAlreadyLoggedOut: boolean) => {
      if (loggingOut.current) {
        return;
      }
      loggingOut.current = true;
      clearHistory();
      void completeLogout(provider).catch((error: unknown) => {
        if (peerAlreadyLoggedOut) {
          console.error('Idle logout failed after another tab ended the session:', error);
          navigateAfterLogout(provider);
          return;
        }
        loggingOut.current = false;
        console.error('Idle logout failed:', error);
      });
    };

    /**
     * Refresh the server session when there has been human activity since the last
     * refresh and the interval has passed. The request itself is not human activity.
     */
    const keepAlive = (now: number, humanActivityAt: number) => {
      if (humanActivityAt <= lastKeepaliveAt.current || now - lastKeepaliveAt.current < KEEPALIVE_INTERVAL_MS) {
        return;
      }
      lastKeepaliveAt.current = now;
      void openmrsFetch(KEEPALIVE_URL).catch((error: unknown) => {
        console.warn('Session keepalive failed:', error);
      });
    };

    const check = () => {
      if (loggingOut.current) {
        return;
      }
      const now = Date.now();
      const read = readHumanActivity(now);
      if (read.status === 'missing' || read.status === 'invalid') {
        expire(read.status === 'missing');
        return;
      }
      if (now - read.at >= timeoutMs) {
        expire(false);
        return;
      }
      keepAlive(now, read.at);
    };

    let exactTimer = 0;
    const scheduleExact = () => {
      window.clearTimeout(exactTimer);
      if (loggingOut.current) {
        return;
      }
      const read = readHumanActivity(Date.now());
      if (read.status !== 'ok') {
        return;
      }
      const remaining = timeoutMs - (Date.now() - read.at);
      exactTimer = window.setTimeout(check, Math.max(0, remaining));
    };

    const now = Date.now();
    // Loading the app just made requests, so the server session is fresh.
    lastKeepaliveAt.current = now;
    const initial = readHumanActivity(now);
    if (initial.status === 'missing') {
      recordHumanActivity(now);
      lastWriteAt.current = now;
    } else if (initial.status === 'invalid' || now - initial.at >= timeoutMs) {
      expire(false);
    }
    scheduleExact();

    const onActivity = () => {
      if (loggingOut.current) {
        return;
      }
      const activityAt = Date.now();
      if (activityAt - lastWriteAt.current < ACTIVITY_THROTTLE_MS) {
        return;
      }
      lastWriteAt.current = activityAt;
      recordHumanActivity(activityAt);
      keepAlive(activityAt, activityAt);
      scheduleExact();
    };

    const onVisible = () => {
      if (document.visibilityState !== 'visible') {
        return;
      }
      check();
      scheduleExact();
    };

    const onFocus = () => {
      check();
      scheduleExact();
    };

    const onStorage = (event: StorageEvent) => {
      if (event.key !== HUMAN_ACTIVITY_STORAGE_KEY) {
        return;
      }
      if (event.newValue == null) {
        // A suspended tab gets this event late. If somebody has signed in since, their session stays.
        if (readHumanActivity().status === 'ok') {
          void reloadIfUserLeft();
        } else {
          expire(true);
        }
        return;
      }
      check();
      scheduleExact();
    };

    const listenerOptions: AddEventListenerOptions = { capture: true, passive: true };
    for (const name of ACTIVITY_EVENTS) {
      window.addEventListener(name, onActivity, listenerOptions);
    }
    document.addEventListener('visibilitychange', onVisible);
    window.addEventListener('focus', onFocus);
    window.addEventListener('storage', onStorage);
    const interval = window.setInterval(check, CHECK_INTERVAL_MS);

    return () => {
      for (const name of ACTIVITY_EVENTS) {
        window.removeEventListener(name, onActivity, listenerOptions);
      }
      document.removeEventListener('visibilitychange', onVisible);
      window.removeEventListener('focus', onFocus);
      window.removeEventListener('storage', onStorage);
      window.clearInterval(interval);
      window.clearTimeout(exactTimer);
    };
  }, [authenticated, loginUrl, providerType, timeoutMinutes]);

  return null;
};

export default SessionIdle;
