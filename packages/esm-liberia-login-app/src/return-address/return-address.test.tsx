import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, useLocation } from 'react-router-dom';
import {
  type FetchResponse,
  navigate,
  openmrsFetch,
  refetchCurrentUser,
  type Session,
  type SessionStore,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { mockConfig } from '../../__mocks__/config.mock';
import { rememberDocumentUser } from '../fresh-page/fresh-page';
import Login from '../login/login.component';
import RedirectLogout from '../redirect-logout/redirect-logout.component';
import SessionIdle from '../session-idle/session-idle.extension';
import { ownerOf, pageOfApp, returnPage } from './return-address';

const mockNavigate = vi.mocked(navigate);
const mockUseSession = vi.mocked(useSession);

const CHART = '/patient/p/chart/Summary';
const HOME = { to: '${openmrsSpaBase}/home' };
const signedOut = { authenticated: false, sessionId: '' } as Session;
const session = (uuid: string, more = {}) =>
  ({ authenticated: true, sessionId: 'x', user: { uuid }, sessionLocation: { uuid: 'ward' }, ...more }) as unknown as Session;

/** How the browser says that this document was opened. */
const documentOpened = (type: string, address: string) =>
  vi
    .spyOn(performance, 'getEntriesByType')
    .mockReturnValue([{ type, name: `${window.location.origin}/openmrs/spa${address}` }] as unknown as PerformanceEntryList);

describe('pageOfApp', () => {
  it.each([
    ['/openmrs/spa/home', '/home'],
    ['/openmrs/spa/patient/p/chart?a=b#c', '/patient/p/chart?a=b#c'],
    [`${window.location.origin}/openmrs/spa/home`, '/home'],
    ['https://evil.example/openmrs/spa/home', undefined],
    ['//evil.example/openmrs/spa/home', undefined],
    ['/\\\\evil.example/openmrs/spa/home', undefined],
    ['javascript:alert(1)', undefined],
    ['/openmrs/admin', undefined],
    ['/openmrs/spa/../admin', undefined],
    ['/openmrs/spa/%2e%2e/admin', undefined],
    ['/openmrs/spare', undefined],
    ['/openmrs/spa', undefined],
    ['/openmrs/spa/', undefined],
    ['/openmrs/spa/login', undefined],
    ['/openmrs/spa/login/location', undefined],
    ['/openmrs/spa/logout', undefined],
    ['/openmrs/spa/change-password', undefined],
    ['', undefined],
    [null, undefined],
  ])('reads %s as %s', (address, page) => {
    expect(pageOfApp(address)).toBe(page);
  });
});

describe('returnPage', () => {
  it.each([
    [{ referrer: CHART, owner: 'user-a' }, 'user-a', CHART],
    [{ referrer: CHART, owner: 'visitor' }, 'user-a', CHART],
    [{ referrer: CHART, owner: 'user-a' }, 'user-b', undefined],
    [{ referrer: CHART, owner: 'nobody' }, 'user-a', undefined],
    [{ referrer: CHART }, 'user-a', undefined],
    [{ referrer: CHART, owner: 'visitor' }, undefined, undefined],
    [{ referrer: '/../../admin', owner: 'user-a' }, 'user-a', undefined],
    [null, 'user-a', undefined],
  ])('%#', (state, user, page) => {
    expect(returnPage(state, user)).toBe(page);
  });
});

describe('After signing in', () => {
  beforeEach(() => {
    rememberDocumentUser(undefined);
    sessionStorage.clear();
    localStorage.clear();
    mockNavigate.mockClear();
    vi.mocked(useConnectivity).mockReturnValue(true);
    vi.mocked(useConfig).mockReturnValue({ ...mockConfig, showPasswordOnSeparateScreen: false });
    vi.mocked(openmrsFetch).mockResolvedValue({ data: signedOut } as FetchResponse<unknown>);
    mockUseSession.mockReturnValue(signedOut);
    vi.spyOn(window.location, 'reload').mockImplementation(() => {});
    vi.spyOn(window.location, 'replace').mockImplementation(() => {});
    documentOpened('reload', '/login');
  });

  /** The top navigation of a signed-in page was on screen. */
  function useAppAs(uuid: string) {
    mockUseSession.mockReturnValue(session(uuid));
    render(<SessionIdle />).unmount();
    mockUseSession.mockReturnValue(signedOut);
  }

  let entry: { pathname: string; state: any };
  const Entry = () => {
    const { pathname, state } = useLocation();
    entry = { pathname, state };
    return null;
  };
  const showLogin = (state: object | null = { referrer: CHART }) =>
    render(
      <MemoryRouter initialEntries={[{ pathname: '/login', state }]}>
        <Login />
        <Entry />
      </MemoryRouter>,
    );
  /** The document is loaded again. The history entry stays, and so does the storage of the tab. */
  const loadAgain = (page: ReturnType<typeof showLogin>) => {
    page.unmount();
    rememberDocumentUser(undefined);
    documentOpened('reload', '/login');
    return showLogin(entry.state);
  };

  async function signInAs(uuid: string, more = {}) {
    vi.mocked(refetchCurrentUser).mockResolvedValue({ loaded: true, session: session(uuid, more) } as SessionStore);
    const user = userEvent.setup();
    await user.type(screen.getByRole('textbox', { name: /username/i }), 'nurse');
    await user.type(screen.getByLabelText(/^password$/i), 'made-up');
    await user.click(screen.getByRole('button', { name: /log in/i }));
    await act(async () => void (await new Promise((resolve) => setTimeout(resolve, 20))));
  }

  it('the same user returns to the page after a timeout, also once the login page was loaded again', async () => {
    useAppAs('user-a');
    loadAgain(showLogin());
    await signInAs('user-a');
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}' + CHART });
  });

  it('another user starts at the start page', async () => {
    useAppAs('user-a');
    loadAgain(showLogin());
    await signInAs('user-b');
    expect(mockNavigate).toHaveBeenCalledWith(HOME);
    expect(mockNavigate).toHaveBeenCalledTimes(1);
  });

  it('another user starts at the start page when the login page was not loaded again', async () => {
    useAppAs('user-a');
    showLogin();
    await signInAs('user-b');
    expect(window.location.replace).toHaveBeenCalledWith('/openmrs/spa/home');
  });

  it('another user starts at the start page when the tab was loaded again after the session ended', async () => {
    useAppAs('user-a');
    rememberDocumentUser(undefined);
    documentOpened('navigate', CHART);
    showLogin();
    await signInAs('user-b');
    expect(mockNavigate).toHaveBeenCalledWith(HOME);
  });

  it('a visitor goes on to the link they opened, and only they', async () => {
    documentOpened('navigate', '/patient/p');
    showLogin();
    await signInAs('user-b');
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}' + CHART });
    expect(entry.state).toEqual({ referrer: CHART, owner: 'user-b' });
  });

  it('a visitor can use the tab of an earlier user', async () => {
    useAppAs('user-a');
    loadAgain(showLogin(null)).unmount();
    documentOpened('navigate', CHART);
    showLogin();
    await signInAs('user-b');
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}' + CHART });
  });

  it('a page reached with the Back button of the browser is not asked for', async () => {
    useAppAs('user-a');
    loadAgain(showLogin(null)).unmount();
    showLogin();
    await signInAs('user-b');
    expect(mockNavigate).toHaveBeenCalledWith(HOME);
  });

  it('after logging out everybody starts at the start page, in every tab', async () => {
    useAppAs('user-a');
    mockUseSession.mockReturnValue(session('user-a'));
    render(<RedirectLogout />).unmount();
    mockUseSession.mockReturnValue(signedOut);
    expect(ownerOf(CHART)).toBe('nobody');
    showLogin();
    await signInAs('user-a');
    expect(mockNavigate).toHaveBeenCalledWith(HOME);
    expect(mockNavigate).not.toHaveBeenCalledWith({ to: '${openmrsSpaBase}' + CHART });

    // A new session, a new timeout.
    expect(ownerOf(CHART)).toBe('user-a');
  });

  it.each([
    ['the location page', { sessionLocation: undefined }, '/login/location'],
    ['the change of password', { user: { uuid: 'user-a', userProperties: { forcePassword: 'true' } } }, '/change-password'],
    ['the authenticator app', { user: { uuid: 'user-a' }, secondStep: { required: true } }, '/two-factor-auth'],
  ])('%s passes the page on with its user', async (_, more, pathname) => {
    useAppAs('user-a');
    loadAgain(showLogin());
    await signInAs('user-a', more);
    await waitFor(() => expect(entry).toEqual({ pathname, state: { referrer: CHART, owner: 'user-a' } }));
  });
});
