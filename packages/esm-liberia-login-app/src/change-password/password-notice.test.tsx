import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from '@testing-library/react';
import { type Session, showModal, showSnackbar, useSession } from '@openmrs/esm-framework';
import routes from '../routes.json';
import { forgetPasswordChange } from './password-change-required';
import PasswordNotice from './password-notice.extension';

const mockShowSnackbar = vi.mocked(showSnackbar);
const signedIn = (passwordDaysLeft?: number, uuid = 'user-a') =>
  vi.mocked(useSession).mockReturnValue({
    authenticated: true,
    sessionId: 'x',
    user: { uuid, userProperties: {} },
    passwordDaysLeft,
  } as unknown as Session);

describe('PasswordNotice', () => {
  beforeEach(() => {
    sessionStorage.clear();
    mockShowSnackbar.mockClear();
  });

  it('tells how many days are left, once for each sign-in, and offers the change', () => {
    signedIn(5);
    render(<PasswordNotice />).unmount();
    render(<PasswordNotice />);
    expect(mockShowSnackbar).toHaveBeenCalledTimes(1);
    const shown = mockShowSnackbar.mock.calls[0][0];
    expect(shown.title).toMatch(/5|days/);
    expect(shown.kind).toBe('info');
    shown.onActionButtonClick?.();
    expect(vi.mocked(showModal)).toHaveBeenCalledWith('change-password-modal', expect.anything());

    forgetPasswordChange();
    render(<PasswordNotice />);
    expect(mockShowSnackbar).toHaveBeenCalledTimes(2);
    signedIn(5, 'user-b');
    render(<PasswordNotice />);
    expect(mockShowSnackbar).toHaveBeenCalledTimes(3);
  });

  it('says nothing when the server tells no days', () => {
    signedIn();
    render(<PasswordNotice />);
    vi.mocked(useSession).mockReturnValue({ authenticated: false, sessionId: '' } as Session);
    render(<PasswordNotice />);
    expect(mockShowSnackbar).not.toHaveBeenCalled();
  });

  it('is mounted where the login and location pages are not', () => {
    expect(routes.extensions.find(({ name }) => name === 'password-notice')).toMatchObject({
      slot: 'top-nav-info-slot',
      component: 'passwordNotice',
    });
  });
});
