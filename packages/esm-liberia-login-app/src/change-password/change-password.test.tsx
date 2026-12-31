import '@testing-library/jest-dom/vitest';
import React from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import userEvent from '@testing-library/user-event';
import { render, screen } from '@testing-library/react';
import { type FetchResponse } from '@openmrs/esm-framework';
import { changeUserPassword } from './change-password.resource';
import ChangePasswordModal from './change-password.modal';

const mockClose = vi.fn();
const mockChangeUserPassword = vi.mocked(changeUserPassword);

vi.mock('./change-password.resource', () => ({
  changeUserPassword: vi.fn().mockResolvedValue({}),
  refusalReason: vi.fn(),
}));

describe('ChangePasswordModal', () => {
  beforeEach(() => {
    mockChangeUserPassword.mockResolvedValue({} as FetchResponse<any>);
  });

  it('validates the form before submitting', async () => {
    const user = userEvent.setup();

    render(<ChangePasswordModal close={mockClose} />);

    const submitButton = screen.getByRole('button', {
      name: /change/i,
    });

    const oldPasswordInput = screen.getByLabelText(/old password/i);
    const newPasswordInput = screen.getByLabelText(/^new password$/i);
    const confirmPasswordInput = screen.getByLabelText(/confirm new password/i);

    expect(screen.getByRole('heading', { name: /change password/i })).toBeInTheDocument();
    expect(oldPasswordInput).toBeInTheDocument();
    expect(newPasswordInput).toBeInTheDocument();
    expect(confirmPasswordInput).toBeInTheDocument();

    await user.click(submitButton);

    expect(screen.getByText(/old password is required/i)).toBeInTheDocument();
    expect(screen.getByText(/new password is required/i)).toBeInTheDocument();
    expect(screen.getByText(/password confirmation is required/i)).toBeInTheDocument();

    await user.type(oldPasswordInput, 'P@ssw0rd123!');
    await user.type(newPasswordInput, 'N3wP@ssw0rd456!');
    await user.type(confirmPasswordInput, 'N3wP@ssw0rd456');

    expect(screen.getByText(/passwords do not match/i)).toBeInTheDocument();

    await user.clear(confirmPasswordInput);
    await user.type(confirmPasswordInput, 'N3wP@ssw0rd456!');

    await user.click(submitButton);

    expect(mockChangeUserPassword).toHaveBeenCalledTimes(1);
    expect(mockChangeUserPassword).toHaveBeenCalledWith('P@ssw0rd123!', 'N3wP@ssw0rd456!');
  });

  it('refuses a colon, and takes other characters', async () => {
    const user = userEvent.setup();
    mockChangeUserPassword.mockClear();
    render(<ChangePasswordModal close={mockClose} />);
    await user.type(screen.getByLabelText(/old password/i), 'Old:made-up1');
    const next = screen.getByLabelText(/^new password$/i);
    const again = screen.getByLabelText(/confirm new password/i);
    await user.type(next, 'New:made-up2');
    await user.type(again, 'New:made-up2');
    await user.click(screen.getByRole('button', { name: /change/i }));
    expect(await screen.findByText(/must not contain a colon \(:\)/i)).toBeInTheDocument();
    expect(mockChangeUserPassword).not.toHaveBeenCalled();
    await user.clear(next);
    await user.clear(again);
    await user.type(next, 'Néw made-up2 “ł”');
    await user.type(again, 'Néw made-up2 “ł”');
    await user.click(screen.getByRole('button', { name: /change/i }));
    expect(mockChangeUserPassword).toHaveBeenCalledWith('Old:made-up1', 'Néw made-up2 “ł”');
  });

  it('keeps the password as it is typed, as the login page does', async () => {
    const user = userEvent.setup();
    mockChangeUserPassword.mockClear();
    render(<ChangePasswordModal close={mockClose} />);
    await user.type(screen.getByLabelText(/old password/i), ' Old made-up1 ');
    await user.type(screen.getByLabelText(/^new password$/i), ' New made-up2 ');
    await user.type(screen.getByLabelText(/confirm new password/i), ' New made-up2 ');
    await user.click(screen.getByRole('button', { name: /change/i }));
    expect(mockChangeUserPassword).toHaveBeenCalledWith(' Old made-up1 ', ' New made-up2 ');
  });
});
