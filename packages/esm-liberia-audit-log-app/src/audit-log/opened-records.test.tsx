import React from 'react';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { getDefaultsFromConfigSchema, openmrsFetch, useConfig } from '@openmrs/esm-framework';
import { configSchema } from '../config-schema';
import AuditLogViews from './audit-log-views.component';
import { type OpenedRecord, searchUrl } from './opened-records.resource';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback?: string, options?: Record<string, unknown>) =>
    (fallback ?? _key).replace(/{{(\w+)}}/g, (_m, name) => String(options?.[name]));
  return { useTranslation: () => ({ t }) };
});

const line: OpenedRecord = {
  uuid: 'l-1',
  user: { uuid: 'u-1', username: 'made.up', systemId: '2-6' },
  patientUuid: 'p-1',
  encounterUuid: null,
  record: null,
  module: null,
  roles: 'Nurse, Queue Manager',
  location: 'Outpatient',
  facility: 'Made-up Clinic',
  ways: ['PAGE', 'EXPORT'],
  answers: 34,
  first: '2026-12-30T09:00:00.000+0000',
  last: '2026-12-30T09:12:00.000+0000',
};

const settle = () => act(() => new Promise((resolve) => setTimeout(resolve, 0)));
const searches = () => mockOpenmrsFetch.mock.calls.filter(([url]) => url === searchUrl).map(([, options]) => options);
let answer: () => Promise<unknown>;

async function open() {
  render(
    <SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0 }}>
      <AuditLogViews />
    </SWRConfig>,
  );
  await settle();
  fireEvent.click(screen.getByRole('tab', { name: 'Opened records' }));
  await settle();
}

async function search() {
  fireEvent.click(screen.getByRole('button', { name: 'Search' }));
  await settle();
}

beforeEach(() => {
  (useConfig as jest.Mock).mockReturnValue(getDefaultsFromConfigSchema(configSchema));
  answer = () => Promise.resolve({ data: { startIndex: 0, limit: 50, hasMore: false, writing: true, results: [line] } });
  mockOpenmrsFetch.mockReset();
  mockOpenmrsFetch.mockImplementation((url: string) =>
    url === searchUrl ? answer() : Promise.resolve({ data: { totalCount: 0, results: [] } }),
  );
});

describe('opened records', () => {
  it('asks the server only when the reader searches, and sends the filters in the body', async () => {
    await open();
    expect(searches()).toHaveLength(0);
    fireEvent.change(screen.getByLabelText('Client'), { target: { value: '100-22' } });
    await settle();
    expect(searches()).toHaveLength(0);
    await search();
    expect(searches()).toHaveLength(1);
    expect(searches()[0]).toMatchObject({ method: 'POST', body: { client: '100-22', startIndex: 0, limit: 50 } });
    expect(mockOpenmrsFetch.mock.calls.some(([url]) => String(url).includes('100-22'))).toBe(false);
  });

  it('shows who, when, with which roles, where and how', async () => {
    await open();
    await search();
    const row = screen.getByTestId('opened-row').textContent;
    ['made.up', 'Nurse, Queue Manager', 'Outpatient, Made-up Clinic', 'p-1', 'Client’s record', 'Application page, Export or print', '34'].forEach(
      (text) => expect(row).toContain(text),
    );
  });

  it('says for every search alike that some kinds of records are left out', async () => {
    await open();
    const note = screen.getByTestId('opened-note').textContent;
    await search();
    expect(screen.getByTestId('opened-note')).toHaveTextContent(note);
    answer = () => Promise.resolve({ data: { startIndex: 0, limit: 50, hasMore: false, writing: true, results: [] } });
    await search();
    expect(screen.getByTestId('opened-note')).toHaveTextContent(note);
    expect(screen.getByText('No line can be shown for this search.')).toBeInTheDocument();
  });

  it('turns the page with the filters that were searched, not with what is typed since', async () => {
    answer = () => Promise.resolve({ data: { startIndex: 0, limit: 50, hasMore: true, writing: true, results: [line] } });
    await open();
    fireEvent.change(screen.getByLabelText('User'), { target: { value: 'made.up' } });
    await search();
    fireEvent.change(screen.getByLabelText('User'), { target: { value: 'somebody' } });
    fireEvent.click(screen.getByRole('button', { name: 'Older' }));
    await settle();
    expect(searches()[1].body).toMatchObject({ user: 'made.up', startIndex: 50 });
  });

  it('says when the log cannot be written, and when it cannot be read', async () => {
    answer = () => Promise.resolve({ data: { startIndex: 0, limit: 50, hasMore: false, writing: false, results: [line] } });
    await open();
    await search();
    expect(screen.getByText('The latest lines may be missing')).toBeInTheDocument();
    answer = () => Promise.reject(Object.assign(new Error('no'), { response: { status: 403 } }));
    await search();
    expect(screen.getByText('You cannot read the audit log')).toBeInTheDocument();
    expect(screen.queryByTestId('opened-row')).not.toBeInTheDocument();
  });
});
