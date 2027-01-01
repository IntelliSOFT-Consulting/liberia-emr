import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { openmrsFetch, refetchCurrentUser } from '@openmrs/esm-framework';
import TotpEnrollment from './totp-enrollment.modal';

const mockFetch = vi.mocked(openmrsFetch);
const CODES = ['AAAAA-BBBBB', 'CCCCC-DDDDD'];
const answers = (data: object) => mockFetch.mockResolvedValueOnce({ data } as Awaited<ReturnType<typeof openmrsFetch>>);
const refuses = (responseBody: object) => mockFetch.mockRejectedValueOnce(Object.assign(new Error('400'), { responseBody }));
const sent = (call: number) => [String(mockFetch.mock.calls[call][0]).split('/').pop(), mockFetch.mock.calls[call][1].body];
const offer = { secret: 'ABCDEFGH', qrCodeUri: 'data:image/png;base64,x' };

const givePassword = async (user: ReturnType<typeof userEvent.setup>) => {
  await user.type(screen.getByLabelText(/enter your password/i), 'made-up');
  await user.click(screen.getByRole('button', { name: /continue/i }));
};

describe('Setting up an authenticator app', () => {
  const close = vi.fn();
  beforeEach(() => {
    mockFetch.mockReset();
    close.mockClear();
    vi.mocked(refetchCurrentUser).mockResolvedValue({} as Awaited<ReturnType<typeof refetchCurrentUser>>);
  });

  it('shows the picture and the key, takes a code, and shows the recovery codes until they are kept', async () => {
    const user = userEvent.setup();
    render(<TotpEnrollment close={close} />);
    expect(mockFetch).not.toHaveBeenCalled();
    refuses({ outcome: 'passwordWrong' });
    await givePassword(user);
    expect(await screen.findByText(/not your password/i)).toBeInTheDocument();
    mockFetch.mockReset();
    answers(offer);
    await user.click(screen.getByRole('button', { name: /continue/i }));
    expect(await screen.findByAltText(/scan the qr code/i)).toHaveAttribute('src', offer.qrCodeUri);
    expect(screen.getByText('ABCD EFGH')).toBeInTheDocument();
    expect(sent(0)).toEqual(['start', { password: 'made-up' }]);

    const confirm = screen.getByRole('button', { name: /confirm and enable/i });
    await user.type(screen.getByLabelText(/6-digit code/i), '12345');
    expect(confirm).toBeDisabled();
    await user.type(screen.getByLabelText(/6-digit code/i), '6');
    refuses({ outcome: 'wrong' });
    await user.click(confirm);
    expect(await screen.findByText(/this code is not right/i)).toBeInTheDocument();

    answers({ recoveryCodes: CODES });
    await user.click(confirm);
    expect(await screen.findByText(/AAAAA-BBBBB/)).toBeInTheDocument();
    expect(sent(2)).toEqual(['confirm', { code: '123456' }]);
    const done = screen.getByRole('button', { name: /^done$/i });
    expect(done).toBeDisabled();
    await user.click(screen.getByLabelText(/written the codes down/i));
    await user.click(done);
    expect(close).toHaveBeenCalled();
  });

  it('starts again when the offer has ended', async () => {
    const user = userEvent.setup();
    render(<TotpEnrollment close={close} />);
    answers(offer);
    await givePassword(user);
    await user.type(await screen.findByLabelText(/6-digit code/i), '123456');
    refuses({ outcome: 'expired' });
    await user.click(screen.getByRole('button', { name: /confirm and enable/i }));
    answers({ ...offer, secret: 'NEWNEWNE' });
    await screen.findByText(/start again with a new qr code/i);
    await givePassword(user);
    expect(await screen.findByText('NEWN EWNE')).toBeInTheDocument();
  });

  it.each([
    ['replace', 'start', offer],
    ['recovery', 'recoverycodes', { recoveryCodes: CODES }],
  ] as const)('asks for a present code first: %s', async (purpose, path, answer) => {
    const user = userEvent.setup();
    render(<TotpEnrollment close={close} purpose={purpose} />);
    expect(mockFetch).not.toHaveBeenCalled();
    await user.type(screen.getByLabelText(/present code/i), 'AAAAA-BBBBB');
    answers(answer);
    await user.click(screen.getByRole('button', { name: /continue/i }));
    await waitFor(() => expect(sent(0)).toEqual([path, { code: 'AAAAA-BBBBB' }]));
    expect(await screen.findByText(purpose === 'replace' ? 'ABCD EFGH' : /AAAAA-BBBBB/)).toBeInTheDocument();
  });
});
