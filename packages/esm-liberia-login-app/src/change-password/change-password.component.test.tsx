import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { act, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes, useLocation } from 'react-router-dom';
import {
  type FetchResponse,
  navigate,
  refetchCurrentUser,
  type Session,
  type SessionStore,
  useConfig,
  useConnectivity,
  useSession,
} from '@openmrs/esm-framework';
import { mockConfig } from '../../__mocks__/config.mock';
import ChangePassword from './change-password.component';
import { changeUserPassword } from './change-password.resource';

vi.mock('./change-password.resource', async (original) => ({ ...(await original<object>()), changeUserPassword: vi.fn() }));
vi.mock('../session-idle/session-idle.extension', () => ({ default: () => <i data-testid="idle-timeout" /> }));

const mockChange = vi.mocked(changeUserPassword);
const mockNavigate = vi.mocked(navigate);
const mockRefetch = vi.mocked(refetchCurrentUser);
const mockUseSession = vi.mocked(useSession);
const mockUseConnectivity = vi.mocked(useConnectivity);

const OLD = 'Old-made-up-password1';
const NEW = 'New-made-up-password2';
const session = (marked: boolean, more = {}) =>
  ({
    authenticated: true,
    sessionId: 'x',
    sessionLocation: { uuid: 'ward' },
    user: { uuid: 'user-a', userProperties: marked ? { forcePassword: 'true' } : {} },
    ...more,
  }) as unknown as Session;
const serverSays = (current: Session) => mockRefetch.mockResolvedValue({ loaded: true, session: current } as SessionStore);

const Where = () => <p data-testid="where">{useLocation().pathname}</p>;
const page = (state?: object) => (
  <MemoryRouter initialEntries={[{ pathname: '/change-password', state }]}>
    <Where />
    <Routes>
      <Route path="change-password" element={<ChangePassword />} />
      <Route path="*" element={null} />
    </Routes>
  </MemoryRouter>
);

async function fill(old: string, next: string, again = next) {
  const user = userEvent.setup();
  for (const [label, value] of [
    [/^old password$/i, old],
    [/^new password$/i, next],
    [/^confirm new password$/i, again],
  ] as const) {
    await user.clear(screen.getByLabelText(label));
    if (value) {
      await user.type(screen.getByLabelText(label), value);
    }
  }
  await user.click(screen.getByRole('button', { name: /^change password$/i }));
}

