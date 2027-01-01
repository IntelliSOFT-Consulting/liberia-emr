import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { navigate, type Session, showModal, useConfig, useSession } from '@openmrs/esm-framework';
import userEvent from '@testing-library/user-event';
import { render, screen } from '@testing-library/react';
import { mockConfig } from '../../__mocks__/config.mock';
import TwoFactorAuth from './two-factor-auth.component';
import TwoFactorAuthLink from './two-factor-auth-link.extension';

const mockShowModal = vi.mocked(showModal);
const serverSays = (secondStep?: object) =>
  vi.mocked(useSession).mockReturnValue({ authenticated: true, user: { uuid: 'a' }, secondStep } as unknown as Session);

describe('The page and the link of the second step', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    vi.mocked(useConfig).mockReturnValue(mockConfig);
  });

  it.each([undefined, { available: false, enrolled: false }])('are not there while the server has it off: %s', (told) => {
    serverSays(told);
    expect(render(<TwoFactorAuth />).container).toBeEmptyDOMElement();
    expect(render(<TwoFactorAuthLink />).container).toBeEmptyDOMElement();
  });

  it('lead to setting it up', async () => {
    const user = userEvent.setup();
    serverSays({ available: true, enrolled: false });
    render(<TwoFactorAuthLink />);
    await user.click(screen.getByRole('button'));
    expect(vi.mocked(navigate)).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/two-factor-auth' });
    render(<TwoFactorAuth />);
    await user.click(screen.getByRole('button', { name: /set up/i }));
    expect(mockShowModal).toHaveBeenCalledWith('totp-enrollment-modal', { purpose: 'setup', size: 'md' });
  });

  it('offer another phone and new recovery codes when it is set up', async () => {
    const user = userEvent.setup();
    serverSays({ available: true, enrolled: true });
    render(<TwoFactorAuth />);
    expect(screen.getByText('Enabled')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /another phone/i }));
    await user.click(screen.getByRole('button', { name: /recovery codes/i }));
    expect(mockShowModal.mock.calls.map(([, { purpose }]) => purpose)).toEqual(['replace', 'recovery']);
  });
});
