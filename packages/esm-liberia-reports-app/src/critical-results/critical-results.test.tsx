import React from 'react';
import { render, screen, waitFor, within } from '@testing-library/react';
import { SWRConfig } from 'swr';
import { openmrsFetch, useSession } from '@openmrs/esm-framework';
import { CRITICAL_RESULTS_DASHBOARD } from '../privileges';
import routes from '../routes.json';
import CriticalResultsList from './critical-results.component';
import CriticalResultsDashboardLink from './critical-results-link.component';
import { type CriticalResult, criticalResultsUrl } from './critical-results.resource';

const mockOpenmrsFetch = openmrsFetch as jest.Mock;

jest.mock('react-i18next', () => {
  const t = (_key: string, fallback: string) => fallback;
  return { useTranslation: () => ({ t }) };
});

const row = (part: Partial<CriticalResult> = {}): CriticalResult => ({
  uuid: 'r1', patientUuid: 'pat-1', name: 'Test Client One', identifier: 'TEST-001', deceased: false, since: '2026-12-01T08:00:00Z',
  orderedBy: 'QA Clinician', overdue: false, test: 'QA test', value: 6.5, units: 'g/dL', level: 'LOW', ...part,
});

const show = (element: React.ReactElement) =>
  render(<SWRConfig value={{ provider: () => new Map(), dedupingInterval: 0, shouldRetryOnError: false }}>{element}</SWRConfig>);

describe('critical results', () => {
  beforeEach(() => {
    mockOpenmrsFetch.mockReset();
    (useSession as jest.Mock).mockReturnValue({ authenticated: true, user: { uuid: 'u', privileges: [], roles: [] } });
  });

  it('shows every result in the order of the server, with a link to the chart', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { enabled: true, results: [row({ overdue: true }), ...Array.from({ length: 120 }, (_, i) => row({ uuid: `m${i}`, level: 'HIGH' }))] } });
    show(<CriticalResultsList />);
    const links = await screen.findAllByRole('link', { name: 'Test Client One' });
    expect(links).toHaveLength(121);
    expect(links[0]).toHaveAttribute('href', '/openmrs/spa/patient/pat-1/chart');
    expect(mockOpenmrsFetch.mock.calls[0][0]).toBe(criticalResultsUrl);
    const [, first, second] = screen.getAllByRole('row');
    for (const text of ['TEST-001', /QA test: 6.5 g\/dL/, 'Critically low', 'QA Clinician', 'Not confirmed in time']) {
      expect(within(first).getByText(text)).toBeInTheDocument();
    }
    expect(within(second).getByText('Critically high')).toBeInTheDocument();
  });

  it('shows a hidden result without what it is', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { enabled: true, results: [row({ hidden: true, test: undefined, value: undefined, level: undefined })] } });
    show(<CriticalResultsList />);
    expect(await screen.findByText('Hidden: sensitive')).toBeInTheDocument();
    expect(screen.queryByText(/Critically/)).not.toBeInTheDocument();
  });

  it('never calls the list empty when it could not be read, and shows a setting that cannot be used', async () => {
    mockOpenmrsFetch.mockRejectedValue(Object.assign(new Error('failed'), { response: { status: 500 } }));
    const { unmount } = show(<CriticalResultsList />);
    expect(await screen.findByText(/Results can be missing here/)).toBeInTheDocument();
    expect(screen.queryByText('No critical result waits for you')).not.toBeInTheDocument();
    unmount();
    mockOpenmrsFetch.mockResolvedValue({ data: { enabled: true, problem: 'The setting is not a date', results: [] } });
    show(<CriticalResultsList />);
    expect(await screen.findByText('The setting is not a date')).toBeInTheDocument();
    expect(screen.getByText('No critical result waits for you')).toBeInTheDocument();
  });

  it('has a link with the number only while the alerts are on', async () => {
    mockOpenmrsFetch.mockResolvedValue({ data: { enabled: false } });
    const { container, unmount } = show(<CriticalResultsDashboardLink />);
    await waitFor(() => expect(mockOpenmrsFetch).toHaveBeenCalled());
    expect(container).toBeEmptyDOMElement();
    unmount();
    mockOpenmrsFetch.mockResolvedValue({ data: { enabled: true, results: [row(), row({ uuid: 'r2' })] } });
    show(<CriticalResultsDashboardLink />);
    const link = await screen.findByRole('link', { name: /Critical results/ });
    expect(link).toHaveAttribute('href', `/openmrs/spa/home/${CRITICAL_RESULTS_DASHBOARD}`);
    expect(within(link).getByText('2')).toBeInTheDocument();
  });

  it('registers the link and its dashboard behind the privilege to read results', () => {
    const [link, dashboard] = ['critical-results-dashboard-link', 'critical-results-dashboard'].map((name) => routes.extensions.find((one) => one.name === name));
    expect([link.privileges, dashboard.privileges]).toEqual([['Get Observations'], ['Get Observations']]);
    expect(dashboard.slot).toBe(link.meta.slot);
    // A lower number would change where a role lands.
    expect((link as { order: number }).order).toBeGreaterThan(2);
  });
});
