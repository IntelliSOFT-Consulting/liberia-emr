import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { openmrsFetch, useConfig } from '@openmrs/esm-framework';
import { mockConfig } from '../../__mocks__/config.mock';
import ResetPassword from './reset-password.component';

const mockFetch = vi.mocked(openmrsFetch);

async function choose(password: string) {
  const user = userEvent.setup();
  render(
    <MemoryRouter initialEntries={['/login/reset-password?token=made-up']}>
      <ResetPassword />
    </MemoryRouter>,
  );
  await user.type(screen.getByLabelText(/^password$/i), password);
  await user.type(screen.getByLabelText(/^confirm/i), password);
  return user;
}

describe('ResetPassword page', () => {
  beforeEach(() => {
    vi.mocked(useConfig).mockReturnValue(mockConfig);
    mockFetch.mockReset();
    mockFetch.mockResolvedValue({ ok: true } as Awaited<ReturnType<typeof openmrsFetch>>);
  });

  it('refuses a colon', async () => {
    await choose('Made-up:password1');
    expect(screen.getByText(/must not contain a colon \(:\)/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /reset password/i })).toBeDisabled();
  });

  it('takes other characters', async () => {
    const user = await choose('Made-up passwérd1 “ł”');
    await user.click(screen.getByRole('button', { name: /reset password/i }));
    await waitFor(() => expect(mockFetch).toHaveBeenCalled());
    expect(JSON.parse(String(mockFetch.mock.calls[0][1].body)).newPassword).toBe('Made-up passwérd1 “ł”');
  });

  it('shows why a password is refused, and keeps the link', async () => {
    const message = 'The new password must not be one of your last 3 passwords. Please choose another password.';
    mockFetch.mockRejectedValue(
      Object.assign(new Error('Server responded with 400 for a url with a token'), { responseBody: { error: { message } } }),
    );
    const user = await choose('Made-up-password1');
    await user.click(screen.getByRole('button', { name: /reset password/i }));
    expect(await screen.findByText(message)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /reset password/i })).toBeEnabled();
  });
});
