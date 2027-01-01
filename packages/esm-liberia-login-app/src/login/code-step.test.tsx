import '@testing-library/jest-dom/vitest';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import {
  navigate,
  openmrsFetch,
  refetchCurrentUser,
  type SessionStore,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { mockConfig } from '../../__mocks__/config.mock';
import renderWithRouter from '../test-helpers/render-with-router';
import Login from './login.component';

const mockFetch = vi.mocked(openmrsFetch);
const mockLogin = vi.mocked(refetchCurrentUser);
const signedIn = { authenticated: true, sessionId: 'x', sessionLocation: { uuid: 'ward' }, user: { uuid: 'a', userProperties: {} } };
const stopped = (outcome: string, more = {}) => ({ authenticated: false, sessionId: 'x', secondStep: { outcome, ...more } });
const store = (session: object) => ({ loaded: true, session }) as unknown as SessionStore;
const answers = (data: object) => mockFetch.mockResolvedValueOnce({ data } as Awaited<ReturnType<typeof openmrsFetch>>);

describe('The code after the password', () => {
  beforeEach(() => {
    vi.mocked(useConnectivity).mockReturnValue(true);
    vi.mocked(useConfig).mockReturnValue({ ...mockConfig, showPasswordOnSeparateScreen: false });
    vi.mocked(useSession).mockReturnValue({ authenticated: false, sessionId: 'x' });
    vi.mocked(navigate).mockClear();
    mockFetch.mockReset();
    mockLogin.mockReset();
  });

  const toTheCode = async () => {
    const user = userEvent.setup();
    mockLogin.mockResolvedValueOnce(store(stopped('required')));
    renderWithRouter(Login, {}, { route: '/login' });
    await user.type(screen.getByLabelText(/username/i), 'nurse');
    await user.type(screen.getByLabelText(/^password$/i), 'Made-up passwérd1');
    await user.click(screen.getByRole('button', { name: /log in/i }));
    await screen.findByLabelText(/code of your authenticator app/i);
    return user;
  };
  const enter = async (user: ReturnType<typeof userEvent.setup>, code: string) => {
    await user.type(screen.getByLabelText(/code of your authenticator app/i), code);
    await user.click(screen.getByRole('button', { name: /log in/i }));
  };

  it('is asked for, and signs in together with the password', async () => {
    const user = await toTheCode();
    expect(screen.queryByText(/this code/i)).not.toBeInTheDocument();
    answers(signedIn);
    mockLogin.mockResolvedValueOnce(store(signedIn));
    await enter(user, ' 123 456 ');
    await waitFor(() => expect(vi.mocked(navigate)).toHaveBeenCalled());
    const headers = mockFetch.mock.calls[0][1].headers as Record<string, string>;
    expect(headers['X-Totp-Code']).toBe('123 456');
    const utf8 = Uint8Array.from(atob(headers.Authorization.slice('Basic '.length)), (letter) => letter.charCodeAt(0));
    expect(new TextDecoder().decode(utf8)).toBe('nurse:Made-up passwérd1');
  });

  it.each([
    [stopped('wrong'), /this code is not right/i],
    [stopped('late', { serverTime: new Date(2027, 0, 1, 10, 20, 30).getTime() }), /right at another time.*a clock is wrong/i],
    [stopped('used'), /used already/i],
    [stopped('locked', { minutes: 10 }), /too many wrong codes/i],
    [stopped('unavailable'), /use a recovery code/i],
  ])('says why a code is refused, and takes another: %j', async (answer, text) => {
    const user = await toTheCode();
    answers(answer);
    await enter(user, '123456');
    expect(await screen.findByText(text)).toBeInTheDocument();
    expect(screen.getByLabelText(/code of your authenticator app/i)).toHaveValue('');
    expect(vi.mocked(navigate)).not.toHaveBeenCalled();
  });

  it('goes back to the password', async () => {
    const user = await toTheCode();
    answers({ authenticated: false, sessionId: 'x' });
    await enter(user, '123456');
    expect(await screen.findByText(/invalid username or password/i)).toBeInTheDocument();
    expect(screen.queryByLabelText(/code of your authenticator app/i)).not.toBeInTheDocument();
  });
});
