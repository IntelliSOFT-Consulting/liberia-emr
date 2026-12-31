import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import {
  type FetchResponse,
  type Session,
  type SessionStore,
  navigate,
  openmrsFetch,
  refetchCurrentUser,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { mockConfig } from '../../__mocks__/config.mock';
import Login from '../login/login.component';
import SessionIdle from '../session-idle/session-idle.extension';
import renderWithRouter from '../test-helpers/render-with-router';
import { checkUserWhenPageIsRestored, reloadIfUserLeft, rememberDocumentUser, wasUsedByAnother } from './fresh-page';

const mockNavigate = vi.mocked(navigate);
const mockOpenmrsFetch = vi.mocked(openmrsFetch);
const mockRefetchCurrentUser = vi.mocked(refetchCurrentUser);
const mockUseConfig = vi.mocked(useConfig);
const mockUseConnectivity = vi.mocked(useConnectivity);
const mockUseSession = vi.mocked(useSession);

const signedOut = { authenticated: false, sessionId: '' } as Session;
const signedIn = (uuid: string) =>
  ({ authenticated: true, sessionId: 'x', user: { uuid }, sessionLocation: { uuid: 'ward' } }) as unknown as Session;

/** What GET /session answers. */
const serverSays = (data: unknown) => mockOpenmrsFetch.mockResolvedValue({ data } as FetchResponse<unknown>);

describe('Loading the page again after signing out', () => {
  let reload: ReturnType<typeof vi.spyOn>;
  let replace: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    // A page that was just loaded remembers nobody.
    rememberDocumentUser(undefined);
    localStorage.clear();
    reload = vi.spyOn(window.location, 'reload').mockImplementation(() => {});
    replace = vi.spyOn(window.location, 'replace').mockImplementation(() => {});
    mockUseConnectivity.mockReturnValue(true);
    mockUseConfig.mockReturnValue({ ...mockConfig, showPasswordOnSeparateScreen: false });
    mockUseSession.mockReturnValue(signedOut);
    serverSays(signedOut);
  });

  /** The top navigation of a signed-in page was on screen, then the route changed. */
  function useAppAs(uuid: string) {
    mockUseSession.mockReturnValue(signedIn(uuid));
    render(<SessionIdle />).unmount();
    mockUseSession.mockReturnValue(signedOut);
    mockOpenmrsFetch.mockClear();
  }

  const showLogin = () => renderWithRouter(Login, {}, { route: '/login' });
  const settle = () => act(async () => void (await new Promise((resolve) => setTimeout(resolve, 20))));

  async function signInAs(uuid: string, session = signedIn(uuid)) {
    mockRefetchCurrentUser.mockResolvedValue({ loaded: true, session } as SessionStore);
    const user = userEvent.setup();
    await user.type(screen.getByRole('textbox', { name: /username/i }), 'nurse');
    await user.type(screen.getByLabelText(/^password$/i), 'secret');
    await user.click(screen.getByRole('button', { name: /log in/i }));
    await waitFor(() => expect(mockRefetchCurrentUser).toHaveBeenCalled());
    await settle();
  }

  it('loads the page again when the login page follows a signed-in page', async () => {
    useAppAs('user-a');
    showLogin();
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
  });

  it('loads the page again when the server ended the session and the app still holds the user', async () => {
    useAppAs('user-a');
    mockUseSession.mockReturnValue(signedIn('user-a'));
    showLogin();
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
  });

  it('does nothing on a page that was just loaded, so it cannot repeat', async () => {
    showLogin();
    await settle();
    expect(mockOpenmrsFetch).not.toHaveBeenCalled();
    expect(reload).not.toHaveBeenCalled();
  });

  it('does nothing when the same user is still signed in', async () => {
    useAppAs('user-a');
    serverSays(signedIn('user-a'));
    showLogin();
    await settle();
    expect(reload).not.toHaveBeenCalled();
  });

  it.each([
    ['the request fails', () => mockOpenmrsFetch.mockRejectedValue(new Error('Failed to fetch'))],
    ['something else answers', () => serverSays(undefined)],
  ])('stays on the page when %s', async (_, arrange) => {
    vi.spyOn(console, 'warn').mockImplementation(() => {});
    useAppAs('user-a');
    arrange();
    showLogin();
    await settle();
    expect(reload).not.toHaveBeenCalled();
    expect(screen.getByRole('textbox', { name: /username/i })).toBeInTheDocument();
  });

  it('waits for the connection when the browser is offline', async () => {
    useAppAs('user-a');
    mockUseConnectivity.mockReturnValue(false);
    const { unmount } = showLogin();
    await settle();
    expect(mockOpenmrsFetch).not.toHaveBeenCalled();
    unmount();

    mockUseConnectivity.mockReturnValue(true);
    showLogin();
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
  });

  it.each(['oauth2', 'custom'])('leaves the %s provider alone', async (type) => {
    useAppAs('user-a');
    mockUseConfig.mockReturnValue({ ...mockConfig, provider: { type, loginUrl: 'https://login.example/' } });
    showLogin();
    await settle();
    expect(reload).not.toHaveBeenCalled();
    expect(mockNavigate).toHaveBeenCalledWith({ to: 'https://login.example/' });
  });

  it('does not interrupt somebody who is typing, and loads the next page in full instead', async () => {
    useAppAs('user-a');
    let answer: (response: FetchResponse<unknown>) => void;
    mockOpenmrsFetch.mockReturnValue(new Promise((resolve) => (answer = resolve)));
    showLogin();
    await userEvent.type(screen.getByRole('textbox', { name: /username/i }), 'n');
    answer({ data: signedOut } as FetchResponse<unknown>);
    await settle();
    expect(reload).not.toHaveBeenCalled();

    await signInAs('user-b');
    expect(replace).toHaveBeenCalledWith('/openmrs/spa/home');
    expect(mockNavigate).not.toHaveBeenCalled();
    expect(reload).not.toHaveBeenCalled();
  });

  it('loads the location page in full when another user still has to choose a location', async () => {
    useAppAs('user-a');
    serverSays(signedIn('user-a'));
    showLogin();
    await signInAs('user-b', { ...signedIn('user-b'), sessionLocation: undefined } as Session);
    expect(replace).toHaveBeenCalledWith('/openmrs/spa/login/location');
  });

  it('changes the route as before for the first user of the page, and for the same user', async () => {
    showLogin();
    await signInAs('user-a');
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/home' });
    expect(replace).not.toHaveBeenCalled();
    expect(reload).not.toHaveBeenCalled();
    expect(wasUsedByAnother('user-a')).toBe(false);
    expect(wasUsedByAnother('user-b')).toBe(true);
  });

  it('opens the start page when another user appears without a sign-in on this page', () => {
    useAppAs('user-a');
    mockUseSession.mockReturnValue(signedIn('user-a'));
    const { rerender } = render(<SessionIdle />);
    expect(replace).not.toHaveBeenCalled();

    mockUseSession.mockReturnValue(signedIn('user-b'));
    rerender(<SessionIdle />);
    expect(replace).toHaveBeenCalledWith('/openmrs/spa/home');
    expect(reload).not.toHaveBeenCalled();
  });

  it('checks the user when the browser brings back a page it kept', async () => {
    checkUserWhenPageIsRestored();
    rememberDocumentUser('user-a');
    const show = (persisted: boolean) =>
      window.dispatchEvent(Object.assign(new Event('pageshow'), { persisted }));

    show(false);
    await settle();
    expect(mockOpenmrsFetch).not.toHaveBeenCalled();

    serverSays(signedIn('user-a'));
    show(true);
    await settle();
    expect(reload).not.toHaveBeenCalled();

    serverSays(signedOut);
    show(true);
    await waitFor(() => expect(reload).toHaveBeenCalledTimes(1));
  });

  it('opens the start page when another user has signed in from another tab', async () => {
    window.history.replaceState(null, '', '/openmrs/spa/patient/p/chart');
    rememberDocumentUser('user-a');
    serverSays(signedIn('user-b'));
    await reloadIfUserLeft();
    expect(replace).toHaveBeenCalledWith('/openmrs/spa/home');
    expect(reload).not.toHaveBeenCalled();
    window.history.replaceState(null, '', '/');
  });

  it('stays at the login page when another user has signed in from another tab', async () => {
    window.history.replaceState(null, '', '/openmrs/spa/login');
    rememberDocumentUser('user-a');
    serverSays(signedIn('user-b'));
    await reloadIfUserLeft();
    expect(reload).toHaveBeenCalledTimes(1);
    expect(replace).not.toHaveBeenCalled();
    window.history.replaceState(null, '', '/');
  });
});
