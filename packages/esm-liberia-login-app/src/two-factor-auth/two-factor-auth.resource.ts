import { openmrsFetch, restBaseUrl, type Session } from '@openmrs/esm-framework';
import { asUtf8 } from '../login.resource';

const url = `${restBaseUrl}/liberiaemr/secondstep`;

/** Why the server did not take a code. `required`: none was sent. */
export type Outcome = 'required' | 'wrong' | 'late' | 'used' | 'locked' | 'unavailable' | 'expired' | 'passwordRequired' | 'passwordWrong' | 'signedOut';

export interface Stopped {
  outcome: Outcome;
  /** How long to wait, when it is locked. */
  minutes?: number;
  serverTime?: number;
}

export interface Offer {
  secret: string;
  qrCodeUri: string;
}

/** What the server tells about the second step: why it stopped a sign-in, or whether it is set up. */
type SecondStepSession = Session & { secondStep?: Partial<Stopped> & { available?: boolean; enrolled?: boolean; required?: boolean } };

export const secondStepOf = (session: Session | null | undefined) => (session as SecondStepSession | undefined)?.secondStep;

/** A user of a role that must have it, and who has not set it up. The server serves nothing else until then. */
export const mustSetUpSecondStep = (session: Session | null | undefined) =>
  Boolean(session?.authenticated && secondStepOf(session)?.required);

export function stoppedAtCode(session: Session | null | undefined): Stopped | undefined {
  const told = session?.authenticated ? undefined : secondStepOf(session);
  return told?.outcome ? (told as Stopped) : undefined;
}

const post = <T>(path: string, body: object) =>
  openmrsFetch<T>(`${url}/${path}`, { method: 'POST', headers: { 'Content-Type': 'application/json' }, body }).then(
    ({ data }) => data,
  );

/** With the password for a first phone. With a code of the phone that is set up already, or a recovery code, when another one takes its place. */
export const startSetup = (proof: { password: string } | { code: string }) => post<Offer>('start', proof);

export const confirmSetup = (code: string) => post<{ recoveryCodes: Array<string> }>('confirm', { code });

export const newRecoveryCodes = (code: string) => post<{ recoveryCodes: Array<string> }>('recoverycodes', { code });

/** The reason in an error of the three above. */
export function stoppedBy(error: unknown): Stopped | undefined {
  const body = (error as { responseBody?: Stopped } | undefined)?.responseBody;
  return body?.outcome ? body : undefined;
}

/** Signs in with the password and the code together. The server keeps nothing between the two pages. */
export const signInWithCode = (username: string, password: string, code: string) =>
  openmrsFetch<Session>(`${restBaseUrl}/session`, {
    headers: {
      Authorization: `Basic ${window.btoa(`${asUtf8(username)}:${asUtf8(password)}`)}`,
      'X-Totp-Code': code.trim().replace(/[^\w -]/g, ''),
    },
  }).then(({ data }) => data);
