import { beforeEach, describe, expect, it, vi } from 'vitest';
import { getSessionStore, navigate, type Session } from '@openmrs/esm-framework';
import {
  forgetPasswordChange,
  mustChangePassword,
  rememberPasswordChange,
  startPasswordChangeGuard,
} from './password-change-required';

const mockNavigate = vi.mocked(navigate);

const session = (forcePassword?: unknown, uuid = 'user-a') =>
  ({ authenticated: true, sessionId: 'x', user: { uuid, userProperties: { forcePassword } } }) as unknown as Session;

describe('mustChangePassword', () => {
  beforeEach(() => sessionStorage.clear());

  it.each([
    ['true', true],
    ['TRUE', true],
    [true, true],
    ['false', false],
    ['', false],
    [undefined, false],
  ])('reads %s as %s', (value, expected) => {
    expect(mustChangePassword(session(value))).toBe(expected);
  });

  it('is false without a user or properties', () => {
    expect(mustChangePassword(null)).toBe(false);
    expect(mustChangePassword({ authenticated: false, sessionId: '' } as Session)).toBe(false);
    expect(
      mustChangePassword({ authenticated: true, user: { uuid: 'a', userProperties: null } } as unknown as Session),
    ).toBe(false);
  });

  it('does not ask again when the server keeps the mark after the change, until the next sign-in', () => {
    rememberPasswordChange(session('true'));
    expect(mustChangePassword(session('true'))).toBe(false);
    expect(mustChangePassword(session('true', 'user-b'))).toBe(true);
    forgetPasswordChange();
    expect(mustChangePassword(session('true'))).toBe(true);
  });

  it('remembers nothing when the server has ended the mark', () => {
    rememberPasswordChange(session());
    expect(mustChangePassword(session('true'))).toBe(true);
  });
});

describe('startPasswordChangeGuard', () => {
  let current: Session;
  let online: ReturnType<typeof vi.spyOn>;
  let changed: () => void;

  beforeEach(() => {
    sessionStorage.clear();
    mockNavigate.mockClear();
    current = session('true');
    online = vi.spyOn(navigator, 'onLine', 'get').mockReturnValue(true);
    vi.mocked(getSessionStore).mockReturnValue({
      getState: () => ({ loaded: true, session: current }),
      subscribe: (listener: () => void) => {
        changed = listener;
        return () => {};
      },
    } as unknown as ReturnType<typeof getSessionStore>);
  });

  const open = (page: string) => window.history.replaceState(null, '', `/openmrs/spa${page}`);

  it.each(['/home', '/patient/x/chart', '/login/location', '/', '/change-password-help'])('leads %s to the change', (page) => {
    open(page);
    startPasswordChangeGuard();
    expect(mockNavigate).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/change-password' });
  });

  it.each(['/login', '/login/confirm', '/login/forgot-password', '/login/reset-password', '/logout', '/change-password'])(
    'leaves %s open',
    (page) => {
      open(page);
      startPasswordChangeGuard();
      expect(mockNavigate).not.toHaveBeenCalled();
    },
  );

  it('leads to the authenticator app after the password, when the server asks for it', () => {
    const asked = (mark?: string) => ({ ...session(mark), secondStep: { available: true, required: true } }) as Session;
    open('/home');
    current = asked('true');
    startPasswordChangeGuard();
    expect(mockNavigate).toHaveBeenLastCalledWith({ to: '${openmrsSpaBase}/change-password' });
    mockNavigate.mockClear();
    current = asked();
    changed();
    expect(mockNavigate).toHaveBeenLastCalledWith({ to: '${openmrsSpaBase}/two-factor-auth' });
    mockNavigate.mockClear();
    ['/two-factor-auth', '/logout', '/login'].forEach((page) => {
      open(page);
      changed();
    });
    expect(mockNavigate).not.toHaveBeenCalled();
  });

  it('follows the session and the address', () => {
    open('/home');
    current = session();
    startPasswordChangeGuard();
    expect(mockNavigate).not.toHaveBeenCalled();
    current = session('true');
    changed();
    expect(mockNavigate).toHaveBeenCalledTimes(1);
    window.dispatchEvent(new Event('single-spa:routing-event'));
    expect(mockNavigate.mock.calls.length).toBeGreaterThan(1);
  });

  it('leaves the page alone offline, and asks once connected', () => {
    open('/home');
    online.mockReturnValue(false);
    startPasswordChangeGuard();
    expect(mockNavigate).not.toHaveBeenCalled();
    online.mockReturnValue(true);
    window.dispatchEvent(new Event('online'));
    expect(mockNavigate).toHaveBeenCalled();
  });
});
