import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { navigate, type Session, showModal, useConfig, useSession } from '@openmrs/esm-framework';
import userEvent from '@testing-library/user-event';
import { render as renderAlone, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { mockConfig } from '../../__mocks__/config.mock';
import TwoFactorAuth from './two-factor-auth.component';
import TwoFactorAuthLink from './two-factor-auth-link.extension';

const mockShowModal = vi.mocked(showModal);
const serverSays = (secondStep?: object) =>
  vi.mocked(useSession).mockReturnValue({ authenticated: true, user: { uuid: 'a' }, secondStep } as unknown as Session);

const inRouter = (page: React.ReactElement) => <MemoryRouter>{page}</MemoryRouter>;
const render = (page: React.ReactElement) => renderAlone(inRouter(page));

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

  it('hold a user who must set it up, and go on with the sign-in afterwards', async () => {
    const user = userEvent.setup();
    serverSays({ available: true, enrolled: false, required: true });
    const { rerender } = render(<TwoFactorAuth />);
    expect(screen.getByText(/must set up an authenticator app/i)).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: /logout/i }));
    expect(vi.mocked(navigate)).toHaveBeenCalledWith({ to: '${openmrsSpaBase}/logout' });
    vi.mocked(navigate).mockClear();

    vi.mocked(useSession).mockReturnValue({
      authenticated: true,
      user: { uuid: 'a' },
      sessionLocation: { uuid: 'b' },
      secondStep: { available: true, enrolled: true },
    } as unknown as Session);
    rerender(inRouter(<TwoFactorAuth />));
    expect(vi.mocked(navigate)).toHaveBeenCalledTimes(1);
    expect(screen.queryByText(/must set up/i)).not.toBeInTheDocument();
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
