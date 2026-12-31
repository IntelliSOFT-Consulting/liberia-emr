import { openmrsFetch, restBaseUrl } from '@openmrs/esm-framework';

export function changeUserPassword(oldPassword: string, newPassword: string) {
  return openmrsFetch(`${restBaseUrl}/password`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: {
      oldPassword,
      newPassword,
    },
  });
}

/** Why the server refused the password, when it says so. */
export function refusalReason(error: any): string | undefined {
  const message = error?.responseBody?.error?.message;
  // REST puts some messages in brackets.
  return typeof message === 'string' ? message.replace(/^\[|\]$/g, '') || undefined : undefined;
}