describe('ChangePassword page', () => {
  beforeEach(() => {
    sessionStorage.clear();
    vi.clearAllMocks();
    vi.mocked(useConfig).mockReturnValue(mockConfig);
    mockUseConnectivity.mockReturnValue(true);
    mockUseSession.mockReturnValue(session(true));
    mockChange.mockResolvedValue({} as FetchResponse);
    serverSays(session(false));
  });

  it('says why it is there, names the rules, and offers to log out', async () => {
    render(page());
    expect(screen.getByRole('heading', { name: /choose a new password/i })).toBeInTheDocument();
    expect(screen.getByText(/at least 13 characters, with/i)).toBeInTheDocument();
    expect(screen.getByTestId('idle-timeout')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: /logout/i }));
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/logout' });
  });

  it.each([
    [{ username: 'nurse', systemId: '3-4' }, 'nurse'],
    [{ username: '', systemId: 'admin' }, 'admin'],
    [{ username: null, systemId: 'admin' }, 'admin'],
  ])('tells a password manager whose password it is (%#)', (names, expected) => {
    mockUseSession.mockReturnValue(
      session(true, { user: { uuid: 'user-a', userProperties: { forcePassword: 'true' }, ...names } }),
    );
    render(page());
    const field = screen.getByDisplayValue(expected);
    expect(field).toHaveAttribute('autocomplete', 'username');
    expect(field).toHaveAttribute('readonly');
    expect(field).toHaveAttribute('tabindex', '-1');
    // Before the passwords, where password managers look for it.
    const password = screen.getByLabelText(/^old password$/i);
    expect(field.compareDocumentPosition(password)).toBe(Node.DOCUMENT_POSITION_FOLLOWING);
  });

  it.each([
    [OLD, OLD, OLD, /must be different from the old one/i],
    [OLD, 'Short1', 'Short1', /at least 13 characters long/i],
    [OLD, 'all-lower-case-1', 'all-lower-case-1', /one uppercase letter/i],
    [OLD, 'No-digits-in-this', 'No-digits-in-this', /at least one number/i],
    [OLD, 'Made-up:password2', 'Made-up:password2', /must not contain a colon \(:\)/i],
    [OLD, NEW, NEW + 'x', /passwords do not match/i],
    ['', NEW, NEW, /old password is required/i],
  ])('checks the rules before it asks the server (%#)', async (old, next, again, message) => {
    render(page());
    await fill(old, next, again);
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(mockChange).not.toHaveBeenCalled();
  });

  it('goes on to the page that a sign-in would open', async () => {
    render(page());
    await fill(OLD, NEW);
    await waitFor(() => expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/home' }));
    expect(mockChange).toHaveBeenCalledWith(OLD, NEW);
    expect(mockNavigate).toHaveBeenCalledTimes(1);
  });

  it('goes on to the location page when no location is chosen', async () => {
    serverSays(session(false, { sessionLocation: undefined }));
    render(page());
    await fill(OLD, NEW);
    await waitFor(() => expect(screen.getByTestId('where')).toHaveTextContent('/login/location'));
  });

  it('goes on although an older server keeps the mark', async () => {
    serverSays(session(true));
    render(page());
    await fill(OLD, NEW);
    await waitFor(() => expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/home' }));
  });

  it('shows what the server says about a refused password and stays', async () => {
    mockChange.mockRejectedValue(
      Object.assign(new Error('Server responded with 400'), {
        response: { status: 400 },
        responseBody: { error: { message: '[Old password is not correct]' } },
      }),
    );
    render(page());
    await fill(OLD, NEW);
    expect(await screen.findByText('Old password is not correct')).toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();
    expect(screen.getByRole('button', { name: /^change password$/i })).toBeEnabled();
  });

  it('says something useful when the server gives no reason', async () => {
    mockChange.mockRejectedValue(
      Object.assign(new Error('Server responded with 500 () for url /ws'), { response: { status: 500 }, responseBody: '<html>' }),
    );
    render(page());
    await fill(OLD, NEW);
    expect(await screen.findByText(/the password was not changed/i)).toBeInTheDocument();
  });

  it('says so when no answer came', async () => {
    mockChange.mockRejectedValue(new TypeError('Failed to fetch'));
    render(page());
    await fill(OLD, NEW);
    expect(await screen.findByText(/may or may not be saved/i)).toBeInTheDocument();
  });

  it('continues later when the connection goes after the change', async () => {
    mockRefetch.mockRejectedValue(new TypeError('Failed to fetch'));
    render(page());
    await fill(OLD, NEW);
    const next = await screen.findByRole('button', { name: /continue/i });
    expect(screen.queryByLabelText(/^old password$/i)).not.toBeInTheDocument();
    serverSays(session(false));
    await userEvent.click(next);
    await waitFor(() => expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/home' }));
    expect(mockChange).toHaveBeenCalledTimes(1);
  });

  it('goes on when the password was changed in another window', async () => {
    const { rerender } = render(page());
    mockUseSession.mockReturnValue(session(false));
    act(() => void window.dispatchEvent(new Event('focus')));
    expect(mockRefetch).toHaveBeenCalled();
    rerender(page());
    await waitFor(() => expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/home' }));
  });

  it('waits for the connection', () => {
    mockUseConnectivity.mockReturnValue(false);
    render(page());
    expect(screen.getByText(/you are offline/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /^change password$/i })).toBeDisabled();
  });

  it('returns to the login page once the session has ended', async () => {
    mockUseSession.mockReturnValue({ authenticated: false, sessionId: '' } as Session);
    render(page());
    await waitFor(() => expect(screen.getByTestId('where')).toHaveTextContent('/login'));
  });

  it('stays open for a user who changes the password freely', () => {
    mockUseSession.mockReturnValue(session(false));
    render(page());
    expect(screen.queryByText(/choose a new password/i)).not.toBeInTheDocument();
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('says that the password is too old', () => {
    mockUseSession.mockReturnValue(session(true, { passwordTooOld: true }));
    render(page());
    expect(screen.getByText(/your password is too old/i)).toBeInTheDocument();
  });
});
