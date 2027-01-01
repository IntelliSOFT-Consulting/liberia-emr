import { expect, describe, it, vi } from 'vitest';
import { openmrsFetch } from '../../node_modules/@openmrs/esm-api/src/openmrs-fetch';
// The one of the app shell, not the mock that the other tests use: its `btoa` is what this is about.
import { refetchCurrentUser } from '../../node_modules/@openmrs/esm-api/src/current-user';
import { asUtf8 } from '../login.resource';

vi.mock('../../node_modules/@openmrs/esm-api/src/openmrs-fetch', () => ({ openmrsFetch: vi.fn(), sessionEndpoint: '/session' }));
const mockFetch = vi.mocked(openmrsFetch);

/** What the server reads from the sign-in, as the filters of the REST and FHIR modules do. */
async function sent(username: string, password: string) {
  mockFetch.mockResolvedValue({ data: {} } as Awaited<ReturnType<typeof openmrsFetch>>);
  await refetchCurrentUser(username, password);
  const { Authorization } = mockFetch.mock.calls[0][1].headers as Record<string, string>;
  return new TextDecoder().decode(Uint8Array.from(atob(Authorization.replace('Basic ', '')), (char) => char.charCodeAt(0)));
}

describe('The user name and password sent at sign-in', () => {
  // Fails when the framework sends UTF-8 itself. `asUtf8` then has to go.
  it.each([
    'Made-up-password1',
    ' Made-up-password1 ',
    'Aa1!"#$%&\'()*+,-./;<=>?@[\\]^_`{|}~',
    'Made-up-passwérd1',
    'Made-up-passwe\u0301rd1',
    'Made-up-passwñrd1',
    '“Made-up-password1”',
    'Made-up-password1😀',
    'Made-up-passłord1',
    'Made-up-password1水',
  ])('arrive as they were typed: %s', async (password) => {
    expect(await sent(asUtf8('nurse'), asUtf8(password))).toBe(`nurse:${password}`);
  });

  it('would not arrive without it', async () => {
    expect(await sent('nurse', 'Made-up-passwérd1')).not.toBe('nurse:Made-up-passwérd1');
    expect(() => refetchCurrentUser('nurse', 'Made-up-passłord1')).toThrow();
  });

  it('leaves plain text as it is', () => {
    expect(asUtf8('Made-up-password1 ~')).toBe('Made-up-password1 ~');
  });
});
